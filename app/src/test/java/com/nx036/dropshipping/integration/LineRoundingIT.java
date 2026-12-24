package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Certificación CALC-DIV: el importe que se cobra en la divisa del cliente, comprobado AL CÉNTIMO contra
 * cifras calculadas a mano.
 *
 * <p><b>El defecto que fija esta clase.</b> El importe en la divisa del cliente se obtenía convirtiendo
 * el precio UNITARIO, redondeándolo y multiplicándolo por la cantidad. Con un artículo de 0,15 $ y el
 * euro a 0,92, la unidad son 0,138 € que en pantalla se leen <b>0,14 €</b>; por cien unidades eso da
 * <b>14,00 €</b>, cuando lo que se compra son 15,00 $ = <b>13,80 €</b>. Veinte céntimos de más, un
 * <b>+1,45 % sistemático</b>, y la pasarela liquidaba esa cifra. Desde el 14-ago-2026 el importe de cada
 * línea se multiplica en dólares y se convierte UNA sola vez, al final ({@code OrderAmounts.lineSubtotal}).
 *
 * <p><b>La contrapartida.</b> Si el importe de la línea deja de ser «unitario × cantidad», el cliente no
 * puede cuadrar el subtotal multiplicando lo que ve. Por eso el importe de línea se PUBLICA junto al
 * unitario —«0,14 € /ud · 13,80 €»— y aquí se comprueba que sumando esos importes se llega exactamente
 * al subtotal.
 *
 * <p><b>DEFECTO VIVO (14-ago-2026).</b> Esa publicación llegó al carrito ({@code /api/catalog/cart-quote})
 * y a la ficha del pedido ({@code /api/me/orders/{id}}), pero NO a la vista previa del checkout: el
 * {@code QuoteResponse} de {@code ShippingQuoteController} no expone ni {@code items} ni
 * {@code subtotalFormatted}, aunque {@code CheckoutPreviewService} ya calcula las líneas
 * ({@code Preview.lines()}, con {@code unitFormatted} y {@code lineSubtotalFormatted}) y las documenta
 * como publicadas. Las dos pruebas que lo comprueban quedan {@code @Disabled} con el detalle exacto; el
 * IMPORTE que se cobra es correcto en las dos, lo que falta es el desglose que permite cuadrarlo.
 *
 * <p><b>Datos de partida</b> (sembrados en cada prueba, porque {@code BaseIntegration} vacía las tablas):
 * <ul>
 *   <li>USD = 1,00 y EUR = 0,92 en {@code currency_rate};</li>
 *   <li>producto en USD ({@code currency='USD'}) a 0,15 $ y SIN reglas de margen → el precio de venta es
 *       el coste, así que el número esperado se escribe a mano;</li>
 *   <li>zona de envío con porte plano de 5,00 $ y sin IVA ni aduanas configurados.</li>
 * </ul>
 */
// Sin reparto en bultos de 2 kg (13-dic-2026): estas pruebas miden importes de línea, redondeos y
// desbordamientos con cantidades enormes, no el envío. El reparto lo prueban QuoteByParcelsTest y
// SplitIntoParcelsOf2KgTest.
@org.springframework.test.context.TestPropertySource(properties = {"nexadrop.yunexpress.max-parcel-weight-grams=0",
        "nexadrop.envio.max-peso-por-bulto-gramos=0"})
