package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Países donde está físicamente cada producto: se asignan desde el panel, se ven en el listado y la ficha, y
 * filtran el catálogo. Solo es una VISTA: sin filtro el listado devuelve lo mismo que antes.
 *
 * <p>Se siembra con SQL (no por API) porque el alta pasa por el espejado y el indexador, que en un test no
 * tienen ni MinIO ni OpenSearch detrás; así el escenario es exacto.
 */
@Tag("catalog")
@Tag("storefront")
class CountriesWhereTheProductIsIT extends BaseIntegration {

    private static final String PRODUCTS = "/api/catalog/products";
    private static final String ADMIN_CATALOG = "/api/admin/catalog";
    private static final String AUTH = "Authorization";

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private com.nx036.dropshipping.catalog.application.service.AppHiddenCategories hiddenInAppOnes;

    private String adminToken;
    private String userToken;
    private UUID supplier;
    private UUID category;
    private UUID inSpainAndChina;
    private UUID chinaOnly;
    private UUID noCountry;

    @BeforeEach
    void seed() {
        evictCaches();
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1.00, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'CNY', 'Chinese Yuan', '¥', 'zh-CN', 7.24, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, position, "
                + "channel, description, created_at, updated_at) VALUES (gen_random_uuid(), 'GLOBAL', NULL, "
                + "'PERCENTAGE', 150.00, true, 0, 'STOREFRONT', 'Margen global', now(), now())");
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at, google_linked, "
                + "marketing_opt_out, free_trial_used) VALUES (?, 'paises@nx036.test', 'USER', true, now(), now(), "
                + "false, false, false)", userId);
        userToken = jwt.userToken(userId, "paises@nx036.test", "USER");
        adminToken = jwt.userToken("ADMIN");

        supplier = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO supplier (id, external_id, source, name, country, rating, years_active, "
                        + "verified, trust_pass) VALUES (?, 'SUP-P', '1688', 'Fábrica', 'CN', 4.8, 5, true, true)",
                supplier);
        category = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source) "
                + "VALUES (?, 'ropa', '服装', 0, true, '1688')", category);

        inSpainAndChina = product("zapatillas-es-cn", "Zapatillas deportivas", "10.0000", "ACTIVE", true);
        chinaOnly = product("bolso-cn", "Bolso de mano", "20.0000", "ACTIVE", true);
        noCountry = product("gorra-sin-pais", "Gorra", "30.0000", "ACTIVE", true);
        // Señuelos: no son visibles y por tanto NO cuentan en el desplegable aunque tengan país.
        UUID draft = product("borrador-es", "Borrador", "11.0000", "DRAFT", true);
        UUID unmirrored = product("sin-espejar-es", "Sin espejar", "12.0000", "ACTIVE", false);
        country(inSpainAndChina, "ES");
        country(inSpainAndChina, "CN");
        country(chinaOnly, "CN");
        country(draft, "ES");
        country(unmirrored, "ES");
    }

    @Test
    @DisplayName("Sin filtro el listado devuelve los mismos productos de siempre, cada uno con sus países")
    void withoutFilterTheListDoesNotChange() {
        JsonNode currentPage = get(PRODUCTS + "?size=50", userToken);

        assertThat(slugs(currentPage)).containsExactlyInAnyOrder("zapatillas-es-cn", "bolso-cn", "gorra-sin-pais");
        assertThat(currentPage.get("totalElements").asLong()).isEqualTo(3);
        assertThat(countries(item(currentPage, "zapatillas-es-cn"))).containsExactly("CN", "ES");
        assertThat(countries(item(currentPage, "bolso-cn"))).containsExactly("CN");
        // Nunca nulo: sin país es una lista vacía, para que el front no distinga ausente de vacío.
        assertThat(item(currentPage, "gorra-sin-pais").get("stockCountries").isArray()).isTrue();
        assertThat(countries(item(currentPage, "gorra-sin-pais"))).isEmpty();
    }

    @Test
    @DisplayName("stockCountry=ES solo trae los productos que están en España, sin distinguir mayúsculas")
    void filterByOneCountry() {
        assertThat(slugs(get(PRODUCTS + "?size=50&stockCountry=ES", userToken))).containsExactly("zapatillas-es-cn");
        assertThat(slugs(get(PRODUCTS + "?size=50&stockCountry=es", userToken))).containsExactly("zapatillas-es-cn");
        assertThat(slugs(get(PRODUCTS + "?size=50&stockCountry=CN", userToken)))
                .containsExactlyInAnyOrder("zapatillas-es-cn", "bolso-cn");
        JsonNode none = get(PRODUCTS + "?size=50&stockCountry=JP", userToken);
        assertThat(slugs(none)).isEmpty();
        assertThat(none.get("totalElements").asLong()).isZero();
    }

    @Test
    @DisplayName("El filtro por país se combina con los filtros de precio (camino del barrido en memoria)")
    void filterByCountryWithPrice() {
        // El rango de precio obliga a tarificar y filtrar en memoria (`barre`): el país tiene que viajar
        // también por ahí, o con precio devolvería los de todos los países.
        JsonNode currentPage = get(PRODUCTS + "?size=50&stockCountry=ES&minPrice=0.01", userToken);

        assertThat(slugs(currentPage)).containsExactly("zapatillas-es-cn");
        assertThat(currentPage.get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("La consulta por identificadores (camino de OpenSearch) también filtra por país")
    void filterByCountryInQueryByIds() {
        List<UUID> ids = List.of(inSpainAndChina, chinaOnly, noCountry);

        List<ProductEntity> spain = productRepository.searchStorefrontByIds(ProductStatus.ACTIVE, ids, null, null, null,
                null, null, null, null, null, null, "ES");
        List<ProductEntity> allOnes = productRepository.searchStorefrontByIds(ProductStatus.ACTIVE, ids, null, null,
                null, null, null, null, null, null, null, null);

        assertThat(spain).extracting(ProductEntity::getId).containsExactly(inSpainAndChina);
        assertThat(allOnes).extracting(ProductEntity::getId).containsExactlyInAnyOrderElementsOf(ids);
    }

    @Test
    @DisplayName("/stock-countries cuenta solo lo visible, ordenado por cuenta y luego por código")
    void countriesWithTheirCount() {
        JsonNode list = get(PRODUCTS.replace("/products", "") + "/stock-countries", userToken);

        // CN: 2 visibles. ES: 1 visible (el borrador y el que no está espejado no cuentan).
        assertThat(list.size()).isEqualTo(2);
        assertThat(list.get(0).get("code").asText()).isEqualTo("CN");
        assertThat(list.get(0).get("count").asLong()).isEqualTo(2);
        assertThat(list.get(1).get("code").asText()).isEqualTo("ES");
        assertThat(list.get(1).get("count").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("En la app, /stock-countries no cuenta los productos de categorías ocultas; en la web sí")
    void countRespectsCategoriesHiddenInTheApp() {
        // Mismo criterio que el listado: si el desplegable contase un producto que la app no puede ver, ofrecería
        // un país que luego devuelve menos (o ningún) resultado.
        UUID hidden = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source, oculta_en_app) "
                + "VALUES (?, 'oculta', '隐藏', 0, true, '1688', true)", hidden);
        jdbcTemplate.update("UPDATE product SET category_id = ? WHERE id = ?", hidden, chinaOnly);
        hiddenInAppOnes.invalidate();
        evictCaches();

        JsonNode web = get("/api/catalog/stock-countries", userToken);
        JsonNode app = client.get().uri("/api/catalog/stock-countries").header("X-Client", "mobile")
                .header(AUTH, "Bearer " + userToken).exchange().expectStatus().isOk().expectBody(JsonNode.class)
                .returnResult().getResponseBody();

        assertThat(web.get(0).get("code").asText()).isEqualTo("CN");
        assertThat(web.get(0).get("count").asLong()).isEqualTo(2);
        // En la app solo queda la zapatilla (ES + CN): CN baja a 1 y empata con ES, que desempata por código.
        assertThat(app.get(0).get("code").asText()).isEqualTo("CN");
        assertThat(app.get(0).get("count").asLong()).isEqualTo(1);
        assertThat(app.get(1).get("code").asText()).isEqualTo("ES");
    }

    @Test
    @DisplayName("/stock-countries exige sesión, igual que el listado del que sale el desplegable")
    void stockCountriesWithoutSessionReturns401() {
        client.get().uri("/api/catalog/stock-countries").exchange().expectStatus().isUnauthorized();
        client.get().uri(PRODUCTS).exchange().expectStatus().isUnauthorized();
    }

    @Test
    @DisplayName("La exportación del panel respeta el filtro por país: el recuento y el volcado cuadran con la lista")
    void exportWithCountryFilter() {
        assertThat(get(ADMIN_CATALOG + "/products/export/count", adminToken).get("count").asLong()).isEqualTo(5);
        assertThat(get(ADMIN_CATALOG + "/products/export/count?stockCountry=es", adminToken).get("count").asLong())
                .isEqualTo(3);
        JsonNode rows = get(ADMIN_CATALOG + "/products/export?stockCountry=JP", adminToken);
        assertThat(rows.size()).isZero();
    }

    @Test
    @DisplayName("Un filtro público que no son dos letras da página vacía; «es» y «ES» dan lo mismo")
    void normalisedPublicFilter() {
        assertThat(get(PRODUCTS + "?stockCountry=ESP", userToken).get("totalElements").asLong()).isZero();
        assertThat(slugs(get(PRODUCTS + "?stockCountry=eS", userToken))).containsExactly("zapatillas-es-cn");
    }

    @Test
    @DisplayName("La ficha pública lleva los países del producto")
    void productSheetWithCountries() {
        JsonNode sheet = get(PRODUCTS + "/zapatillas-es-cn", userToken);

        assertThat(countries(sheet)).containsExactly("CN", "ES");
    }

    @Test
    @DisplayName("El admin asigna países: se normalizan, el listado y el recuento lo reflejan, y vacío los quita")
    void adminAssignsAndRemoves() {
        UUID id = noCountry;

        JsonNode after = put(id, "{\"stockCountries\":[\"jp\",\"JP\",\" es \"]}");
        assertThat(countries(after)).containsExactly("ES", "JP");
        assertThat(jdbcTemplate.queryForList(
                "SELECT country_code FROM product_stock_country WHERE product_id = ? " + "ORDER BY country_code",
                String.class, id)).containsExactly("ES", "JP");

        // El listado público (cacheado) y el recuento se invalidan al editar: no hace falta esperar al TTL.
        assertThat(slugs(get(PRODUCTS + "?size=50&stockCountry=JP", userToken))).containsExactly("gorra-sin-pais");
        JsonNode accounts = get("/api/catalog/stock-countries", userToken);
        assertThat(accounts.toString()).contains("\"JP\"");

        // null = no tocar: un cuerpo que no habla de países no los borra.
        assertThat(countries(put(id, "{\"brand\":\"Otra\"}"))).containsExactly("ES", "JP");

        // Lista vacía = quitar todos.
        assertThat(countries(put(id, "{\"stockCountries\":[]}"))).isEmpty();
        assertThat(slugs(get(PRODUCTS + "?size=50&stockCountry=JP", userToken))).isEmpty();
        assertThat(get("/api/catalog/stock-countries", userToken).toString()).doesNotContain("\"JP\"");
    }

    @Test
    @DisplayName("Un código que no es ISO da 400 con un mensaje claro y no guarda nada")
    void invalidCodeReturns400() {
        String body = client.put().uri(ADMIN_CATALOG + "/products/" + noCountry).header(AUTH, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"stockCountries\":[\"ES\",\"XX\"]}").exchange()
                .expectStatus().isBadRequest().expectBody(String.class).returnResult().getResponseBody();

        // El mensaje de AE001 es genérico; el dato concreto (qué código sobra) viaja en `details`.
        assertThat(body).contains("XX").contains("details");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM product_stock_country WHERE product_id = ?",
                Integer.class, noCountry)).isZero();
    }

    @Test
    @DisplayName("El listado de admin filtra por país y devuelve los países de cada producto")
    void adminListByCountry() {
        JsonNode currentPage = get(ADMIN_CATALOG + "/products?size=50&stockCountry=es", adminToken);

        assertThat(slugs(currentPage)).containsExactlyInAnyOrder("zapatillas-es-cn", "borrador-es", "sin-espejar-es");
        assertThat(countries(item(currentPage, "zapatillas-es-cn"))).containsExactly("CN", "ES");
        // Sin filtro, el admin ve TODO como siempre (cualquier estado, con o sin imagen).
        assertThat(get(ADMIN_CATALOG + "/products?size=50", adminToken).get("totalElements").asLong()).isEqualTo(5);
    }

    @Test
    @DisplayName("Exportar e importar conserva los países (así viajan por el bus de PRE a PRO)")
    void exportAndImportKeepTheCountries() {
        String fila = """
                {"categorySlug":"ropa","externalId":"BUS-1","titleEs":"Mochila de viaje","price":12.5,
                 "shippingCny":5,"ivaCny":1,"hsCode":"610910","weightGrams":200,"imageUrls":["https://cdn.nx036.test/img/BUS-1.jpg"],
                 "stockCountries":["cn","es"]}
                """;
        bulk("[" + fila + "]");
        UUID id = jdbcTemplate.queryForObject("SELECT id FROM product WHERE external_id = 'BUS-1'", UUID.class);
        assertThat(codes(id)).containsExactly("CN", "ES");

        JsonNode exported = get(ADMIN_CATALOG + "/products/" + id + "/export", adminToken);
        assertThat(countries(exported)).containsExactly("CN", "ES");

        // El destino (PRO) no tiene los países: se borran y se reimporta lo exportado.
        jdbcTemplate.update("DELETE FROM product_stock_country WHERE product_id = ?", id);
        bulk("[" + exported + "]");
        assertThat(codes(id)).containsExactly("CN", "ES");

        // Una carga que no habla de países NO los borra (la reimportación del scraper no puede llevárselos).
        bulk("[" + fila.replaceAll(",\\s*\"stockCountries\":\\[[^]]*]", "") + "]");
        assertThat(codes(id)).containsExactly("CN", "ES");

        // Pero una lista vacía sí los quita: el bus es un «así queda ahora».
        bulk("[" + fila.replaceAll("\"stockCountries\":\\[[^]]*]", "\"stockCountries\":[]") + "]");
        assertThat(codes(id)).isEmpty();
    }

    /* ============================================================================================ */

    private List<String> codes(UUID id) {
        return jdbcTemplate.queryForList(
                "SELECT country_code FROM product_stock_country WHERE product_id = ? ORDER BY country_code",
                String.class, id);
    }

    private void evictCaches() {
        for (String name : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private void country(UUID productId, String codeText) {
        jdbcTemplate.update("INSERT INTO product_stock_country (product_id, country_code) VALUES (?, ?)", productId,
                codeText);
    }

    private UUID product(String slug, String title, String priceCny, String status, boolean mirroring) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, supplier_id, category_id, title_zh, "
                + "status, base_price, currency, rating, review_count, monthly_sales, trend_score, ship_from, "
                + "free_shipping, self_pickup, has_video, inventory_count, moq, shipping_cny, iva_cny, "
                + "shipping_user_cny, created_at, updated_at, ingested_at) VALUES (?, ?, ?, '1688', ?, ?, ?, ?, ?, "
                + "'CNY', 4.0, 0, 10, 1, 'CN', false, false, false, 100, 1, 5, 1, 0, ?, ?, ?)", id, slug, "EXT-" + slug,
                supplier, category, title, status, new BigDecimal(priceCny), now, now, now);
        jdbcTemplate.update(
                "INSERT INTO product_image (id, product_id, position, role, source_url, cdn_url) "
                        + "VALUES (gen_random_uuid(), ?, 0, 'MAIN', ?, ?)",
                id, "https://origen.test/" + slug + ".jpg",
                mirroring ? "https://cdn.nx036.test/img/" + slug + ".jpg" : null);
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, description) "
                + "VALUES (gen_random_uuid(), ?, 'es', ?, ?)", id, title, title + " — descripción");
        return id;
    }

    private JsonNode get(String uri, String token) {
        WebTestClient.RequestHeadersSpec<?> spec = client.get().uri(uri);
        if (token != null) {
            spec = spec.header(AUTH, "Bearer " + token);
        }
        JsonNode body = spec.exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult()
                .getResponseBody();
        assertThat(body).as("cuerpo de %s", uri).isNotNull();
        return body;
    }

    private JsonNode put(UUID id, String json) {
        return client.put().uri(ADMIN_CATALOG + "/products/" + id).header(AUTH, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
    }

    private void bulk(String jsonArray) {
        client.post().uri(ADMIN_CATALOG + "/products/bulk").header(AUTH, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(jsonArray).exchange().expectStatus().isOk();
    }

    private static List<String> slugs(JsonNode currentPage) {
        List<String> output = new ArrayList<>();
        currentPage.get("items").forEach(n -> output.add(n.get("slug").asText()));
        return output;
    }

    private static JsonNode item(JsonNode currentPage, String slug) {
        for (JsonNode n : currentPage.get("items")) {
            if (slug.equals(n.get("slug").asText())) {
                return n;
            }
        }
        throw new AssertionError("No está en la página " + slug);
    }

    private static List<String> countries(JsonNode node) {
        List<String> output = new ArrayList<>();
        node.get("stockCountries").forEach(n -> output.add(n.asText()));
        return output;
    }
}
