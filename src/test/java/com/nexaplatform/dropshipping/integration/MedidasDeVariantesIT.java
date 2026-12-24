package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** La báscula se corrige desde la ficha: lo que se guarda es lo que cotiza el envío, y solo lo guarda un admin. */
class MedidasDeVariantesIT extends BaseIntegration {

    private UUID producto;
    private UUID tallaS;
    private UUID tallaL;

    @BeforeEach
    void siembra() {
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1.00, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'CNY', 'Chinese Yuan', '¥', 'zh-CN', 7.24, true) ON CONFLICT (code) DO NOTHING");
        producto = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, title_zh, base_price, currency, moq, "
                + "status, weight_grams, length_mm, width_mm, height_mm, created_at, updated_at) VALUES (?, 'vestido', "
                + "'EXT-B', '1688', '连衣裙', 50, 'CNY', 1, 'ACTIVE', 330, 320, 240, 50, now(), now())", producto);
        tallaS = variante("S", 330);
        tallaL = variante("L", 375);
    }

    @Test
    @DisplayName("Un admin corrige pesos y paquete de una vez y la ficha vuelve ya corregida")
    void guardaPesosYPaquete() {
        JsonNode ficha = put(jwt.userToken("ADMIN"),
                """
                        {"paquete":{"lengthMm":300,"widthMm":200,"heightMm":40},
                         "variantes":[{"id":"%s","weightGrams":395,"lengthMm":290},{"id":"%s","weightGrams":350}]}"""
                        .formatted(tallaL, tallaS))
                .expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();

        assertThat(ficha.get("variants").findValuesAsString("weightGrams")).containsExactlyInAnyOrder("395", "350");
        assertThat(pesoDe(tallaL)).isEqualTo(395);
        assertThat(
                jdbcTemplate.queryForObject("SELECT weight_grams FROM product WHERE id = ?", Integer.class, producto))
                .isEqualTo(350);
        JsonNode paquete = client.get().uri(ruta()).header("Authorization", "Bearer " + jwt.userToken("ADMIN"))
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(paquete.get("lengthMm").asInt()).isEqualTo(300);
        assertThat(paquete.get("heightMm").asInt()).isEqualTo(40);
    }

    @Test
    @DisplayName("Una fila imposible devuelve 400 y no deja guardada ninguna")
    void todoONada() {
        put(jwt.userToken("ADMIN"), """
                {"variantes":[{"id":"%s","weightGrams":350},{"id":"%s","weightGrams":0}]}""".formatted(tallaS, tallaL))
                .expectStatus().isBadRequest();

        assertThat(pesoDe(tallaS)).isEqualTo(330);
    }

    @Test
    @DisplayName("Quien no administra no puede leer ni guardar")
    void soloAdministracion() {
        put(jwt.userToken("USER"), "{\"variantes\":[{\"id\":\"%s\",\"weightGrams\":1}]}".formatted(tallaS))
                .expectStatus().isForbidden();
        client.get().uri(ruta()).header("Authorization", "Bearer " + jwt.userToken("USER")).exchange().expectStatus()
                .isForbidden();

        assertThat(pesoDe(tallaS)).isEqualTo(330);
    }

    @Test
    @DisplayName("El pedido mínimo se cambia desde la ficha, pero nunca por debajo de una unidad")
    void pedidoMinimo() {
        cambiaMinimo(3).expectStatus().isOk();
        cambiaMinimo(0).expectStatus().isBadRequest();

        assertThat(jdbcTemplate.queryForObject("SELECT moq FROM product WHERE id = ?", Integer.class, producto))
                .isEqualTo(3);
    }

    private WebTestClient.ResponseSpec cambiaMinimo(int unidades) {
        return client.put().uri("/api/admin/catalog/products/" + producto)
                .header("Authorization", "Bearer " + jwt.userToken("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"moq\":" + unidades + "}").exchange();
    }

    private String ruta() {
        return "/api/admin/catalog/products/" + producto + "/medidas";
    }

    private WebTestClient.ResponseSpec put(String token, String json) {
        return client.put().uri(ruta()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange();
    }

    private Integer pesoDe(UUID variante) {
        return jdbcTemplate.queryForObject("SELECT weight_grams FROM product_variant WHERE id = ?", Integer.class,
                variante);
    }

    private UUID variante(String talla, int peso) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, sku, external_id, price, stock, active, "
                        + "weight_grams, options_json, created_at, updated_at) VALUES (?, ?, ?, ?, 50, 10, true, ?, "
                        + "?::jsonb, now(), now())",
                id, producto, "SKU-" + talla, "SKU-" + talla, peso, "{\"Talla\":\"" + talla + "\"}");
        return id;
    }
}