@Tag("currency")
@Tag("pricing")
@Tag("orders")
class LineRoundingIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String QUOTE = "/api/shipping/quote";
    private static final String CART = "/api/catalog/cart-quote";
    private static final String ADDRESSES = "/api/me/addresses";
    private static final String MY_ORDERS = "/api/me/orders";
    private static final String CURRENCY_HEADER = "X-Currency";

    private static final String COUNTRY = "ES";
    /** Porte plano, para que el envío no dependa del peso ni mueva la cuenta del subtotal. */
    private static final int SHIPPING_CENTS = 500;
    /** El artículo del caso: 15 céntimos de dólar. */
    private static final String FIFTEEN_CENT_PRICE = "0.1500";
    /** Euro por dólar. Todos los importes esperados de la clase salen de multiplicar por esta tasa. */
    private static final String EURO = "0.92";

    private static final long AMPLE_BALANCE = 50_000_000L;

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    @Autowired
    private MarginService marginService;
    @Autowired
    private CurrencyRateService currencies;

    private UUID userId;
    private String token;
    private UUID productId;
    private UUID addressId;

    @BeforeEach
    void prepareScenario() {
        // La caché de reglas de margen se calienta al arrancar el contexto, ANTES del TRUNCATE: sin
        // invalidarla la primera prueba tarificaría con el margen de los seeds.
        marginService.invalidateCache();
        seedCurrency("USD", "US Dollar", "$", "en-US", "1.00");
        seedCurrency("EUR", "Euro", "€", "es-ES", EURO);
        // La caché de divisas (TTL 5 min) también sobrevive al TRUNCATE; overrideRate es el único punto
        // público que la vuelve a leer de la tabla, y con USD = 1 la operación es neutra.
        currencies.overrideRate("USD", BigDecimal.ONE);

        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "divisas@nx036.local", "USER");
        insertUser(userId, "divisas@nx036.local");
        creditWallet(userId, AMPLE_BALANCE);
        insertZone(COUNTRY, SHIPPING_CENTS);
        productId = insertProduct(FIFTEEN_CENT_PRICE);
        addressId = createAddress(COUNTRY);
    }

    /* ==================================================================================
     *  A · El caso exacto: 0,15 $ × 100 al cambio 0,92 son 13,80 €
     * ================================================================================== */

    @Test
    @DisplayName("100 unidades de 0,15 $ se cobran a 13,80 €, no a 14,00 €")
    void hundredUnitsOfFifteenCentsAreChargedAtThirteenEighty() {
        JsonNode cart = body(quoteCart(100));

        // 0,15 × 0,92 = 0,138 → el unitario que ve el cliente es 0,14 €...
        assertThat(amount(cart.get("items").get(0).get("unitFormatted").asText())).isEqualByComparingTo("0.14");
        // ...pero la línea son 100 × 0,15 = 15,00 $, y ESO convertido da 13,80 €.
        assertThat(amount(cart.get("items").get(0).get("lineTotalFormatted").asText()))
                .as("0,14 € × 100 = 14,00 € era el cobro inflado: 20 céntimos de más, un +1,45 %")
                .isEqualByComparingTo("13.80");
        assertThat(amount(cart.get("subtotalFormatted").asText())).isEqualByComparingTo("13.80");
    }

    @Test
    @DisplayName("la vista previa del checkout enseña el mismo importe de línea y el mismo subtotal")
    void thePreviewShowsTheSameLineAmount() {
        JsonNode previousOne = body(quote(100));

        assertThat(amount(previousOne.get("items").get(0).get("unitFormatted").asText())).isEqualByComparingTo("0.14");
        assertThat(amount(previousOne.get("items").get(0).get("lineTotalFormatted").asText()))
                .isEqualByComparingTo("13.80");
        assertThat(amount(previousOne.get("subtotalFormatted").asText())).isEqualByComparingTo("13.80");
        // 13,80 de producto + 4,60 de envío (5,00 $ × 0,92) = 18,40 €, sin IVA ni aduanas configurados.
        assertThat(amount(previousOne.get("shippingFormatted").asText())).isEqualByComparingTo("4.60");
        assertThat(amount(previousOne.get("totalFormatted").asText())).isEqualByComparingTo("18.40");
    }

    @Test
    @DisplayName("la ficha del pedido cobrado repite las mismas cifras que la vista previa")
    void theOrderDetailRepeatsThePreviewFigures() {
        JsonNode previousOne = body(quote(100));
        JsonNode created = body(checkout(100));

        JsonNode detail = body(client.get().uri(MY_ORDERS + "/" + created.get("id").asText())
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).header(CURRENCY_HEADER, "EUR").exchange()
                .expectStatus().isOk());

        assertThat(amount(detail.get("items").get(0).get("lineTotalFormatted").asText())).isEqualByComparingTo("13.80");
        assertThat(amount(detail.get("subtotalFormatted").asText())).isEqualByComparingTo("13.80");
        assertThat(amount(detail.get("totalFormatted").asText()))
                .as("lo que se le enseñó antes de pagar es lo que dice su pedido, al céntimo")
                .isEqualByComparingTo(amount(previousOne.get("totalFormatted").asText()));
    }

    @Test
    @DisplayName("en dólares el pedido sigue costando 15,00 $: el canónico no se toca")
    void inDollarsTheOrderStillCostsFifteenDollars() {
        // La corrección es de CONVERSIÓN: en la moneda canónica el precio unitario ES el precio con dos
        // decimales, así que multiplicarlo por la cantidad ya era exacto y aquí no puede cambiar nada.
        JsonNode order = body(checkoutInDollars(100));

        assertThat(centimos(order, "subtotal")).isEqualTo(1500);
        assertThat(centimos(order, "total")).isEqualTo(1500 + SHIPPING_CENTS);
        // Y del monedero (que lleva dólares) sale exactamente el total canónico.
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - (1500 + SHIPPING_CENTS));
    }

    /* ==================================================================================
     *  B · Los bordes: una unidad, medio céntimo y varias líneas
     * ================================================================================== */

    @Test
    @DisplayName("con una sola unidad no cambia nada: 0,15 $ siguen siendo 0,14 €")
    void withASingleUnitNothingChanges() {
        JsonNode cart = body(quoteCart(1));

        // Sin cantidad que multiplicar no hay redondeo que multiplicar: unitario e importe coinciden.
        assertThat(amount(cart.get("items").get(0).get("unitFormatted").asText())).isEqualByComparingTo("0.14");
        assertThat(amount(cart.get("items").get(0).get("lineTotalFormatted").asText())).isEqualByComparingTo("0.14");
    }

    @Test
    @DisplayName("un importe de línea que cae en medio céntimo redondea hacia arriba")
    void anAmountOnHalfACentRoundsUp() {
        // Con el euro a 0,875, tres unidades de 0,20 $ son 0,60 $ × 0,875 = 0,525 € EXACTOS. HALF_UP lo
        // sube a 0,53 €; truncar dejaría 0,52 y el cobro saldría un céntimo barato.
        seedCurrency("EUR", "Euro", "€", "es-ES", "0.875");
        currencies.overrideRate("USD", BigDecimal.ONE);
        productId = insertProduct("0.2000");

        JsonNode cart = body(quoteCart(3));

        assertThat(amount(cart.get("items").get(0).get("lineTotalFormatted").asText()))
                .as("0,525 € sube a 0,53, nunca baja a 0,52").isEqualByComparingTo("0.53");
    }

    @Test
    @DisplayName("con varias líneas distintas, la suma de los importes de línea ES el subtotal")
    void severalDifferentLinesAddUpExactlyToTheSubtotal() {
        // 0,15 $ × 100 = 15,00 $ × 0,92 = 13,80    → 13,80 €
        // 1,99 $ ×   3 =  5,97 $ × 0,92 =  5,4924  →  5,49 €
        // 7,05 $ ×   7 = 49,35 $ × 0,92 = 45,402   → 45,40 €
        // Subtotal = 64,69 €. Multiplicando unitarios redondeados saldría 64,92 €: 23 céntimos de más.
        UUID almostTwoDollars = insertProduct("1.9900");
        UUID sevenDollars = insertProduct("7.0500");
        String body = """
                [{"productId":"%s","quantity":100},{"productId":"%s","quantity":3},
                 {"productId":"%s","quantity":7}]
                """.formatted(productId, almostTwoDollars, sevenDollars);

        JsonNode cart = body(client.post().uri(CART).header(CURRENCY_HEADER, "EUR")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk());

        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode line : cart.get("items")) {
            sum = sum.add(amount(line.get("lineTotalFormatted").asText()));
        }
        assertThat(sum).isEqualByComparingTo("64.69");
        assertThat(amount(cart.get("subtotalFormatted").asText()))
                .as("sumando los importes que se enseñan se llega al subtotal, sin céntimos sueltos")
                .isEqualByComparingTo(sum);
        assertThat(sum).as("64,92 € era la suma de unitarios redondeados").isNotEqualByComparingTo("64.92");
    }

    @Test
    @DisplayName("con varias líneas, la vista previa y el pedido cobrado siguen coincidiendo al céntimo")
    void withSeveralLinesPreviewAndChargeMatch() {
        UUID almostTwoDollars = insertProduct("1.9900");
        String lines = """
                {"productId":"%s","quantity":100},{"productId":"%s","quantity":3}
                """.formatted(productId, almostTwoDollars);

        JsonNode previousOne = body(client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header(CURRENCY_HEADER, "EUR").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"country\":\"" + COUNTRY + "\",\"region\":null,\"items\":[" + lines + "]}").exchange()
                .expectStatus().isOk());
        JsonNode created = body(client.post().uri(CHECKOUT).header("Idempotency-Key", UUID.randomUUID().toString())
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).header(CURRENCY_HEADER, "EUR")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"shippingAddressId\":\"" + addressId
                        + "\",\"paymentMethod\":\"WALLET\"," + "\"items\":[" + lines + "]}")
                .exchange().expectStatus().isCreated());

        JsonNode detail = body(client.get().uri(MY_ORDERS + "/" + created.get("id").asText())
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).header(CURRENCY_HEADER, "EUR").exchange()
                .expectStatus().isOk());

        // 13,80 + 5,49 = 19,29 € de producto, más 4,60 € de envío = 23,89 €.
        assertThat(amount(previousOne.get("subtotalFormatted").asText())).isEqualByComparingTo("19.29");
        assertThat(amount(detail.get("subtotalFormatted").asText())).isEqualByComparingTo("19.29");
        assertThat(amount(detail.get("totalFormatted").asText()))
                .isEqualByComparingTo(amount(previousOne.get("totalFormatted").asText()));
        assertThat(amount(detail.get("totalFormatted").asText())).isEqualByComparingTo("23.89");
    }

    /* ==================================================================================
     *  Utilidades
     * ================================================================================== */

    private WebTestClient.ResponseSpec quoteCart(int quantity) {
        String body = "[{\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}]";
        return client.post().uri(CART).header(CURRENCY_HEADER, "EUR").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange().expectStatus().isOk();
    }

    private WebTestClient.ResponseSpec quote(int quantity) {
        String body = """
                {"country":"%s","region":null,"items":[{"productId":"%s","quantity":%d}]}
                """.formatted(COUNTRY, productId, quantity);
        return client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token)).header(CURRENCY_HEADER, "EUR")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk();
    }

    private WebTestClient.ResponseSpec checkout(int quantity) {
        return checkout(quantity, "EUR");
    }

    /** Sin cabecera de divisa: la respuesta del checkout viene en la moneda canónica (dólares). */
    private WebTestClient.ResponseSpec checkoutInDollars(int quantity) {
        return checkout(quantity, null);
    }

    private WebTestClient.ResponseSpec checkout(int quantity, String currency) {
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\","
                + "\"items\":[{\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}]}";
        WebTestClient.RequestBodySpec request = client.post().uri(CHECKOUT)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).contentType(MediaType.APPLICATION_JSON);
        if (currency != null) {
            request = request.header(CURRENCY_HEADER, currency);
        }
        return request.bodyValue(body).exchange().expectStatus().isCreated();
    }

    private JsonNode body(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("respuesta no es JSON: " + text, e);
        }
    }

    /**
     * Importe de una cadena YA formateada por el backend ("13,80 €"). El locale del euro es es-ES: punto
     * de miles y coma decimal. Se descarta todo lo que no sea cifra o separador —símbolo y espacio, que
     * según la versión de CLDR puede ser duro o fino— para que el caso mida el importe y no la máquina
     * virtual donde corre.
     */
    private static BigDecimal amount(String formatted) {
        String cleaned = formatted.replaceAll("[^0-9,.-]", "").replace(".", "").replace(',', '.');
        return new BigDecimal(cleaned);
    }

    private static int centimos(JsonNode node, String campo) {
        JsonNode valor = node.get(campo);
        assertThat(valor).as("falta el campo monetario «%s» en la respuesta: %s", campo, node).isNotNull();
        return valor.decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /* ---------- Siembra ---------- */

    private void seedCurrency(String codeText, String name, String symbol, String locale, String rate) {
        jdbcTemplate.update(
                "INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active)"
                        + " VALUES (gen_random_uuid(), ?, ?, ?, ?, ?::numeric, TRUE) ON CONFLICT (code) DO UPDATE"
                        + " SET rate_vs_usd = EXCLUDED.rate_vs_usd, active = TRUE",
                codeText, name, symbol, locale, rate);
    }

    private void insertUser(UUID id, String email) {
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", id, email);
    }

    private void creditWallet(UUID id, long centimos) {
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", id, centimos);
    }

    private void insertZone(String country, int baseCents) {
        jdbcTemplate.update(
                "INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone,"
                        + " base_cents, per_kg_cents, eta_min_days, eta_max_days, enabled)"
                        + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, 'EU', ?, 0, 5, 10, true)",
                country, country, baseCents);
    }

    /** Producto tarifado en USD y sin regla de margen: el precio de venta ES el precio sembrado. */
    private UUID insertProduct(String basePrice) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, title_zh, status, moq,"
                + " base_price, currency, shipping_cny, iva_cny, weight_grams, created_at, updated_at)"
                + " VALUES (?, ?, ?, 'TEST', 'Producto de prueba', 'ACTIVE', 1, ?::numeric,"
                + " 'USD', 0, 0, 500, now(), now())", id, "producto-" + suffix, "ext-" + suffix, basePrice);
        return id;
    }

    private UUID createAddress(String country) {
        String body = """
                {"fullName":"Comprador de prueba","phone":"+34600000000","line1":"Gran Via 1",
                 "city":"Madrid","postalCode":"28013","country":"%s","isDefault":true}
                """.formatted(country);
        JsonNode created = body(client.post().uri(ADDRESSES).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(created.get("id").asText());
    }

    private long balanceInDb() {
        Long balance = jdbcTemplate.queryForObject("SELECT balance_usd_cents FROM wallet WHERE user_id = ?", Long.class,
                userId);
        return balance == null ? 0L : balance;
    }
}
