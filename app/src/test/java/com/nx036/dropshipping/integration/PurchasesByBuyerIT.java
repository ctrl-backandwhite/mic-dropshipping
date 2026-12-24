package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService.PurchaseView;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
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
@Tag("fulfillment")
class PurchasesByBuyerIT extends BaseIntegration {

    @Autowired
    private SupplierPurchaseService service;

    private UUID supplier;
    private UUID address;
    private UUID ana;
    private UUID luis;

    @BeforeEach
    void seed() {
        supplier = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, name, source) VALUES (?, ?, 'Fábrica', '1688')",
                supplier, "prov-" + supplier);
        address = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO address (id, full_name, line1, city, postal_code, country, created_at)
                VALUES (?, 'Cert', 'Calle 1', 'Zaragoza', '50004', 'ES', now())
                """, address);
        ana = user("ana_1@test.es", "Ana", "Ruiz");
        luis = user("anax1@test.es", "Luis", null);
        // Intercalados a propósito: Ana, Luis, Ana, socio, Ana.
        purchase("NX-A1", ana, null, 50, "PENDING");
        purchase("NX-L1", luis, null, 40, "PENDING");
        purchase("NX-A2", ana, null, 30, "PURCHASED");
        purchase("NX-S1", null, partner(luis), 20, "PENDING");
        purchase("NX-A3", ana, null, 10, "PENDING");
    }

    @Test
    @DisplayName("los pedidos de una persona van seguidos aunque entre medias comprara otra")
    void groupsThoseOfEachBuyer() {
        assertThat(numbers(service.openQueueView(null, null, 0, 25))).containsExactly("NX-A1", "NX-A2", "NX-A3",
                "NX-L1", "NX-S1");
    }

    @Test
    @DisplayName("cada compra dice nombre, correo y cuántas tiene su comprador en toda la cola, también partida en páginas")
    void saysWhoseItIs() {
        Page<PurchaseView> first = service.openQueueView(null, "", 0, 2);

        assertThat(first.getTotalElements()).isEqualTo(5);
        assertThat(first.getContent()).allSatisfy(v -> {
            assertThat(v.buyer().id()).isEqualTo(ana);
            assertThat(v.buyer().name()).isEqualTo("Ana Ruiz");
            assertThat(v.buyer().email()).isEqualTo("ana_1@test.es");
            assertThat(v.buyer().purchasesInQueue()).isEqualTo(3);
        });
        assertThat(numbers(service.openQueueView(null, "", 1, 2))).containsExactly("NX-A3", "NX-L1");
    }

    @Test
    @DisplayName("un pedido de socio, que no tiene usuario, lleva el nombre del socio")
    void thePartnerOneCarriesItsName() {
        PurchaseView ofPartner = service.openQueueView(null, "NX-S1", 0, 25).getContent().get(0);

        assertThat(ofPartner.buyer().name()).isEqualTo("Tienda Socia");
        assertThat(ofPartner.buyer().email()).isEqualTo("anax1@test.es");
    }

    @Test
    @DisplayName("busca por nombre, correo o pedido, sin tomar «_» por comodín, y se combina con el estado")
    void lookUp() {
        assertThat(numbers(service.openQueueView(null, "ANA_1@", 0, 25))).containsExactly("NX-A1", "NX-A2", "NX-A3");
        assertThat(numbers(service.openQueueView(null, "luis", 0, 25))).containsExactly("NX-L1");
        assertThat(numbers(service.openQueueView(SupplierPurchaseStatus.PURCHASED, "ana ruiz", 0, 25)))
                .containsExactly("NX-A2");
        assertThat(service.openQueueView(null, "nadie", 0, 25).getContent()).isEmpty();
    }

    private static List<String> numbers(Page<PurchaseView> currentPage) {
        return currentPage.getContent().stream().map(PurchaseView::orderNumber).toList();
    }

    private UUID user(String email, String name, String lastName) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, first_name, last_name_1,"
                        + " created_at, updated_at) VALUES (?, ?, 'x', 'USER', true, ?, ?, now(), now())",
                id, email, name, lastName);
        return id;
    }

    private UUID partner(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO partner_app (id, owner_user_id, name, client_id, client_secret_hash)"
                + " VALUES (?, ?, 'Tienda Socia', ?, 'x')", id, owner, "cli-" + id);
        return id;
    }

    private void purchase(String number, UUID user, UUID partner, int minutesAgo, String status) {
        UUID order = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, partner_app_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, total_cents,
                                            currency, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'PAID', 464, 1017, 197, 1678, 'USD', now(), now())
                """, order, number, user, partner, address);
        jdbcTemplate.update(
                "INSERT INTO supplier_purchase (id, order_id, supplier_id, status, warehouse_code, created_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, ?, 'CNCHASHAN', now() - make_interval(mins => ?))",
                order, supplier, status, minutesAgo);
    }
}
