package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.infrastructure.integration.pricing.PricingCountryFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Margen POR PAÍS de punta a punta: reglas reales en {@code price_rule}, petición HTTP con la cabecera de
 * país que manda el escaparate y el precio publicado que sale por el otro lado.
 *
 * <p><b>Por qué hace falta una prueba de integración y no basta la unitaria.</b> {@code MarginService} ya
 * tiene su caso con dobles, pero ahí el país se pone a mano en el ThreadLocal. En producción la cadena tiene
 * cuatro eslabones y cualquiera de ellos rompe el cobro sin que la unitaria se entere: el filtro
 * {@link PricingCountryFilter} lee la cabecera, {@code PricingCountryHolder} la normaliza, la caché de la
 * ficha incluye —o no— el país en su clave, y la caché de reglas del margen tarda cinco minutos en
 * refrescarse. Un fallo en el eslabón de la caché es especialmente traicionero: no da error, sirve el precio
 * de OTRO país durante el TTL.
 *
 * <p><b>El escenario es el de producción.</b> Hoy hay 27 reglas GLOBAL/STOREFRONT —una por país de la UE— al
 * 104 % (el 100 % base más lo que cubre la comisión del 2 % que YunExpress cobra por adelantar el IVA) y una
 * regla GLOBAL sin país al 120 % para el resto del mundo. Ver la migración {@code schema-v107-eu-margin-seed}.
 *
 * <p><b>Los números.</b> El producto de la muestra cuesta 72,40 CNY = 10,00 $ exactos (tasa 7,24) y no lleva
 * IVA ni envío, para que el precio publicado sea SOLO el margen y cualquier desviación se lea de un vistazo:
 * <ul>
 *   <li>global 120 % → 10,00 × 2,20 = <b>22,00 $</b> (resto del mundo);</li>
 *   <li>España 104 % → 10,00 × 2,04 = <b>20,40 $</b> (UE).</li>
 * </ul>
 */
@Tag("pricing")
class MarginCountryRuleIT extends BaseIntegration {

    /** 72,40 CNY ÷ 7,24 = 10,00 $ de coste. Todos los importes de la clase derivan de aquí. */
    private static final BigDecimal BASE_CNY = new BigDecimal("72.40");

    /** Regla GLOBAL sin país: 120 % → 22,00 $. Es la que cobra todo país que no tenga la suya. */
    private static final String REST_OF_WORLD_PRICE = "$22.00";
    /** Regla GLOBAL con país: 104 % → 20,40 $. Es la que cobran los 27 de la UE. */
    private static final String EU_PRICE = "$20.40";

    private static final String PRODUCT_SHEET = "/api/catalog/products/by-id/{id}?lang=es";
    private static final String LISTING = "/api/catalog/products?size=50";
    /** Cabecera de país por IP que inyecta Cloudflare cuando el front no manda país (comprador invitado). */
    private static final String CDN_HEADER = "CF-IPCountry";

    /** Los 27 de la UE, tal cual los siembra la migración v107. */
    private static final List<String> UE_27 = List.of("AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE",
            "GR", "HU", "IE", "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE");

    @Autowired
    private MarginService margins;
    @Autowired
    private CurrencyRateService currencies;

    private UUID product;

    @BeforeEach
    void seedCurrenciesRulesAndProduct() {
        seedCurrency("USD", "US Dollar", "$", "en-US", "1.00");
        seedCurrency("CNY", "Chinese Yuan", "¥", "zh-CN", "7.24");
        // La caché de tasas (TTL 5 min) sobrevive al TRUNCATE de BaseIntegration; `overrideRate` es el único
        // punto público que la vuelve a leer de la tabla, y con USD = 1 la operación es neutra.
        currencies.overrideRate("USD", BigDecimal.ONE);

        seedGlobalRule(null, "120.00");
        seedGlobalRule("ES", "104.00");
        // El ajuste MOQ es una fila única que el TRUNCATE borra, pero el servicio conserva en memoria el
        // valor que dejó otra clase de prueba. Se repone el de producción para que el producto de la
        // muestra (MOQ 1, que no lo activa) no dependa de quién corrió antes.
        jdbcTemplate.update("INSERT INTO moq_margin_setting (id, enabled, factor_percent) VALUES (1, TRUE, 50) "
                + "ON CONFLICT (id) DO UPDATE SET enabled = TRUE, factor_percent = 50");
        margins.invalidateCache();

        product = seedProduct("camiseta-margen-por-pais");
    }

    /* ==================================================================================
     * 1. Precedencia: la regla del país gana; el resto del mundo cae a la global
     * ================================================================================== */

