package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService.PackOrderItem;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La bandeja «Pendientes de enviar al almacén» contra un Postgres real.
 *
 * <p>Lo que rompía (PRE, 6-dic-2026): la bandeja resuelve el número de cada pedido leyéndolo del
 * repositorio, y el pedido se mapea con sus líneas. Sin transacción, esas líneas —una colección perezosa—
 * reventaban con {@code LazyInitializationException}: la API respondía 500 y el panel lo pintaba como «No
 * hay pedidos», justo con el primer pedido real esperando a que alguien pulsara Enviar. Con dobles de los
 * repositorios no se ve, porque no hay sesión de Hibernate que perder.
 */
@DisplayName("Bandeja del almacén · se lista con pedidos reales")
@Tag("fulfillment")
class WarehouseInboxIT extends BaseIntegration {

    @Autowired
    private YunfulfillmentPackOrderService service;

    @Test
    @DisplayName("un pedido con líneas aparece en la bandeja con su número, sin reventar")
    void anOrderWithLinesAppearsInTheInbox() {
        UUID user = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, password_hash, role, active, created_at, updated_at)"
                + " VALUES (?, ?, 'x', 'USER', true, now(), now())", user, "bandeja-" + user + "@test");
        UUID address = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO address (id, full_name, line1, city, postal_code, country, created_at)
                VALUES (?, 'Cert', 'Calle 1', 'Zaragoza', '50004', 'ES', now())
                """, address);
        UUID product = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO product (id, external_id, source, slug, title_zh, status, base_price, currency,
                                     created_at, updated_at)
                VALUES (?, ?, 'test', ?, '手表', 'ACTIVE', 7.5, 'CNY', now(), now())
                """, product, "reloj-" + product, "reloj-" + product);
        UUID order = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, total_cents,
                                            currency, created_at, updated_at)
                VALUES (?, 'NX-BANDEJA-1', ?, ?, 'FORWARDED', 464, 1017, 197, 1678, 'USD', now(), now())
                """, order, user, address);
        jdbcTemplate.update("""
                INSERT INTO order_item (id, order_id, product_id, quantity, unit_price_cents, cost_cents,
                                        line_total_cents)
                VALUES (?, ?, ?, 2, 232, 100, 464)
                """, UUID.randomUUID(), order, product);
        jdbcTemplate.update("""
                INSERT INTO yunfulfillment_pack_order (id, order_id, status, service_type, yt_number,
                                                       domestic_numbers, draft, attempts, pending_since,
                                                       created_at, updated_at)
                VALUES (gen_random_uuid(), ?, 'PENDING', 'REPACKAGING', 'YT2634000709229553', '79053171400036',
                        false, 0, now(), now(), now())
                """, order);

        Page<PackOrderItem> inbox = service.list(List.of(PackOrderRegistrationStatus.PENDING), 0, 20);

        assertThat(inbox.getContent()).hasSize(1);
        assertThat(inbox.getContent().get(0).orderNumber()).isEqualTo("NX-BANDEJA-1");
        assertThat(inbox.getContent().get(0).registration().getYtNumber()).isEqualTo("YT2634000709229553");
    }
}
