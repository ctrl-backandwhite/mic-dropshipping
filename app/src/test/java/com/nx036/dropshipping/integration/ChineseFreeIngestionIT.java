package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Una carga «sucia», como las de 1688, no puede dejar chino en lo que ve el comprador.
 *
 * <p>El 22-dic-2026 quedaban en PRE fábricas en chino en la insignia de la ficha, 741 «envía desde» y 89 fichas
 * chinas que en vez de chino guardaban el JSON de un widget de 1688. El barrido lo limpia, pero cada carga lo
 * volvía a meter.
 */
@Tag("catalog")
class ChineseFreeIngestionIT extends BaseIntegration {

    private static final String FACTORY = "商丘市睢阳区时隅服装厂";
    private static final String LATINA = "Shangqiu Suiyang Shiyu Garment Factory";
    private static final String TITLE_ZH = "儿童纯棉睡衣套装";

    @Autowired
    private CatalogUseCase catalogUseCase;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;

    @BeforeEach
    void seed() {
        adminToken = jwt.userToken("ADMIN");
        UUID category = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source) "
                + "VALUES (?, 'ropa', '服装', 0, true, '1688')", category);
        jdbcTemplate.update("INSERT INTO category_translation (id, category_id, language, name) "
                + "VALUES (gen_random_uuid(), ?, 'es', 'Ropa')", category);
    }

    @Test
    @DisplayName("fábrica, proveedor, origen y ficha china entran limpios, también al reimportar")
    void aDirtyLoadIsStoredClean() {
        load();
        load();

        Map<String, Object> product = jdbcTemplate.queryForMap("SELECT p.brand, p.ship_from, s.name, s.name_zh "
                + "FROM product p JOIN supplier s ON s.id = p.supplier_id WHERE p.external_id = 'BULK-SUCIO'");
        assertThat(product).containsEntry("brand", LATINA).containsEntry("ship_from", "Jinhua, Zhejiang")
                .containsEntry("name", LATINA).containsEntry("name_zh", FACTORY);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM supplier", Integer.class)).isEqualTo(1);

        Map<String, Object> china = jdbcTemplate.queryForMap("SELECT t.title, t.short_description, t.description, "
                + "t.meta_description FROM product_translation t JOIN product p ON p.id = t.product_id "
                + "WHERE p.external_id = 'BULK-SUCIO' AND t.language = 'zh'");
        assertThat(china).containsEntry("title", TITLE_ZH).containsEntry("short_description", TITLE_ZH)
                .containsEntry("description", TITLE_ZH).containsEntry("meta_description", TITLE_ZH);
    }

    /**
     * El caso medido en PRO el 22-dic-2026: al reanunciar fichas corregidas llegaban marca, origen y texto,
     * pero 11 conservaban en la meta china el widget de 1688. El mensaje no lleva la meta: la compone cada
     * entorno, y solo lo hacía cuando estaba vacía.
     */
    @ParameterizedTest(name = "por el bus: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("una ficha ya guardada con la meta china sucia se arregla al volver a recibirla")
    void dirtyMetaOfAnExistingProductSheetIsRebuilt(boolean viaTheBus) {
        load();
        jdbcTemplate.update("UPDATE product_translation SET meta_description = ? WHERE language = 'zh'",
                "{&quot;styleType&quot;:&quot;offer-type-1&quot;,&quot;items&quot;:&quot;1044957431501&quot;,&q…");

        if (viaTheBus) {
            catalogUseCase.applyProductSheetFromBus(objectMapper.readValue(ficha(), BulkProductDtoIn[].class)[0], 4);
        } else {
            load();
        }

        assertThat(jdbcTemplate.queryForObject("SELECT meta_description FROM product_translation WHERE language = 'zh'",
                String.class)).isEqualTo(TITLE_ZH);
    }

    private void load() {
        JsonNode res = client.post().uri("/api/admin/catalog/products/bulk").header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(ficha()).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(res).isNotNull();
        assertThat(res.get("failed").asInt()).as("respuesta: %s", res).isZero();
    }

    private static String ficha() {
        return """
                [{"categorySlug":"ropa","externalId":"BULK-SUCIO","price":12.50,"shippingCny":5,"ivaCny":1,
                          "hsCode":"610821","countryOfOrigin":"CN","weightGrams":300,
                  "manufacturer":"%s","supplierName":"%s","shipFrom":"浙江省金华市",
                  "imageUrls":["https://cdn.nx036.test/img/sucio.jpg"],
                  "translations":{
                    "es":{"title":"Pijama infantil de algodón","description":"Pijama de dos piezas."},
                    "zh":{"title":"%s",
                          "shortDescription":"null null null",
                          "description":"{\\"styleType\\":\\"offer-type-1\\",\\"items\\":\\"1044957431501\\"}"}}}]
                """.formatted(FACTORY, FACTORY, TITLE_ZH);
    }
}
