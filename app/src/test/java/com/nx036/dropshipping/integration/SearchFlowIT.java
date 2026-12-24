package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Búsqueda del escaparate de punta a punta: los 8 idiomas, acentos, chino, plurales y erratas — y, sobre
 * todo, que NO devuelva lo que no se ha pedido.
 *
 * <p><b>Qué camino se está probando.</b> El motor principal es OpenSearch, pero el perfil de test lo apunta a
 * un puerto CERRADO ({@code 127.0.0.1:1}), de modo que el buscador nunca responde. Ese es justamente el
 * escenario que interesa blindar: cuando el buscador no responde, {@code ProductSearchService} devuelve
 * {@code Optional.empty()} y el catálogo cae al <b>fallback SQL</b> ({@code searchStorefront} con
 * {@code nx_norm}/{@code nx_wmatch}). Estos tests recorren ese fallback, que es el que tiene que sostener la
 * tienda cuando el índice se cae o aún no está construido — exactamente el fallo que dejó dos entornos sin
 * arrancar con la suite en verde.
 *
 * <p>El puerto cerrado no es un detalle de fontanería: mientras el perfil apuntaba a {@code localhost:9200},
 * la suite consultaba el buscador REAL de la máquina de quien la ejecutase. Ese índice nunca contiene los
 * productos que aquí se siembran por {@code jdbcTemplate}, así que TODA búsqueda devolvía cero y estos
 * mismos tests pasaban en CI (sin buscador) y fallaban en local (con buscador levantado). Ver el comentario
 * de {@code nexadrop.opensearch.uris} en {@code application-test.yml}.
 *
 * <p><b>Precisión: por qué las erratas y los plurales sí, y los vecinos no.</b> El match difuso usa el
 * operador de similitud ESTRICTA de palabra de {@code pg_trgm}. Los valores medidos sobre estos mismos datos
 * son: {@code botas}↔{@code bota militar} = 0,57; {@code zapatoss}↔{@code zapatos deportivos} = 0,70;
 * {@code botas}↔{@code botones dorados} = 0,27. El umbral configurado es 0,45 (y 0,50 el de PostgreSQL por
 * defecto, si el {@code ALTER DATABASE} de la migración no llegó a aplicarse a la conexión): las
 * aserciones de este test se cumplen con cualquiera de los dos, a propósito.
 *
 * <p>Ver {@code CatalogFlowIT} para el detalle del sembrado y de las cachés; aquí aplica lo mismo.
 */
@Tag("storefront")
@Tag("catalog")
class SearchFlowIT extends BaseIntegration {

    private static final String PRODUCTS = "/api/catalog/products";
    private static final String SEARCH = "/api/search";
    private static final String AUTH = "Authorization";
    private static final String IMG_CDN = "https://cdn.nx036.test/img/";

    private static final String SLUG_COAT = "abrigo-multilingue";
    private static final String SLUG_TRUCK = "camion-electrico";
    private static final String SLUG_BOOTS = "botas-de-agua";
    private static final String SLUG_MILITARY_BOOT = "bota-militar";
    private static final String SLUG_SHOES = "zapatos-deportivos";
    private static final String SLUG_BUTTONS = "botones-dorados";
    private static final String SLUG_SKIRT = "falda-plisada";

    /** Título en cada uno de los 8 idiomas del catálogo, para el producto multilingüe. */
    private static final Map<String, String> COAT_TITLES = new LinkedHashMap<>();
    /** Palabra con la que se busca en cada idioma (una distinta por idioma, sin solapes). */
    private static final Map<String, String> COAT_TERMS = new LinkedHashMap<>();

    static {
        COAT_TITLES.put("es", "Abrigo de invierno acolchado");
        COAT_TITLES.put("en", "Padded winter coat");
        COAT_TITLES.put("pt", "Casaco de inverno acolchoado");
        COAT_TITLES.put("fr", "Manteau matelasse pour hiver");
        COAT_TITLES.put("it", "Cappotto invernale imbottito");
        COAT_TITLES.put("de", "Gefuetterter Wintermantel");
        COAT_TITLES.put("nl", "Gewatteerde winterjas");
        COAT_TITLES.put("zh", "冬季加厚外套");

        COAT_TERMS.put("es", "abrigo");
        COAT_TERMS.put("en", "coat");
        COAT_TERMS.put("pt", "casaco");
        COAT_TERMS.put("fr", "manteau");
        COAT_TERMS.put("it", "cappotto");
        COAT_TERMS.put("de", "wintermantel");
        COAT_TERMS.put("nl", "winterjas");
        COAT_TERMS.put("zh", "外套");
    }

    @Autowired
    private CacheManager cacheManager;

    private String userToken;
    private UUID category;
    private UUID supplier;

