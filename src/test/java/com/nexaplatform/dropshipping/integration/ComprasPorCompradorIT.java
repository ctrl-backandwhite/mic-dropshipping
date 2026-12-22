package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService.PurchaseView;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El tablero de compras dice de quién es cada pedido y junta los de una misma persona (22-dic-2026).
 *
 * <p>Qué se rompería: ordenada solo por fecha, la cola intercala compradores y los pedidos de una persona quedan
 * repartidos entre páginas, así que nadie puede procesarlos juntos.
 */
@DisplayName("Compras · agrupadas por comprador")
class ComprasPorCompradorIT extends BaseIntegration {

    @Autowired
    private SupplierPurchaseService service;

    private UUID proveedor;
    private UUID direccion;
    private UUID ana;
    private UUID luis;

    @BeforeEach
    void siembra() {
        proveedor = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, name, source) VALUES (?, ?, 'Fábrica', '1688')",
                proveedor, "prov-" + proveedor);
        direccion = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO address (id, full_name, line1, city, postal_code, country, created_at)
                VALUES (?, 'Cert', 'Calle 1', 'Zaragoza', '50004', 'ES', now())
                """, direccion);
        ana = usuario("ana_1@test.es", "Ana", "Ruiz");
        luis = usuario("anax1@test.es", "Luis", null);
        // Intercalados a propósito: Ana, Luis, Ana, socio, Ana.
        compra("NX-A1", ana, null, 50, "PENDING");
        compra("NX-L1", luis, null, 40, "PENDING");
        compra("NX-A2", ana, null, 30, "PURCHASED");
        compra("NX-S1", null, socio(luis), 20, "PENDING");
        compra("NX-A3", ana, null, 10, "PENDING");
    }

    @Test
    @DisplayName("los pedidos de una persona van seguidos aunque entre medias comprara otra")
    void juntaLosDeCadaComprador() {
        assertThat(numeros(service.openQueueView(null, null, 0, 25))).containsExactly("NX-A1", "NX-A2", "NX-A3",
                "NX-L1", "NX-S1");
    }

    @Test
    @DisplayName("cada compra dice nombre, correo y cuántas tiene su comprador en toda la cola, también partida en páginas")
    void diceDeQuienEs() {
        Page<PurchaseView> primera = service.openQueueView(null, "", 0, 2);

        assertThat(primera.getTotalElements()).isEqualTo(5);
        assertThat(primera.getContent()).allSatisfy(v -> {
            assertThat(v.buyer().id()).isEqualTo(ana);
            assertThat(v.buyer().name()).isEqualTo("Ana Ruiz");
            assertThat(v.buyer().email()).isEqualTo("ana_1@test.es");
            assertThat(v.buyer().purchasesInQueue()).isEqualTo(3);
        });
        assertThat(numeros(service.openQueueView(null, "", 1, 2))).containsExactly("NX-A3", "NX-L1");
    }

    @Test
    @DisplayName("un pedido de socio, que no tiene usuario, lleva el nombre del socio")
    void elDeSocioLlevaSuNombre() {
        PurchaseView deSocio = service.openQueueView(null, "NX-S1", 0, 25).getContent().get(0);

        assertThat(deSocio.buyer().name()).isEqualTo("Tienda Socia");
        assertThat(deSocio.buyer().email()).isEqualTo("anax1@test.es");
    }

    @Test
    @DisplayName("busca por nombre, correo o pedido, sin tomar «_» por comodín, y se combina con el estado")
    void busca() {
        assertThat(numeros(service.openQueueView(null, "ANA_1@", 0, 25))).containsExactly("NX-A1", "NX-A2", "NX-A3");
        assertThat(numeros(service.openQueueView(null, "luis", 0, 25))).containsExactly("NX-L1");
        assertThat(numeros(service.openQueueView(SupplierPurchaseStatus.PURCHASED, "ana ruiz", 0, 25)))
                .containsExactly("NX-A2");
        assertThat(service.openQueueView(null, "nadie", 0, 25).getContent()).isEmpty();
    }

    private static List<String> numeros(Page<PurchaseView> pagina) {
        return pagina.getContent().stream().map(PurchaseView::orderNumber).toList();
    }

    private UUID usuario(String correo, String nombre, String apellido) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, first_name, last_name_1,"
                        + " created_at, updated_at) VALUES (?, ?, 'x', 'USER', true, ?, ?, now(), now())",
                id, correo, nombre, apellido);
        return id;
    }

    private UUID socio(UUID propietario) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO partner_app (id, owner_user_id, name, client_id, client_secret_hash)"
                + " VALUES (?, ?, 'Tienda Socia', ?, 'x')", id, propietario, "cli-" + id);
        return id;
    }

    private void compra(String numero, UUID usuario, UUID socio, int haceMinutos, String estado) {
        UUID pedido = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, partner_app_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, total_cents,
                                            currency, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'PAID', 464, 1017, 197, 1678, 'USD', now(), now())
                """, pedido, numero, usuario, socio, direccion);
        jdbcTemplate.update(
                "INSERT INTO supplier_purchase (id, order_id, supplier_id, status, warehouse_code, created_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, ?, 'CNCHASHAN', now() - make_interval(mins => ?))",
                pedido, proveedor, estado, haceMinutos);
    }
}
