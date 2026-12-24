package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Políticas de Google Play: la app móvil (cabecera {@code X-Client: mobile}) no enseña ciertas categorías ni sus
 * descendientes; la web sigue igual. Se prueba por HTTP contra Postgres real, con el buscador caído (como en
 * cualquier test): el texto libre cae al SQL, que es justo el camino de la BD que también tiene que filtrar.
 *
 * <p>Lo que se rompería en producción si esto falla: una lista de la app con lencería o cuchillos (rechazo de la
 * ficha de Play), o —con las cachés compartidas— la web recibiendo el catálogo recortado de la app.
 */
@DisplayName("Categorías ocultas en la app móvil · lista, búsqueda, ficha, categorías y cachés")
@Tag("catalog")
@Tag("storefront")
class AppHiddenCategoriesIT extends BaseIntegration {

    private static final String PRODUCTS = "/api/catalog/products";
    private static final String CLIENT = "X-Client";
    private static final String AUTH = "Authorization";
    private static final String CLOTHING = "camiseta-de-algodon";
    private static final String LINGERIE = "conjunto-de-encaje";
    private static final String CHILD = "body-de-encaje";

    @Autowired
    private CacheManager cacheManager;
    @Autowired
    private AppHiddenCategories rule;

    private String token;
    private UUID supplier;

    @BeforeEach
    void seed() {
        // La regla guarda 5 minutos el conjunto de ids ocultos y cada prueba siembra categorías con ids nuevos.
        rule.invalidate();
        for (String name : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1.00, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'CNY', 'Chinese Yuan', '¥', 'zh-CN', 7.24, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'EUR', 'Euro', '€', 'es-ES', 0.92, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, position,"
                + " channel, description, created_at, updated_at) VALUES (gen_random_uuid(), 'GLOBAL', NULL,"
                + " 'PERCENTAGE', 150.00, true, 0, 'STOREFRONT', 'global', now(), now())");
        UUID user = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at, google_linked,"
                + " marketing_opt_out, free_trial_used) VALUES (?, 'app@nx036.test', 'USER', true, now(), now(), false,"
                + " false, false)", user);
        token = "Bearer " + jwt.userToken(user, "app@nx036.test", "USER");
        supplier = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO supplier (id, external_id, source, name, country, rating, years_active,"
                        + " verified, trust_pass) VALUES (?, 'SUP-1', '1688', 'Fábrica', 'CN', 4.8, 5, true, true)",
                supplier);