    @BeforeEach
    void seedSearchableCatalog() {
        clearAllCaches();
        seedCurrencies();
        UUID userId = insertUser("busqueda@nx036.test");
        userToken = jwt.userToken(userId, "busqueda@nx036.test", "USER");
        supplier = insertSupplier();
        category = insertCategory();

        insertProduct(SLUG_COAT, "冬季加厚外套", COAT_TITLES);
        insertProduct(SLUG_TRUCK, "电动玩具卡车", Map.of("es", "Camión eléctrico de juguete", "en", "Electric toy truck"));
        insertProduct(SLUG_BOOTS, "雨靴", Map.of("es", "Botas de agua para lluvia", "en", "Rain boots"));
        insertProduct(SLUG_MILITARY_BOOT, "军靴", Map.of("es", "Bota militar de cuero", "en", "Leather military boot"));
        insertProduct(SLUG_SHOES, "运动鞋", Map.of("es", "Zapatos deportivos rojos", "en", "Red running shoes"));
        // Vecino trigramático de "botas" que NO debe salir al buscar botas (similitud medida: 0,27).
        insertProduct(SLUG_BUTTONS, "金色纽扣", Map.of("es", "Botones dorados", "en", "Golden buttons"));
        // Falso positivo clásico: la prenda no es unas botas, solo las menciona en su DESCRIPCIÓN.
        UUID skirt = insertProduct(SLUG_SKIRT, "百褶裙", Map.of("es", "Falda plisada", "en", "Pleated skirt"));
        jdbcTemplate.update("UPDATE product_translation SET description = ? WHERE product_id = ? AND language = 'es'",
                "Falda plisada que combina de maravilla con botas altas", skirt);
    }

    /* ============================================================================================
     * LOS 8 IDIOMAS
     * ========================================================================================== */

    @Test
    @DisplayName("Busca el mismo producto en los 8 idiomas, cada uno con su palabra")
    void searchInTheEightLanguages() {
        for (Map.Entry<String, String> input : COAT_TERMS.entrySet()) {
            String language = input.getKey();
            String term = input.getValue();

            List<String> foundOnes = search(term, language);

            assertThat(foundOnes).as("buscando '%s' en '%s'", term, language).contains(SLUG_COAT);
        }
    }

    @Test
    @DisplayName("El título se devuelve en el idioma pedido")
    void titleInTheRequestedLanguage() {
        JsonNode page = getJson(PRODUCTS + "?size=50&lang=fr&q=manteau", userToken);

        assertThat(page.get("items").get(0).get("title").asText()).isEqualTo(COAT_TITLES.get("fr"));
    }

    /* ============================================================================================
     * ACENTOS, CHINO, PLURALES Y ERRATAS
     * ========================================================================================== */

    @Test
    @DisplayName("Acentos: 'camion' encuentra 'Camión', y 'CAMIÓN' en mayúsculas también")
    void accentsAndUppercase() {
        assertThat(search("camion", "es")).contains(SLUG_TRUCK);
        assertThat(search("CAMIÓN", "es")).contains(SLUG_TRUCK);
        assertThat(search("eléctrico", "es")).contains(SLUG_TRUCK);
    }

    @Test
    @DisplayName("Chino: se busca por los caracteres del título original")
    void searchInChinese() {
        assertThat(search("外套", "zh")).contains(SLUG_COAT);
        assertThat(search("雨靴", "es")).as("el chino casa aunque el idioma activo sea otro").contains(SLUG_BOOTS);
    }

    @Test
    @DisplayName("Plurales: 'bota' encuentra las botas, y 'botas' encuentra la bota militar")
    void plurals() {
        assertThat(search("bota", "es")).contains(SLUG_BOOTS, SLUG_MILITARY_BOOT);
        assertThat(search("botas", "es")).contains(SLUG_BOOTS, SLUG_MILITARY_BOOT);
    }

    @Test
    @DisplayName("Erratas: 'zapatoss' sigue encontrando los zapatos deportivos")
    void erratas() {
        assertThat(search("zapatoss", "es")).contains(SLUG_SHOES);
    }

    /* ============================================================================================
     * SIN FALSOS POSITIVOS
     * ========================================================================================== */

    @Test
    @DisplayName("Buscar 'botas' NO devuelve 'Botones dorados' ni la falda que solo los menciona")
    void noObviousFalsePositives() {
        List<String> results = search("botas", "es");

        assertThat(results).contains(SLUG_BOOTS, SLUG_MILITARY_BOOT);
        assertThat(results).as("un vecino trigramático no es un resultado").doesNotContain(SLUG_BUTTONS);
        assertThat(results).as("la descripción solo se mira si NADA casa por título").doesNotContain(SLUG_SKIRT);
    }