    @Test
    @DisplayName("Un país CON regla propia cobra su margen: España al 104 % → 20,40 $")
    void aCountryWithItsOwnRuleChargesItsMargin() {
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "ES", EU_PRICE);
    }

    @Test
    @DisplayName("Un país SIN regla propia cae a la global: México al 120 % → 22,00 $")
    void aCountryWithoutItsOwnRuleFallsBackToGlobal() {
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "MX", REST_OF_WORLD_PRICE);
    }

    @Test
    @DisplayName("Sin cabecera de país se aplica la regla global: 22,00 $")
    void withoutCountryHeaderTheGlobalOneApplies() {
        // Es el caso del robot de indexación y del cliente que llega sin proxy geolocalizador: nunca puede
        // quedarse sin precio ni caer en la regla de un país que no es el suyo.
        client.get().uri(PRODUCT_SHEET, product).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.displayFormatted").isEqualTo(REST_OF_WORLD_PRICE);
    }

    @Test
    @DisplayName("El código de país en minúsculas se normaliza y aplica igual: 'es' → 20,40 $")
    void lowercaseCountryIsNormalised() {
        // El front compone la cabecera a partir del país de registro del usuario, y ese dato ha entrado por
        // formularios y por proveedores de identidad distintos: llega en ambas cajas. Si la comparación
        // fuera sensible a mayúsculas, media UE pagaría el margen del resto del mundo sin que nadie lo viera.
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "es", EU_PRICE);
    }

    @Test
    @DisplayName("Una regla de país DESACTIVADA no gana: España vuelve a los 22,00 $ de la global")
    void aDisabledCountryRuleDoesNotBeatTheGlobalOne() {
        jdbcTemplate.update("UPDATE price_rule SET active = FALSE WHERE country_code = 'ES'");
        refreshRules();

        // Apagar la regla en el panel tiene que devolver el país a la global, no dejarlo sin margen (el
        // producto se vendería al coste) ni seguir cobrando el 104 % desde la caché.
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "ES", REST_OF_WORLD_PRICE);
    }

    /* ==================================================================================
     * 2. De dónde sale el país: cabecera del front, cabecera del CDN y prioridad entre ambas
     * ================================================================================== */

    @Test
    @DisplayName("El país por IP del CDN también decide el margen del comprador invitado")
    void cdnIpCountryDecidesTheGuestMargin() {
        // Un invitado no tiene país de registro: el único dato es el que pone Cloudflare delante.
        productSheetPriceWith(CDN_HEADER, "ES", EU_PRICE);
    }

    @Test
    @DisplayName("Un país desconocido del CDN ('XX') se ignora y cae a la global")
    void unknownCdnCountryFallsBackToGlobal() {
        // Cloudflare manda "XX" cuando no sabe de dónde viene la petición. Tomarlo por un país haría que la
        // resolución dependiera de que nadie diera de alta una regla con ese código.
        productSheetPriceWith(CDN_HEADER, "XX", REST_OF_WORLD_PRICE);
    }

    @Test
    @DisplayName("Sin usuario identificado, el país del CDN gana a la cabecera del navegador: 'MX' del front + 'ES' del CDN → 20,40 $")
    void withoutIdentifiedUserTheCdnBeatsTheBrowserHeader() {
        // El orden de resolución es: país del usuario en la base → país del CDN → cabecera del navegador.
        //
        // Hasta el 26-ago-2026 la cabecera del navegador iba primero, y con ella cualquiera podía declarar
        // el país de menor margen y pagar de menos: la pone el cliente, no la infraestructura. Se cerró
        // como fallo de seguridad, y por eso aquí gana el CDN.
        //
        // La regla de negocio —manda a dónde se ENVÍA, no desde dónde se navega— NO se pierde: para quien
        // ha entrado, el país sale de `users.country`, que es el de registro y va por delante de las dos
        // cabeceras. Lo que ya no se acepta es la palabra del navegador de un anónimo.
        client.get().uri(PRODUCT_SHEET, product).header(PricingCountryFilter.HEADER_COUNTRY, "MX")
                .header(CDN_HEADER, "ES").exchange().expectStatus().isOk().expectBody().jsonPath("$.displayFormatted")
                .isEqualTo(EU_PRICE);
    }

    /* ==================================================================================
     * 3. La caché de la ficha no puede mezclar países
     * ================================================================================== */

    @Test
    @DisplayName("El precio cacheado de un país no se sirve a otro")
    void cachedPriceOfOneCountryIsNotServedToAnother() {
        // La ficha se cachea cinco minutos. Si el país no formara parte de la clave, el primero en pedirla
        // fijaría el precio de todos los demás durante ese rato: un fallo silencioso, sin error ni traza, que
        // cobra de menos a media Europa o de más al resto del mundo según quién entre primero.
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "ES", EU_PRICE);
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "MX", REST_OF_WORLD_PRICE);
        // Y de vuelta: la entrada cacheada de España sigue siendo la suya.
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "ES", EU_PRICE);
    }

    /* ==================================================================================
     * 4. El escenario de producción: 27 reglas de la UE conviviendo con la global
     * ================================================================================== */

    @Test
    @DisplayName("Con las 27 reglas de la UE, cada país europeo cobra 20,40 $ y el resto del mundo 22,00 $")
    void the27EuRulesCoexistWithTheGlobalOne() {
        seedEu27();

        // Con 28 reglas GLOBAL activas a la vez, la del país tiene que ganar SIEMPRE: si el desempate se
        // decidiera por posición o por orden de la base, el margen de un país saldría del de otro.
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "DE", EU_PRICE);
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "PT", EU_PRICE);
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "SE", EU_PRICE);
        // Fuera de la UE, incluidos los vecinos que se confunden con ella (Reino Unido, Suiza).
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "GB", REST_OF_WORLD_PRICE);
        productSheetPriceWith(PricingCountryFilter.HEADER_COUNTRY, "US", REST_OF_WORLD_PRICE);
    }

    /* ==================================================================================
     * 5. El listado del escaparate tarifica igual que la ficha
     * ================================================================================== */

    @Test
    @DisplayName("El listado del escaparate también aplica el margen del país")
    void storefrontListingAlsoAppliesTheCountryMargin() {
        String token = bearer(jwt.userToken("USER"));

        // El listado y la ficha se tarifican y se cachean por caminos distintos: si solo uno mirara el país,
        // el cliente vería un precio en la parrilla y otro al abrir el producto.
        listingPrice(token, "ES", EU_PRICE);
        listingPrice(token, "MX", REST_OF_WORLD_PRICE);
    }

    /* ==================================================================================
     * Utilidades
     * ================================================================================== */

    /** Pide la ficha con una cabecera de país y comprueba el precio publicado. */
    private void productSheetPriceWith(String header, String country, String expectedPrice) {
        client.get().uri(PRODUCT_SHEET, product).header(header, country).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.displayFormatted").isEqualTo(expectedPrice);
    }

    /** Ídem sobre el listado del escaparate, que exige usuario autenticado. */
    private void listingPrice(String token, String country, String expectedPrice) {
        WebTestClient.BodyContentSpec body = client.get().uri(LISTING).header("Authorization", token)
                .header(PricingCountryFilter.HEADER_COUNTRY, country).exchange().expectStatus().isOk().expectBody();
        body.jsonPath("$.totalElements").isEqualTo(1);
        body.jsonPath("$.items[0].displayFormatted").isEqualTo(expectedPrice);
    }

    /**
     * Un cambio en las reglas solo se ve si se tiran las DOS cachés: la de reglas del margen (TTL 5 min) y
     * la de la ficha/listado. Es exactamente lo que hace el panel de admin al guardar una regla.
     */
    private void refreshRules() {
        margins.invalidateCache();
        clearCaches();
    }

    /** Regla GLOBAL del canal del escaparate; {@code pais} nulo = vale para cualquier país. */
    private void seedGlobalRule(String country, String percentage) {
        jdbcTemplate.update(
                "INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, "
                        + "position, channel, country_code, description) VALUES (gen_random_uuid(), 'GLOBAL', NULL, "
                        + "'PERCENTAGE', ?, TRUE, 0, 'STOREFRONT', ?, ?)",
                new BigDecimal(percentage), country, country == null ? "margen global" : "margen " + country);
    }

    /** Las 26 reglas de la UE que faltan (España ya está sembrada), como en la migración v107. */
    private void seedEu27() {
        for (String country : UE_27) {
            if (!"ES".equals(country)) {
                seedGlobalRule(country, "104.00");
            }
        }
        refreshRules();
    }

    /**
     * Producto sin IVA ni envío: así el precio publicado es exclusivamente coste × margen y el número que se
     * afirma no arrastra otros sumandos. Lleva imagen espejada porque el listado del escaparate solo enseña
     * productos ACTIVE con {@code cdn_url}.
     */
    private UUID seedProduct(String slug) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, moq, base_price, "
                        + "currency, iva_cny, shipping_cny, status, hs_code, weight_grams, inventory_count) "
                        + "VALUES (?, ?, ?, '1688', ?, 1, ?, 'CNY', 0, 0, 'ACTIVE', '610910', 500, 100)",
                id, slug, "ext-" + slug, "测试商品 " + slug, BASE_CNY);
        jdbcTemplate.update(
                "INSERT INTO product_image (id, product_id, position, role, source_url, cdn_url) "
                        + "VALUES (gen_random_uuid(), ?, 0, 'MAIN', ?, ?)",
                id, "https://origen.test/" + slug + ".jpg", "https://cdn.nx036.test/img/" + slug + ".jpg");
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, description) "
                + "VALUES (gen_random_uuid(), ?, 'es', ?, ?)", id, "Camiseta de muestra", "Descripción");
        return id;
    }

    private void seedCurrency(String codeText, String name, String symbol, String locale, String rate) {
        jdbcTemplate.update(
                "INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                        + "VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, TRUE) ON CONFLICT (code) DO UPDATE "
                        + "SET rate_vs_usd = EXCLUDED.rate_vs_usd, active = TRUE",
                codeText, name, symbol, locale, new BigDecimal(rate));
    }
}
