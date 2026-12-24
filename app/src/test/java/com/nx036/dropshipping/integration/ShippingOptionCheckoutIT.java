package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * El cliente elige la forma de envío y se le cobra ESA, de principio a fin y por HTTP.
 *
 * <p>Lo que aquí se comprueba y no puede comprobar ningún test unitario: que el canal elegido recorre
 * entero el camino —cotización → total → cobro → columna del pedido— sin perderse en ninguna de las
 * capas. El fallo que este fichero impide es el que más caro sale: enseñar el precio de un canal y
 * despachar por otro.
 *
 * <p>Se comprueba también <b>el impuesto</b>. El envío entra en la base imponible, así que elegir un
 * canal más caro no sube el total en la diferencia de porte sino en la diferencia MÁS su IVA: es la
 * razón por la que el selector recotiza contra el servidor en vez de sumar en el navegador.
 *
 * <p>El transportista se sustituye por un doble: la cotización real es una llamada a YunExpress con
 * credenciales de producción, y un test no puede depender de una red ajena ni —menos aún— gastar saldo
 * de una cuenta real. Lo que se prueba es NUESTRO camino desde que llegan las tarifas.
 */
@Tag("shipping")
@Tag("orders")
class ShippingOptionCheckoutIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String QUOTE = "/api/shipping/quote";
    private static final String ADDRESSES = "/api/me/addresses";

    private static final String COUNTRY = "ES";
    /** Precio de proveedor en USD y sin margen: el precio de venta ES el coste, 10,00 $. */
    private static final String BASE_PRICE = "10.0000";
    private static final int UNIT_CENTS = 1000;
    private static final long AMPLE_BALANCE = 10_000_000L;

    /** La línea de ropa: más barata y más rápida. Es la que cotiza el servidor si no se elige nada. */
    private static final String CHEAP_CHANNEL = "FZZXR";
    private static final int CHEAP_FREIGHT = 785;
    /** La línea generalista: más cara y más lenta, pero sirve cualquier producto. */
    private static final String EXPENSIVE_CHANNEL = "THPHR";
    private static final int EXPENSIVE_FREIGHT = 821;

    private static final List<ShippingOption> QUOTED = List.of(
            new ShippingOption(CHEAP_CHANNEL, "Apparel line", CHEAP_FREIGHT, 5, 8),
            new ShippingOption(EXPENSIVE_CHANNEL, "Global line", EXPENSIVE_FREIGHT, 6, 10));

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /** El transportista, sustituido: ver la nota de la clase. */
    /**
     * Doble del transportista, declarado de la CLASE CONCRETA y no de la interfaz.
     *
     * <p>Y no es un detalle de estilo: {@code @MockitoBean} sustituye el bean existente conservando su
     * NOMBRE, {@code yunExpressFulfillmentService}. Pedido como {@code FulfillmentProvider}, el doble
     * deja de ser un {@code YunExpressFulfillmentService}, y {@code CarrierRateSyncService} —que
     * necesita el sondeo de tarifas, que solo existe en la clase— ya no puede inyectarlo: el contexto
     * entero se cae con un BeanNotOfRequiredTypeException. Como la clase implementa la interfaz, el
     * doble sigue valiendo para todo lo que esta prueba le pide.
     */
    @MockitoBean
    private YunExpressFulfillmentService fulfillment;

    @Autowired
    private MarginService marginService;

    private UUID userId;
    private String token;
    private UUID productId;
    private UUID addressId;

    @BeforeEach
    void prepareScenario() {
        marginService.invalidateCache();
        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "envio@nx036.local", "USER");
        insertUser(userId, "envio@nx036.local");
        creditWallet(userId, AMPLE_BALANCE);
        productId = insertProduct(BASE_PRICE);
        addressId = createAddress(COUNTRY);
        // La cotización del transportista: dos canales, ordenados de más barato a más caro, y
        // `amountUsdCents` = el del más barato, que es lo que devuelve el servicio real.
        when(fulfillment.quote(anyString(), any())).thenReturn(new ShippingQuote(true, COUNTRY, CHEAP_FREIGHT,
                "Standard Shipping", "Standard Shipping", 5, 8, "EU", QUOTED));
        // El checkout rechaza el destino que el transportista no cubre, antes incluso de cotizarlo.
        when(fulfillment.isSupported(anyString())).thenReturn(true);
        // Sin nombre no hay transportista al que sellar las opciones, ni regla de canal que las admita.
        when(fulfillment.name()).thenReturn("YUNEXPRESS");
    }

    @Test
    @DisplayName("la cotización publica las dos formas de envío y dice con cuál está calculada")
    void theQuoteExposesTheOptions() {
        JsonNode previousOne = quote(null);

        assertThat(previousOne.get("options")).hasSize(2);
        assertThat(previousOne.get("options").get(0).get("code").asText()).isEqualTo(CHEAP_CHANNEL);
        assertThat(previousOne.get("options").get(0).get("etaMinDays").asInt()).isEqualTo(5);
        assertThat(previousOne.get("options").get(1).get("code").asText()).isEqualTo(EXPENSIVE_CHANNEL);
        assertThat(previousOne.get("selectedShippingOptionCode").asText()).as("sin elegir nada se cotiza el más barato")
                .isEqualTo(CHEAP_CHANNEL);
        assertThat(previousOne.get("amountUsdCents").asInt()).isEqualTo(CHEAP_FREIGHT);
    }

    @Test
    @DisplayName("elegir el canal caro sube el envío de la cotización a SU tarifa")
    void choosingAChannelRequotesShipping() {
        JsonNode previousOne = quote(EXPENSIVE_CHANNEL);

        assertThat(previousOne.get("amountUsdCents").asInt()).isEqualTo(EXPENSIVE_FREIGHT);
        assertThat(previousOne.get("selectedShippingOptionCode").asText()).isEqualTo(EXPENSIVE_CHANNEL);
    }

    @Test
    @DisplayName("el impuesto se recalcula sobre el envío elegido, no sobre el más barato")
    void theTaxFollowsTheChosenShipping() {
        // La razón de que el selector recotice contra el servidor: con el 21% de IVA, elegir el canal
        // caro no cuesta 0,36 $ más, sino 0,36 $ más su impuesto. Sumar la diferencia en el navegador
        // dejaría el total corto y el cobro no cuadraría con lo enseñado.
        insertVat(COUNTRY, 2100);

        JsonNode cheap = quote(CHEAP_CHANNEL);
        JsonNode expensive = quote(EXPENSIVE_CHANNEL);

        int cheapVat = textCents(cheap.get("taxFormatted").asText());
        int expensiveVat = textCents(expensive.get("taxFormatted").asText());
        assertThat(cheapVat).isEqualTo(vatOf(UNIT_CENTS + CHEAP_FREIGHT));
        assertThat(expensiveVat).isEqualTo(vatOf(UNIT_CENTS + EXPENSIVE_FREIGHT));
        assertThat(
                textCents(expensive.get("totalFormatted").asText()) - textCents(cheap.get("totalFormatted").asText()))
                .as("la diferencia de total es la del porte MÁS su impuesto")
                .isEqualTo(EXPENSIVE_FREIGHT - CHEAP_FREIGHT + (expensiveVat - cheapVat));
    }

    @Test
    @DisplayName("el pedido se cobra por el canal elegido y lo guarda para emitir la guía por él")
    void theOrderStoresTheChosenChannel() {
        JsonNode order = checkout(EXPENSIVE_CHANNEL);

        assertThat(cents(order, "shipping")).isEqualTo(EXPENSIVE_FREIGHT);
        assertThat(cents(order, "total")).isEqualTo(UNIT_CENTS + EXPENSIVE_FREIGHT);
        assertThat(savedChannel()).as("sin la columna, la guía saldría por un canal distinto del cotizado")
                .isEqualTo(EXPENSIVE_CHANNEL);
    }

    @Test
    @DisplayName("un canal que no cotiza no abarata el pedido: se cobra el más barato de los que sí")
    void aMadeUpChannelDoesNotMakeTheOrderCheaper() {
        // El intento evidente: mandar el código de un postal barato —fuera del IVA prepagado, que rompe
        // el DDP— para pagar menos porte del que costará despachar.
        JsonNode previousOne = quote("CNDWA");
        assertThat(previousOne.get("amountUsdCents").asInt()).isEqualTo(CHEAP_FREIGHT);
        assertThat(previousOne.get("selectedShippingOptionCode").asText()).isEqualTo(CHEAP_CHANNEL);

        JsonNode order = checkout("CNDWA");

        assertThat(cents(order, "shipping")).isEqualTo(CHEAP_FREIGHT);
        assertThat(savedChannel()).isEqualTo(CHEAP_CHANNEL);
    }

    @Test
    @DisplayName("sin elegir forma de envío se cobra la más barata, y es la que queda guardada")
    void withoutChoosingTheCheapestIsCharged() {
        JsonNode order = checkout(null);

        assertThat(cents(order, "shipping")).isEqualTo(CHEAP_FREIGHT);
        assertThat(savedChannel()).isEqualTo(CHEAP_CHANNEL);
    }

    @Test
    @DisplayName("lo que se enseña antes de pagar es lo que se cobra, también al elegir canal")
    void previewAndChargeMatchToTheCent() {
        insertVat(COUNTRY, 2100);

        JsonNode previousOne = quote(EXPENSIVE_CHANNEL);
        JsonNode order = checkout(EXPENSIVE_CHANNEL);

        assertThat(previousOne.get("amountUsdCents").asInt()).isEqualTo(cents(order, "shipping"));
        assertThat(textCents(previousOne.get("taxFormatted").asText())).isEqualTo(cents(order, "tax"));
        assertThat(textCents(previousOne.get("totalFormatted").asText())).isEqualTo(cents(order, "total"));
    }

    /** El 21% de una base, al céntimo y redondeando como el sistema (mitad hacia arriba). */
    private static int vatOf(int baseCents) {
        return java.math.BigDecimal.valueOf(baseCents).multiply(java.math.BigDecimal.valueOf(2100))
                .divide(java.math.BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_UP).intValueExact();
    }

    /* ---------- Peticiones ---------- */

    private WebTestClient.ResponseSpec quoteSpec(String channel) {
        String body = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":%s,
                 "items":[{"productId":"%s","quantity":1}]}
                """.formatted(COUNTRY, channel == null ? "null" : "\"" + channel + "\"", productId);
        return client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private JsonNode quote(String channel) {
        return body(quoteSpec(channel).expectStatus().isOk());
    }

    private JsonNode checkout(String channel) {
        String channelJson = channel == null ? "" : ",\"shippingOptionCode\":\"" + channel + "\"";
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\"" + channelJson
                + ",\"items\":[{\"productId\":\"" + productId + "\",\"quantity\":1}]}";
        return body(client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(token))
                // La clave de idempotencia es OBLIGATORIA en todo lo que mueve dinero: sin ella el
                // servidor responde 400. Un arnés de prueba es un cliente más y tiene que mandarla.
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange().expectStatus().isCreated());
    }

    /* ---------- Lecturas y siembra ---------- */

    private String savedChannel() {
        return jdbcTemplate.queryForObject("SELECT shipping_channel_code FROM customer_order WHERE user_id = ?",
                String.class, userId);
    }

    private void insertUser(UUID id, String email) {
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", id, email);
    }

    private void creditWallet(UUID id, long cents) {
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", id, cents);
    }

    private UUID insertProduct(String basePrice) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        // La partida 6109 (camisetas de punto) no es decorativa: desde que hay dos transportistas, el
        // enrutador solo ofrece la línea de ropa —la más barata de las dos de esta prueba— si TODO el
        // pedido es textil. Un producto sin partida perdería esa opción y aquí se cotizaría la cara.
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq,"
                        + " base_price, currency, shipping_cny, iva_cny, weight_grams, hs_code, created_at,"
                        + " updated_at)" + " VALUES (?, ?, ?, 'TEST', 'Producto de prueba', 'ACTIVE', 1, ?::numeric,"
                        + " 'USD', 0, 0, 500, '610910', now(), now())",
                id, "producto-" + suffix, "ext-" + suffix, basePrice);
        return id;
    }

    private void insertVat(String country, int rateBps) {
        jdbcTemplate.update(
                "INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active,"
                        + " created_at, updated_at) VALUES (gen_random_uuid(), ?, 'IVA', ?, true, now(), now())",
                country, rateBps);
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

    /* ---------- Utilidades ---------- */

    private JsonNode body(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + text, e);
        }
    }

    private static int cents(JsonNode node, String field) {
        JsonNode value = node.get(field);
        assertThat(value).as("falta el campo monetario «%s» en la respuesta: %s", field, node).isNotNull();
        return value.decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Céntimos de un importe ya formateado por el backend ("$17.85"). */
    private static int textCents(String formatted) {
        String cleaned = formatted.replace(",", "").replaceAll("[^0-9.\\-]", "");
        return new java.math.BigDecimal(cleaned).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }
}