    @Test
    @DisplayName("Buscar en un idioma no arrastra parecidos de otro idioma")
    void noFalsePositivesAcrossLanguages() {
        // 'coat' (en) no debe traer 'cappotto' (it) ni 'casaco' (pt) por parecido: solo casa el producto que
        // de verdad lleva la palabra, que resulta ser el mismo en todos los idiomas.
        List<String> results = search("coat", "en");

        assertThat(results).containsExactly(SLUG_COAT);
    }

    /* ============================================================================================
     * CASOS BORDE DEL TÉRMINO DE BÚSQUEDA
     * ========================================================================================== */

    @Test
    @DisplayName("Caso borde: término vacío devuelve el catálogo completo, no un error")
    void emptyTerm() {
        JsonNode page = getJson(PRODUCTS + "?size=50&q=", userToken);

        assertThat(slugs(page)).hasSize(7);
    }

    @Test
    @DisplayName("Caso borde: un solo carácter no rompe la búsqueda")
    void singleCharacterTerm() {
        List<String> results = search("a", "es");

        // 'a' aparece en casi todos los títulos: lo que importa es que responda 200 y filtre por subcadena.
        assertThat(results).contains(SLUG_BOOTS);
    }

    @Test
    @DisplayName("Caso borde: una cadena larguísima devuelve vacío, nunca un 500")
    void veryLongTerm() {
        String veryLong = "z".repeat(5000);

        assertThat(search(veryLong, "es")).isEmpty();
    }

    @Test
    @DisplayName("Caso borde: solo signos de puntuación devuelve vacío")
    void punctuationOnlyTerm() {
        assertThat(search("!!!???", "es")).isEmpty();
        assertThat(search("---", "es")).isEmpty();
    }

    /**
     * Estuvo desactivado mientras el término del usuario se interpolaba en el {@code LIKE} sin escapar sus
     * comodines: buscar {@code %} devolvía el catálogo entero y {@code %_%} cualquier producto con al menos
     * un carácter. Ya no — {@code Texts.escapeLikeWildcards} neutraliza {@code \}, {@code %} y {@code _}
     * antes de que el término llegue a la consulta, así que el test vuelve a estar activo y es el que
     * impide que la regresión vuelva.
     */
    @Test
    @DisplayName("Caso borde: los comodines de SQL en el término no deben actuar como comodines")
    void termWithSqlWildcards() {
        assertThat(search("%_%", "es")).isEmpty();
        assertThat(search("%", "es")).isEmpty();
    }

    @Test
    @DisplayName("Caso borde: un término que no existe devuelve vacío con el total a cero")
    void nonexistentTerm() {
        JsonNode page = getJson(PRODUCTS + "?size=50&lang=es&q=zzzqqqxxx", userToken);

        assertThat(slugs(page)).isEmpty();
        assertThat(page.get("totalElements").asLong()).isZero();
    }

    @Test
    @DisplayName("Caso borde: la búsqueda respeta la paginación y sus límites")
    void searchPagination() {
        JsonNode first = getJson(PRODUCTS + "?page=0&size=1&lang=es&q=bota", userToken);
        assertThat(slugs(first)).hasSize(1);
        assertThat(first.get("totalElements").asLong()).isEqualTo(2);

        JsonNode pastTheEnd = getJson(PRODUCTS + "?page=99&size=1&lang=es&q=bota", userToken);
        assertThat(slugs(pastTheEnd)).isEmpty();

        client.get().uri(PRODUCTS + "?size=0&q=bota").header(AUTH, bearer(userToken)).exchange().expectStatus()
                .isBadRequest();
    }

    /* ============================================================================================
     * FALLBACK A SQL CUANDO OPENSEARCH NO ESTÁ
     * ========================================================================================== */

    @Test
    @DisplayName("Con el buscador caído, el catálogo sigue buscando por SQL (no se deja de vender)")
    void fallbackToSqlWithOpenSearchDown() {
        // OpenSearch no está levantado en la suite: searchRelevantIds devuelve vacío y el listado resuelve el
        // texto libre contra la base de datos. Que ESTA búsqueda encuentre algo es la prueba del fallback.
        List<String> results = search("abrigo", "es");

        assertThat(results).contains(SLUG_COAT);
    }

    @Test
    @DisplayName("Con el buscador caído, /api/search se degrada a una respuesta vacía en vez de romperse")
    void searchEndpointDegrades() {
        JsonNode res = getJson(SEARCH + "?q=abrigo", userToken);

        assertThat(res.get("items").size()).isZero();
        assertThat(res.get("total").asLong()).isZero();
    }

