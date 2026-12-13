package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.SourcingStageNotifier;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.enums.EstadoDelAlmacen;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.AlmacenNoResponde;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.EstadoDeOrdenDelAlmacen;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import org.junit.jupiter.api.DisplayName;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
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
class SeguimientoDelAlmacenIT extends BaseIntegration {

    @MockitoBean
    private YunFulfillmentClient client;
    @MockitoBean
    private FulfillmentSyncScheduler fulfillmentSync;
    @MockitoBean
    private SourcingStageNotifier stageNotifier;

    @Autowired
    private YunfulfillmentPackOrderService service;
    @Autowired
    private PackOrderRegistrationRepository repository;

    private UUID sembrar(String domestic) {
        UUID usuario = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, password_hash, role, active, created_at, updated_at)"
                + " VALUES (?, ?, 'x', 'USER', true, now(), now())", usuario, "seg-" + usuario + "@test");
        UUID direccion = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO address (id, full_name, line1, city, postal_code, country, created_at)"
                + " VALUES (?, 'Cert', 'Calle 1', 'Zaragoza', '50004', 'ES', now())", direccion);
        UUID pedido = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, total_cents,
                                            currency, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'FORWARDED', 464, 1017, 197, 1678, 'USD', now(), now())
                """, pedido, "NX-SEG-" + pedido.toString().substring(0, 8), usuario, direccion);
        UUID proveedor = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name, country) VALUES (?, ?, '1688',"
                + " 'Fabrica', 'CN')", proveedor, "SUP-" + proveedor);
        jdbcTemplate.update("""
                INSERT INTO supplier_purchase (id, order_id, supplier_id, status, domestic_tracking, exported_at)
                VALUES (gen_random_uuid(), ?, ?, 'IN_TRANSIT', ?, now())
                """, pedido, proveedor, domestic);
        jdbcTemplate.update("""
                INSERT INTO yunfulfillment_pack_order (id, order_id, status, order_code, service_type, yt_number,
                                                       domestic_numbers, draft, attempts, created_at, updated_at)
                VALUES (gen_random_uuid(), ?, 'REGISTERED', ?, 'REPACKAGING', 'YT1', ?, false, 1, now(), now())
                """, pedido, "OC-" + pedido, domestic);
        return pedido;
    }

    private static EstadoDeOrdenDelAlmacen estado(EstadoDelAlmacen e, String domestic, Instant llego, Instant salio) {
        Map<String, Instant> llegadas = new LinkedHashMap<>();
        llegadas.put(domestic, llego);
        return new EstadoDeOrdenDelAlmacen(e, e.codigo(), llegadas, salio == null ? null : salio, salio, List.of(),
                300L);
    }

    private String estadoDeLaCompra(UUID pedido) {
        return jdbcTemplate.queryForObject("SELECT status FROM supplier_purchase WHERE order_id = ?", String.class,
                pedido);
    }

    @Test
    @DisplayName("llegada, reempaquetado y salida avanzan la compra, se guardan por nombre y la orden deja de consultarse")
    void elCicloCompletoAvanzaYDejaDeConsultar() {
        UUID pedido = sembrar("SF-IT-1");
        String code = repository.findByOrderIdOrderByGrupoAsc(pedido).get(0).getOrderCode();
        Instant t = Instant.parse("2026-12-08T03:00:00Z");

        when(client.consultarOrden(code)).thenReturn(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, "SF-IT-1", t, null));
        service.seguirOrden(repository.findByOrderIdOrderByGrupoAsc(pedido).get(0));
        assertThat(estadoDeLaCompra(pedido)).isEqualTo("AT_WAREHOUSE");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT warehouse_status FROM yunfulfillment_pack_order WHERE order_id = ?", String.class, pedido))
                .isEqualTo("PENDIENTE_DE_ENVIO");
        PackOrderRegistrationEntity r = repository.findByOrderIdOrderByGrupoAsc(pedido).get(0);
        assertThat(r.getArrivedCount()).isEqualTo(1);
        assertThat(r.getWarehouseFeeCnyCents()).isEqualTo(300L);
        assertThat(r.getCheckedAt()).isNotNull();

        Instant salio = Instant.parse("2026-12-09T08:00:00Z");
        when(client.consultarOrden(code)).thenReturn(estado(EstadoDelAlmacen.ENVIADA, "SF-IT-1", t, salio));
        assertThat(service.seguirOrdenes()).isEqualTo(1);
        assertThat(estadoDeLaCompra(pedido)).isEqualTo("PACKED");
        assertThat(repository.findByOrderIdOrderByGrupoAsc(pedido).get(0).getOutboundAt()).isEqualTo(salio);
        verify(fulfillmentSync).syncOrderById(pedido, true);

        // Ya salió: la siguiente pasada no vuelve a preguntar por ella.
        assertThat(service.seguirOrdenes()).isZero();
    }

    @Test
    @DisplayName("si el almacén no responde no cambia la compra y se anota desde cuándo, en la base")
    void siElAlmacenNoRespondeSeAnotaSinTocarLaCompra() {
        UUID pedido = sembrar("SF-IT-2");
        when(client.consultarOrden(any())).thenThrow(new AlmacenNoResponde("Allowed memory size exhausted", null));

        service.seguirOrdenes();
        service.seguirOrdenes();

        assertThat(estadoDeLaCompra(pedido)).isEqualTo("IN_TRANSIT");
        PackOrderRegistrationEntity r = repository.findByOrderIdOrderByGrupoAsc(pedido).get(0);
        assertThat(r.getCheckError()).contains("Allowed memory size");
        assertThat(r.getCheckFailingSince()).isNotNull();
        verify(stageNotifier, never()).avisaSiAvanza(eq(pedido));
    }
}
