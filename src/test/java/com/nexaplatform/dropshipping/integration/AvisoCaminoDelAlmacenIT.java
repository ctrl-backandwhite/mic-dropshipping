package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.SourcingStageNotifier;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderStageNoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El aviso del camino al almacén contra Postgres real.
 *
 * <p>Marcar «enviado» o «recibido» en la compra no tiene guarda de estado y se puede repetir (doble clic, dos
 * réplicas). La garantía de un solo aviso vive en SQL ({@code INSERT … ON CONFLICT DO NOTHING} sobre la clave
 * {@code (order_id, stage)}), justo lo que un repositorio simulado no puede probar: sin ella el comprador
 * recibiría el mismo aviso en el buzón y en el móvil una vez por cada clic.
 */
@DisplayName("Aviso del camino al almacén · una vez por (pedido, etapa)")
class AvisoCaminoDelAlmacenIT extends BaseIntegration {

    @Autowired
    private SourcingStageNotifier notifier;
    @Autowired
    private OrderStageNoticeRepository notices;
    @Autowired
    private TransactionTemplate tx;

    private UUID usuario;
    private UUID pedido;
    private UUID compra;

    @BeforeEach
    void pedidoConUnaCompra() {
        usuario = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, language, created_at, updated_at)"
                        + " VALUES (?, ?, 'x', 'USER', true, 'fr', now(), now())",
                usuario, "etapa-" + usuario + "@test");
        UUID direccion = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO address (id, full_name, line1, city, postal_code, country, created_at)
                VALUES (?, 'Cert', 'Calle 1', 'Zaragoza', '50004', 'ES', now())
                """, direccion);
        pedido = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, total_cents,
                                            currency, created_at, updated_at)
                VALUES (?, 'NX-ETAPA-1', ?, ?, 'FORWARDED', 464, 1017, 197, 1678, 'USD', now(), now())
                """, pedido, usuario, direccion);
        UUID proveedor = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name, created_at, updated_at)"
                + " VALUES (?, ?, '1688', 'Proveedor', now(), now())", proveedor, "etapa-" + proveedor);
        compra = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO supplier_purchase (id, order_id, supplier_id, status, created_at, updated_at)
                VALUES (?, ?, ?, 'IN_TRANSIT', now(), now())
                """, compra, pedido, proveedor);
    }

    private List<Map<String, Object>> avisosDelBuzon() {
        return jdbcTemplate.queryForList(
                "SELECT event_type, title, payload->>'orderId' AS order_id FROM notification WHERE user_id = ?",
                usuario);
    }

    @Test
    @DisplayName("repetir «enviado» deja un solo aviso en el buzón, con su tipo de evento y el pedido")
    void unSoloAvisoPorEtapa() {
        assertThat(notifier.avisaSiAvanza(pedido)).isTrue();
        assertThat(notifier.avisaSiAvanza(pedido)).isFalse();
        assertThat(notifier.avisaSiAvanza(pedido)).isFalse();

        assertThat(avisosDelBuzon()).singleElement().satisfies(a -> {
            assertThat(a.get("event_type")).isEqualTo("ORDER_TO_WAREHOUSE");
            assertThat(a.get("order_id")).isEqualTo(pedido.toString());
            assertThat(a.get("title")).isEqualTo("Votre commande est en route vers notre entrepôt");
        });
    }

    @Test
    @DisplayName("al recibirse en el almacén llega un segundo aviso, distinto del primero")
    void cadaEtapaTieneSuAviso() {
        notifier.avisaSiAvanza(pedido);
        jdbcTemplate.update("UPDATE supplier_purchase SET status = 'AT_WAREHOUSE' WHERE id = ?", compra);

        assertThat(notifier.avisaSiAvanza(pedido)).isTrue();

        assertThat(avisosDelBuzon()).extracting(a -> a.get("event_type"))
                .containsExactlyInAnyOrder("ORDER_TO_WAREHOUSE", "ORDER_AT_WAREHOUSE");
    }

    @Test
    @DisplayName("la reserva de la clave (pedido, etapa) solo prospera la primera vez")
    void laReservaSoloProsperaUnaVez() {
        int primera = tx.execute(s -> notices.reserve(pedido, "TO_WAREHOUSE"));
        int segunda = tx.execute(s -> notices.reserve(pedido, "TO_WAREHOUSE"));
        int otraEtapa = tx.execute(s -> notices.reserve(pedido, "AT_WAREHOUSE"));

        assertThat(primera).isEqualTo(1);
        assertThat(segunda).isZero();
        assertThat(otraEtapa).isEqualTo(1);
    }

    @Test
    @DisplayName("un pedido ya enviado al comprador no recibe el aviso del almacén")
    void unPedidoYaEnviadoNoAvisa() {
        jdbcTemplate.update("UPDATE customer_order SET status = 'SHIPPED' WHERE id = ?", pedido);

        assertThat(notifier.avisaSiAvanza(pedido)).isFalse();

        assertThat(avisosDelBuzon()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM order_stage_notice WHERE order_id = ?",
                Integer.class, pedido)).isZero();
    }
}
