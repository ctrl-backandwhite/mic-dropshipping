package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** La báscula se corrige desde la ficha: lo que se guarda es lo que cotiza el envío, y solo lo guarda un admin. */
@Tag("catalog")
@Tag("shipping")
class VariantMeasuresIT extends BaseIntegration {

    private UUID product;
    private UUID sizeS;
    private UUID sizeL;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1.00, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'CNY', 'Chinese Yuan', '¥', 'zh-CN', 7.24, true) ON CONFLICT (code) DO NOTHING");
        product = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, title_zh, base_price, currency, moq, "
                + "status, weight_grams, length_mm, width_mm, height_mm, created_at, updated_at) VALUES (?, 'vestido', "
                + "'EXT-B', '1688', '连衣裙', 50, 'CNY', 1, 'ACTIVE', 330, 320, 240, 50, now(), now())", product);
        sizeS = variant("S", 330);
        sizeL = variant("L", 375);
    }

    @Test
    @DisplayName("Un admin corrige pesos y paquete de una vez y la ficha vuelve ya corregida")
    void savesWeightsAndPackage() {
        JsonNode sheet = put(jwt.userToken("ADMIN"),
                """
                        {"paquete":{"lengthMm":300,"widthMm":200,"heightMm":40},
                         "variantes":[{"id":"%s","weightGrams":395,"lengthMm":290},{"id":"%s","weightGrams":350}]}"""
                        .formatted(sizeL, sizeS))
                .expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();

        assertThat(sheet.get("variants").findValuesAsString("weightGrams")).containsExactlyInAnyOrder("395", "350");
        assertThat(weightOf(sizeL)).isEqualTo(395);
        assertThat(jdbcTemplate.queryForObject("SELECT weight_grams FROM product WHERE id = ?", Integer.class, product))
                .isEqualTo(350);
        JsonNode packageBox = client.get().uri(path()).header("Authorization", "Bearer " + jwt.userToken("ADMIN"))
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(packageBox.get("lengthMm").asInt()).isEqualTo(300);
        assertThat(packageBox.get("heightMm").asInt()).isEqualTo(40);
    }

    @Test
    @DisplayName("Una fila imposible devuelve 400 y no deja guardada ninguna")
    void allOrNothing() {
        put(jwt.userToken("ADMIN"), """
                {"variantes":[{"id":"%s","weightGrams":350},{"id":"%s","weightGrams":0}]}""".formatted(sizeS, sizeL))
                .expectStatus().isBadRequest();

        assertThat(weightOf(sizeS)).isEqualTo(330);
    }

    @Test
    @DisplayName("Quien no administra no puede leer ni guardar")
    void adminOnly() {
        put(jwt.userToken("USER"), "{\"variantes\":[{\"id\":\"%s\",\"weightGrams\":1}]}".formatted(sizeS))
                .expectStatus().isForbidden();
        client.get().uri(path()).header("Authorization", "Bearer " + jwt.userToken("USER")).exchange().expectStatus()
                .isForbidden();

        assertThat(weightOf(sizeS)).isEqualTo(330);
    }

    @Test
    @DisplayName("El pedido mínimo se cambia desde la ficha, pero nunca por debajo de una unidad")
    void minimumOrderQuantity() {
        changesMinimum(3).expectStatus().isOk();
        changesMinimum(0).expectStatus().isBadRequest();

        assertThat(jdbcTemplate.queryForObject("SELECT moq FROM product WHERE id = ?", Integer.class, product))
                .isEqualTo(3);
    }

    private WebTestClient.ResponseSpec changesMinimum(int units) {
        return client.put().uri("/api/admin/catalog/products/" + product)
                .header("Authorization", "Bearer " + jwt.userToken("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"moq\":" + units + "}").exchange();
    }

    private String path() {
        return "/api/admin/catalog/products/" + product + "/medidas";
    }

    private WebTestClient.ResponseSpec put(String token, String json) {
        return client.put().uri(path()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange();
    }

    private Integer weightOf(UUID variant) {
        return jdbcTemplate.queryForObject("SELECT weight_grams FROM product_variant WHERE id = ?", Integer.class,
                variant);
    }

    private UUID variant(String sizeValue, int measuredWeight) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, sku, external_id, price, stock, active, "
                        + "weight_grams, options_json, created_at, updated_at) VALUES (?, ?, ?, ?, 50, 10, true, ?, "
                        + "?::jsonb, now(), now())",
                id, product, "SKU-" + sizeValue, "SKU-" + sizeValue, measuredWeight,
                "{\"Talla\":\"" + sizeValue + "\"}");
        return id;
    }
}