    @Test
    @DisplayName("Caso borde: /api/search acota página y tamaño en vez de propagar el error del motor")
    void searchEndpointBoundsPagination() {
        getJson(SEARCH + "?q=abrigo&page=-1&size=0", userToken);
        getJson(SEARCH + "?q=abrigo&page=0&size=100000", userToken);
        getJson(SEARCH + "?q=abrigo&page=-5&size=-5", userToken);
        JsonNode withoutTerm = getJson(SEARCH, userToken);

        assertThat(withoutTerm.get("items").size()).isZero();
    }

    @Test
    @DisplayName("Caso borde: /api/search sin credencial es 401")
    void searchEndpointWithoutCredential() {
        client.get().uri(SEARCH + "?q=abrigo").exchange().expectStatus().isUnauthorized();
    }

    /* ============================================================================================
     * Utilidades
     * ========================================================================================== */

    /**
     * Lanza la búsqueda del escaparate y devuelve los slugs encontrados, en orden de relevancia.
     *
     * <p>El término viaja como VARIABLE de plantilla ({@code {q}}), nunca concatenado ni pre-codificado con
     * {@code URLEncoder}. Codificarlo a mano era un error de doble codificación: {@code WebTestClient} vuelve
     * a codificar la plantilla y convierte cada {@code %} en {@code %25}, así que el servidor recibía la
     * CADENA LITERAL «%e5%a4%96%e5%a5%97» en vez de «外套» (y «cami%c3%93n» en vez de «CAMIÓN»). Los términos
     * ASCII pasaban intactos, de modo que el fallo solo asomaba en chino y en acentos — y los casos borde de
     * puntuación y comodines pasaban por el motivo equivocado, buscando «%25» en lugar de «%». Con la
     * variable de plantilla, Spring codifica el valor una sola vez y con la regla estricta.
     */
    private List<String> search(String term, String language) {
        return slugs(getJson(PRODUCTS + "?size=50&lang={lang}&q={q}", userToken, language, term));
    }

    /** GET que exige 200; {@code vars} rellena las variables de plantilla ({@code {q}}) ya codificadas. */
    private JsonNode getJson(String uriTemplate, String token, Object... vars) {
        JsonNode body = client.get().uri(uriTemplate, vars).header(AUTH, bearer(token)).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(body).as("cuerpo de %s", uriTemplate).isNotNull();
        return body;
    }

    private static List<String> slugs(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("items").forEach(n -> out.add(n.get("slug").asText()));
        return out;
    }

    private void clearAllCaches() {
        for (String name : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    /** Repone las divisas que borra el TRUNCATE; sin CNY el pipeline de precios no puede convertir. */
    private void seedCurrencies() {
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1.00, true) "
                + "ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'CNY', 'Chinese Yuan', '¥', 'zh-CN', 7.24, true) "
                + "ON CONFLICT (code) DO NOTHING");
    }

    private UUID insertUser(String email) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at, google_linked, "
                + "marketing_opt_out, free_trial_used) VALUES (?, ?, 'USER', true, now(), now(), false, false, false)",
                id, email);
        return id;
    }

    private UUID insertSupplier() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name, country) "
                + "VALUES (?, 'SUP-BUSQUEDA', '1688', 'Fabrica de pruebas', 'CN')", id);
        return id;
    }

    private UUID insertCategory() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source) "
                + "VALUES (?, 'moda', '时尚', 0, true, '1688')", id);
        return id;
    }

    /**
     * Producto visible en el escaparate (ACTIVE + imagen espejada) con su título chino y una traducción por
     * cada idioma del mapa. La descripción se rellena con el propio título para que NO aporte coincidencias
     * inesperadas: las descripciones solo entran en la segunda pasada de la búsqueda.
     */
    private UUID insertProduct(String slug, String titleZh, Map<String, String> titulos) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, supplier_id, category_id, title_zh, "
                + "status, base_price, currency, rating, monthly_sales, trend_score, ship_from, free_shipping, "
                + "self_pickup, has_video, inventory_count, moq, shipping_cny, iva_cny) "
                + "VALUES (?, ?, ?, '1688', ?, ?, ?, 'ACTIVE', ?, 'CNY', 4.0, 10, 1, 'CN', false, false, false, "
                + "50, 1, 5, 1)", id, slug, "EXT-" + slug, supplier, category, titleZh, new BigDecimal("20.0000"));
        jdbcTemplate.update(
                "INSERT INTO product_image (id, product_id, position, role, source_url, cdn_url) "
                        + "VALUES (gen_random_uuid(), ?, 0, 'MAIN', ?, ?)",
                id, "https://origen.test/" + slug + ".jpg", IMG_CDN + slug + ".jpg");
        for (Map.Entry<String, String> t : titulos.entrySet()) {
            jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, description) "
                    + "VALUES (gen_random_uuid(), ?, ?, ?, ?)", id, t.getKey(), t.getValue(), t.getValue());
        }
        return id;
    }
}