        UUID clothing = category("ropa", null, false);
        // Solo la RAÍZ lleva la marca: la hija la hereda por parent_id (es lo que hace la migración v203).
        UUID lingerie = category("lenceria", null, true);
        UUID child = category("lenceria-body", lingerie, false);
        product(CLOTHING, "Camiseta de algodón", clothing);
        product(LINGERIE, "Conjunto de encaje", lingerie);
        product(CHILD, "Body de encaje", child);
    }

    private UUID category(String slug, UUID parent, boolean hidden) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO category (id, slug, parent_id, name_zh, position, active, source,"
                + " oculta_en_app) VALUES (?, ?, ?, ?, 0, true, '1688', ?)", id, slug, parent, slug, hidden);
        jdbcTemplate.update("INSERT INTO category_translation (id, category_id, language, name)"
                + " VALUES (gen_random_uuid(), ?, 'es', ?)", id, slug);
        return id;
    }

    private void product(String slug, String title, UUID category) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, supplier_id, category_id, title_zh,"
                + " status, base_price, currency, rating, review_count, monthly_sales, trend_score, ship_from,"
                + " free_shipping, self_pickup, has_video, inventory_count, moq, shipping_cny, iva_cny,"
                + " shipping_user_cny, created_at, updated_at, ingested_at) VALUES (?, ?, ?, '1688', ?, ?, ?, 'ACTIVE',"
                + " ?, 'CNY', 4.0, 0, 10, 5, 'CN', false, false, false, 100, 1, 5, 1, 0, now(), now(), now())", id,
                slug, "EXT-" + slug, supplier, category, title, new BigDecimal("10.0000"));
        jdbcTemplate.update(
                "INSERT INTO product_image (id, product_id, position, role, source_url, cdn_url)"
                        + " VALUES (gen_random_uuid(), ?, 0, 'MAIN', 'https://origen.test/x.jpg', ?)",
                id, "https://cdn.nx036.test/" + slug + ".jpg");
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, description)"
                + " VALUES (gen_random_uuid(), ?, 'es', ?, ?)", id, title, title + " descripción");
    }

    private WebTestClient.ResponseSpec get(String uri, boolean app) {
        WebTestClient.RequestHeadersSpec<?> req = client.get().uri(uri).header(AUTH, token);
        return (app ? req.header(CLIENT, "mobile") : req).exchange();
    }

    private JsonNode json(String uri, boolean app) {
        return get(uri, app).expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    }

    private static List<String> slugs(JsonNode currentPage) {
        List<String> out = new ArrayList<>();
        (currentPage.has("items") ? currentPage.get("items") : currentPage)
                .forEach(n -> out.add(n.get("slug").asText()));
        return out;
    }

    private static List<String> treeSlugs(JsonNode nodes) {
        List<String> out = new ArrayList<>();
        nodes.forEach(n -> {
            out.add(n.get("slug").asText());
            out.addAll(treeSlugs(n.get("children")));
        });
        return out;
    }

    @Test
    @DisplayName("el listado de la web trae los tres productos; el de la app, solo el que no es de una categoría oculta")
    void listing() {
        assertThat(slugs(json(PRODUCTS + "?size=50", false))).containsExactlyInAnyOrder(CLOTHING, LINGERIE, CHILD);
        assertThat(slugs(json(PRODUCTS + "?size=50", true))).containsExactly(CLOTHING);
        assertThat(json(PRODUCTS + "?size=50", true).get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("el texto libre (camino de BD cuando el buscador no responde) también filtra, y la web sigue encontrándolo")
    void textSearch() {
        assertThat(slugs(json(PRODUCTS + "?q=encaje", false))).containsExactlyInAnyOrder(LINGERIE, CHILD);
        assertThat(slugs(json(PRODUCTS + "?q=encaje", true))).isEmpty();
    }

    @Test
    @DisplayName("la caché no mezcla clientes: web, app y web otra vez dan cada una lo suyo")
    void separateCaches() {
        String uri = PRODUCTS + "?size=50";
        assertThat(slugs(json(uri, false))).hasSize(3);
        assertThat(slugs(json(uri, true))).containsExactly(CLOTHING);
        assertThat(slugs(json(uri, false))).hasSize(3);
        // Y al revés: primero la app, que es la que deja la entrada recortada.
        cacheManager.getCacheNames().forEach(n -> cacheManager.getCache(n).clear());
        assertThat(slugs(json(uri, true))).containsExactly(CLOTHING);
        assertThat(slugs(json(uri, false))).hasSize(3);
    }

    @Test
    @DisplayName("la respuesta declara Vary: X-Client para que ningún intermediario mezcle app y web")
    void varyIncludesXClient() {
        get(PRODUCTS + "?size=5", true).expectHeader().value("Vary", v -> assertThat(v).contains("X-Client"));
    }

    @Test
    @DisplayName("la ficha de un producto de categoría oculta (o de una descendiente) da 404 en la app y 200 en la web")
    void productSheet() {
        for (String slug : List.of(LINGERIE, CHILD)) {
            get(PRODUCTS + "/" + slug, true).expectStatus().isNotFound();
            get(PRODUCTS + "/" + slug, false).expectStatus().isOk();
        }
        get(PRODUCTS + "/" + CLOTHING, true).expectStatus().isOk();
    }

    @Test
    @DisplayName("la ficha servida a la web desde la caché no se cuela a la app, ni al revés")
    void productSheetWithCache() {
        get(PRODUCTS + "/" + LINGERIE, false).expectStatus().isOk();
        get(PRODUCTS + "/" + LINGERIE, true).expectStatus().isNotFound();
        get(PRODUCTS + "/" + LINGERIE, false).expectStatus().isOk();
    }

    @Test
    @DisplayName("el árbol y la lista de categorías de la app no llevan la oculta ni sus hijas; la web las lleva")
    void categoryTree() {
        assertThat(treeSlugs(json("/api/catalog/categories/tree", false))).contains("ropa", "lenceria",
                "lenceria-body");
        assertThat(treeSlugs(json("/api/catalog/categories/tree", true))).containsExactly("ropa");
        assertThat(treeSlugs(json("/api/catalog/categories", true))).containsExactly("ropa");
    }

    @Test
    @DisplayName("abrir una categoría oculta, sus hijas, su miga o su listado de productos: 404 en la app")
    void hiddenCategoryIs404() {
        for (String uri : List.of("/api/catalog/categories/lenceria", "/api/catalog/categories/lenceria-body",
                "/api/catalog/categories/lenceria-body/breadcrumb", "/api/catalog/categories/lenceria/products")) {
            get(uri, true).expectStatus().isNotFound();
            get(uri, false).expectStatus().isOk();
        }
    }

    @Test
    @DisplayName("los más vendidos y la portada de la app tampoco llevan productos de categorías ocultas")
    void bestSellersAndHomePage() {
        assertThat(slugs(json("/api/catalog/bestsellers?size=50", false))).containsExactlyInAnyOrder(CLOTHING, LINGERIE,
                CHILD);
        assertThat(slugs(json("/api/catalog/bestsellers?size=50", true))).containsExactly(CLOTHING);
        JsonNode homePage = json("/api/catalog/home/sections?perSection=20", true);
        homePage.get("sections").forEach(s -> assertThat(slugs(s.get("items"))).doesNotContain(LINGERIE, CHILD));
    }

    @Test
    @DisplayName("favoritos: un producto oculto que el usuario guardó no aparece en la app")
    void favorites() {
        UUID lingerie = jdbcTemplate.queryForObject("SELECT id FROM product WHERE slug = ?", UUID.class, LINGERIE);
        client.post().uri("/api/me/favorites/" + lingerie).header(AUTH, token).exchange().expectStatus().isOk();

        assertThat(slugs(json("/api/me/favorites", false))).containsExactly(LINGERIE);
        assertThat(slugs(json("/api/me/favorites", true))).isEmpty();
    }
}
