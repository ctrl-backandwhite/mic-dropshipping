package com.nx036.dropshipping.integration;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Mis pedidos» no puede costar una ronda de consultas por pedido.
 *
 * <p>Cada pedido traía por separado su dirección, sus líneas, el producto y la variante de cada línea, sus grupos de envío
 * y su cobro: con 21 pedidos la pantalla tardaba 0,9 s más que el perfil (PRE, 23-dic-2026), y crecía con cada compra.
 */
@Tag("orders")
class MyOrdersDoesNotQueryPerOrderIT extends OrderLifecycleSupport {

    @Autowired
    private EntityManagerFactory factory;

    private Statistics statistics;

    @BeforeEach
    void turnsOnTheCounter() {
        statistics = factory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
    }

    @AfterEach
    void turnsOffTheCounter() {
        statistics.setStatisticsEnabled(false);
    }

    @Test
    void sevenPurchasesCostTheSameAsOne() {
        UUID comprador = createBuyerWithBalance();
        purchase(comprador, seedPurchaseScenario());
        myOrdersQueries(comprador, 1); // la primera calienta lo que se guarda en memoria
        long withOne = myOrdersQueries(comprador, 1);

        for (int i = 0; i < 6; i++) {
            purchase(comprador, createActiveProduct());
        }

        // El margen es para una tarea de fondo que coincida; por pedido serían al menos seis consultas más.
        assertThat(myOrdersQueries(comprador, 7)).isLessThanOrEqualTo(withOne + 3);
    }

    private void purchase(UUID comprador, UUID product) {
        addColors(product);
        paidOrderWithVariant(comprador, product, mainVariant(product), 1);
    }

    /** Dos colores con su traducción: la línea enseña «Negro» y para eso hay que cruzar opción, valor e idioma. */
    private void addColors(UUID product) {
        UUID option = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO variant_option (id, product_id, name_zh) VALUES (?, ?, '颜色')", option,
                product);
        for (Map.Entry<String, String> color : Map.of("黑色", "Negro", "白色", "Blanco").entrySet()) {
            UUID valor = UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO variant_value (id, option_id, value_zh) VALUES (?, ?, ?)", valor, option,
                    color.getKey());
            jdbcTemplate.update("INSERT INTO variant_value_translation (id, variant_value_id, language, value)"
                    + " VALUES (gen_random_uuid(), ?, 'es', ?)", valor, color.getValue());
        }
        jdbcTemplate.update("UPDATE product_variant SET options_json = '{\"颜色\":\"黑色\"}' WHERE product_id = ?",
                product);
    }

    private long myOrdersQueries(UUID comprador, int expected) {
        statistics.clear();
        client.get().uri("/api/me/orders?page=0&size=10").header("Authorization", bearer(tokenOf(comprador, "USER")))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.items.length()").isEqualTo(expected);
        return statistics.getPrepareStatementCount();
    }
}
