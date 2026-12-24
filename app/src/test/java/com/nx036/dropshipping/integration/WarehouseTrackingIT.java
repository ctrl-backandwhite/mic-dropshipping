package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.domain.enums.WarehouseStatus;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.WarehouseOrderStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.WarehouseUnreachableException;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La migración v195 y el ciclo del seguimiento automático contra un Postgres real, con el almacén simulado.
 *
 * <p>Lo que rompe sin esto: con un simulacro de repositorio no se ve si las diez columnas nuevas existen, si
 * el enum se guarda por NOMBRE ni si la consulta {@code outbound_at IS NULL} deja de devolver la orden que ya
 * salió (se consultaría para siempre).
 */
@DisplayName("Seguimiento del almacén · migración v195 y ciclo completo")
@TestPropertySource(properties = "nexadrop.yunfulfillment.enabled=true")
@Tag("fulfillment")
class WarehouseTrackingIT extends BaseIntegration {

    @MockitoBean
    private YunFulfillmentClient client;
    @MockitoBean
    private FulfillmentSyncScheduler fulfillmentSync;

    @Autowired
    private YunfulfillmentPackOrderService service;
    @Autowired
    private PackOrderRegistrationRepository repository;

    private UUID seed(String domestic) {
        UUID user = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, password_hash, role, active, created_at, updated_at)"
                + " VALUES (?, ?, 'x', 'USER', true, now(), now())", user, "seg-" + user + "@test");
        UUID address = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO address (id, full_name, line1, city, postal_code, country, created_at)"
                + " VALUES (?, 'Cert', 'Calle 1', 'Zaragoza', '50004', 'ES', now())", address);
        UUID order = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, total_cents,
                                            currency, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'FORWARDED', 464, 1017, 197, 1678, 'USD', now(), now())
                """, order, "NX-SEG-" + order.toString().substring(0, 8), user, address);
        UUID supplier = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name, country) VALUES (?, ?, '1688',"
                + " 'Fabrica', 'CN')", supplier, "SUP-" + supplier);
        jdbcTemplate.update("""
                INSERT INTO supplier_purchase (id, order_id, supplier_id, status, domestic_tracking, exported_at)
                VALUES (gen_random_uuid(), ?, ?, 'IN_TRANSIT', ?, now())
                """, order, supplier, domestic);
        jdbcTemplate.update("""
                INSERT INTO yunfulfillment_pack_order (id, order_id, status, order_code, service_type, yt_number,
                                                       domestic_numbers, draft, attempts, created_at, updated_at)
                VALUES (gen_random_uuid(), ?, 'REGISTERED', ?, 'REPACKAGING', 'YT1', ?, false, 1, now(), now())
                """, order, "OC-" + order, domestic);
        return order;
    }

    private static WarehouseOrderStatus estado(WarehouseStatus e, String domestic, Instant arrived, Instant departed) {
        Map<String, Instant> arrivals = new LinkedHashMap<>();
        arrivals.put(domestic, arrived);
        return new WarehouseOrderStatus(e, e.codigo(), arrivals, departed == null ? null : departed, departed,
                List.of(), 300L);
    }

    private String purchaseStatus(UUID order) {
        return jdbcTemplate.queryForObject("SELECT status FROM supplier_purchase WHERE order_id = ?", String.class,
                order);
    }

    @Test
    @DisplayName("llegada, reempaquetado y salida avanzan la compra, se guardan por nombre y la orden deja de consultarse")
    void theFullCycleAdvancesAndStopsPolling() {
        UUID order = seed("SF-IT-1");
        String code = repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0).getOrderCode();
        Instant t = Instant.parse("2026-12-08T03:00:00Z");

        when(client.queryOrder(code)).thenReturn(estado(WarehouseStatus.PENDIENTE_DE_ENVIO, "SF-IT-1", t, null));
        service.trackOrder(repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0));
        assertThat(purchaseStatus(order)).isEqualTo("AT_WAREHOUSE");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT warehouse_status FROM yunfulfillment_pack_order WHERE order_id = ?", String.class, order))
                .isEqualTo("PENDIENTE_DE_ENVIO");
        PackOrderRegistrationEntity r = repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0);
        assertThat(r.getArrivedCount()).isEqualTo(1);
        assertThat(r.getWarehouseFeeCnyCents()).isEqualTo(300L);
        assertThat(r.getCheckedAt()).isNotNull();

        Instant departed = Instant.parse("2026-12-09T08:00:00Z");
        when(client.queryOrder(code)).thenReturn(estado(WarehouseStatus.ENVIADA, "SF-IT-1", t, departed));
        assertThat(service.trackOrders()).isEqualTo(1);
        assertThat(purchaseStatus(order)).isEqualTo("PACKED");
        assertThat(repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0).getOutboundAt()).isEqualTo(departed);
        verify(fulfillmentSync).syncOrderById(order, true);

        // Ya salió: la siguiente pasada no vuelve a preguntar por ella.
        assertThat(service.trackOrders()).isZero();
    }

    @Test
    @DisplayName("si el almacén no responde no cambia la compra y se anota desde cuándo, en la base")
    void ifTheWarehouseDoesNotRespondItIsNotedWithoutTouchingThePurchase() {
        UUID order = seed("SF-IT-2");
        when(client.queryOrder(any()))
                .thenThrow(new WarehouseUnreachableException("Allowed memory size exhausted", null));

        service.trackOrders();
        service.trackOrders();

        assertThat(purchaseStatus(order)).isEqualTo("IN_TRANSIT");
        PackOrderRegistrationEntity r = repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0);
        assertThat(r.getCheckError()).contains("Allowed memory size");
        assertThat(r.getCheckFailingSince()).isNotNull();
    }
}
