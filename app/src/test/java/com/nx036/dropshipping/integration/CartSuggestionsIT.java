package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * Lo que el carrito promete, comparado con lo que cotiza el pago, por HTTP y con la base real.
 *
 * <p>Es la prueba que sostiene la función: quien compra añade lo sugerido y ve el importe un clic después. Si la
 * sugerencia dijera otra cifra, sería peor que no sugerir nada.
 *
 * <p>El transportista es un doble que cobra por peso (3,00 $ por bulto y un centavo por gramo); las líneas de mercancía
 * y sus reglas son las reales.
 */
@Tag("orders")
@Tag("shipping")
class CartSuggestionsIT extends BaseIntegration {

    private static final String SUGGESTIONS = "/api/catalog/cart-suggestions";
    private static final String QUOTE = "/api/shipping/quote";
    private static final String COUNTRY = "ES";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @MockitoBean
    private YunExpressFulfillmentService fulfillment;

    @Autowired
    private MarginService marginService;

    private String token;
    private UUID inTheCart;
    private UUID beanie;
    private UUID withSizes;

    @BeforeEach
    void prepareScenario() {
        marginService.invalidateCache();
        UUID userId = UUID.randomUUID();
        token = jwt.userToken(userId, "peso@nx036.local", "USER");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, country, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', ?, now(), now())", userId, "peso@nx036.local", COUNTRY);
        jdbcTemplate.update("INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code,"
                + " max_weight_grams, volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,"
                + " max_height_mm, single_parcel_only, active, created_by) VALUES (gen_random_uuid(), 'YUNEXPRESS',"
                + " 'THPHR', '*', 2000, 8000, 0, 0, 0, 0, false, true, 'it')");
        inTheCart = product("en-la-cesta", 70, "NONE", 1, "ACTIVE");
        beanie = product("gorro", 30, "NONE", 1, "ACTIVE");
        withSizes = product("con-tallas", 40, "NONE", 1, "ACTIVE");
        variant(withSizes, 40);
        variant(withSizes, 90);
        product("no-cabe", 1950, "NONE", 1, "ACTIVE");
        product("con-pila", 20, "BUTTON_CELL", 1, "ACTIVE");
        product("de-dos-en-dos", 25, "NONE", 2, "ACTIVE");
        product("retirado", 25, "NONE", 1, "PAUSED");

        when(fulfillment.name()).thenReturn("YUNEXPRESS");
        when(fulfillment.isSupported(anyString())).thenReturn(true);
        when(fulfillment.billableWeight(any(), any(), any()))
                .thenAnswer(i -> i.getArgument(0, ParcelSpec.class).weightGrams());
        when(fulfillment.quote(anyString(), any())).thenAnswer(i -> {
            int cents = 300 + i.getArgument(1, ParcelSpec.class).weightGrams();
            return new ShippingQuote(true, COUNTRY, cents, "Standard Shipping", "Standard Shipping", 5, 8, "EU",
                    List.of(new ShippingOption("THPHR", "Global general", cents, 6, 10)));
        });
    }

    @Test
    @DisplayName("dice lo que pesa el paquete, lo que cabe y lo que se paga de envío")
    void saysHowFullThePackageIs() {
        JsonNode packageBox = suggest(line(inTheCart, 1)).get("parcel");

        assertThat(packageBox.get("weightGrams").asInt()).isEqualTo(70);
        assertThat(packageBox.has("parcels")).as("al comprador no se le dice en cuántos paquetes sale").isFalse();
        assertThat(packageBox.get("freeGrams").asInt()).isEqualTo(1930);
        assertThat(packageBox.get("capacityGrams").asInt()).isEqualTo(2000);
        assertThat(packageBox.get("freeShipping").asBoolean()).isFalse();
        assertThat(figures(packageBox.get("shippingFormatted"))).isEqualTo(quoted(line(inTheCart, 1))).isEqualTo(370);
    }

    @Test
    @DisplayName("solo sugiere lo que está a la venta, cabe, va suelto y no lleva batería")
    void onlySuggestsWhatCanBeAdded() {
        JsonNode suggestions = suggest(line(inTheCart, 1)).get("items");

        assertThat(suggestions).extracting(s -> UUID.fromString(s.get("id").asString()))
                .containsExactlyInAnyOrder(beanie, withSizes);
    }

    @Test
    @DisplayName("lo que dice que sube el envío es lo que sube el pago al añadirlo")
    void whatIsPromisedIsWhatCheckoutQuotes() {
        int before = quoted(line(inTheCart, 1));

        for (JsonNode s : suggest(line(inTheCart, 1)).get("items")) {
            UUID id = UUID.fromString(s.get("id").asString());
            assertThat(s.get("shippingEffect").asString()).isEqualTo("SUBE");
            assertThat(figures(s.get("shippingDeltaFormatted"))).isPositive();
            if (id.equals(beanie)) {
                assertThat(figures(s.get("shippingDeltaFormatted")))
                        .isEqualTo(quoted(line(inTheCart, 1), line(beanie, 1)) - before).isEqualTo(30);
            } else {
                // Con tallas manda la que más pesa: elegir otra solo puede salir más barato que lo prometido.
                assertThat(s.get("weightGrams").asInt()).isEqualTo(90);
                assertThat(s.get("hasVariants").asBoolean()).isTrue();
                assertThat(figures(s.get("shippingDeltaFormatted"))).isEqualTo(90);
            }
        }
    }

    /** Todos los candidatos comparten la transacción del carrito: el tropiezo de uno no puede dejar la petición en error. */
    @Test
    @DisplayName("si el pago falla con un candidato, los demás se sugieren igual")
    void aFailingCandidateDoesNotBreakTheOthers() {
        doAnswer(i -> {
            int grams = i.getArgument(1, ParcelSpec.class).weightGrams();
            if (grams == 100) {
                throw new IllegalStateException("el transportista no contesta para el gorro");
            }
            return new ShippingQuote(true, COUNTRY, 300 + grams, "Standard Shipping", "Standard Shipping", 5, 8, "EU",
                    List.of(new ShippingOption("THPHR", "Global general", 300 + grams, 6, 10)));
        }).when(fulfillment).quote(anyString(), any());

        assertThat(suggest(line(inTheCart, 1)).get("items")).extracting(s -> UUID.fromString(s.get("id").asString()))
                .containsExactly(withSizes);
    }

    @Test
    @DisplayName("sin sesión no responde: cada petición recalcula el pago varias veces")
    void requiresSession() {
        client.post().uri(SUGGESTIONS).contentType(MediaType.APPLICATION_JSON).bodyValue(body(line(inTheCart, 1)))
                .exchange().expectStatus().isUnauthorized();
    }

    /* ---------- Peticiones ---------- */

    private static String line(UUID product, int quantity) {
        return "{\"productId\":\"" + product + "\",\"quantity\":" + quantity + "}";
    }

    private static String body(String... lines) {
        return "{\"lang\":\"es\",\"country\":\"" + COUNTRY + "\",\"items\":[" + String.join(",", lines) + "]}";
    }

    private JsonNode suggest(String... lines) {
        return request(SUGGESTIONS, lines);
    }

    private int quoted(String... lines) {
        return request(QUOTE, lines).get("amountUsdCents").asInt();
    }

    private JsonNode request(String path, String... lines) {
        WebTestClient.ResponseSpec reply = client.post().uri(path).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header("X-Currency", "USD").contentType(MediaType.APPLICATION_JSON).bodyValue(body(lines)).exchange()
                .expectStatus().isOk();
        return JSON.readTree(reply.expectBody(String.class).returnResult().getResponseBody());
    }

    /** «3,70 $» o «$3.70» en centavos: aquí se compara el importe, no cómo lo escribe la máquina. */
    private static int figures(JsonNode amount) {
        return Integer.parseInt(amount.asString().replaceAll("\\D", ""));
    }

    /* ---------- Siembra ---------- */

    private UUID product(String slug, int grams, String battery, int moq, String status) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " shipping_cny, iva_cny, weight_grams, hs_code, battery_type, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'TEST', ?, ?, ?, 10.0000, 'USD', 0, 0, ?, '691200', ?, now(), now())",
                id, slug, "ext-" + slug, slug, status, moq, grams, battery);
        jdbcTemplate.update(
                "INSERT INTO product_image (id, product_id, position, role, source_url, cdn_url)"
                        + " VALUES (gen_random_uuid(), ?, 0, 'MAIN', ?, ?)",
                id, "https://origen.test/" + slug + ".jpg", "https://cdn.nx036.test/img/" + slug + ".jpg");
        return id;
    }

    private void variant(UUID product, int grams) {
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, external_id, sku, title, price, stock, weight_grams,"
                        + " active, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, ?, ?, 10.0000, 100, ?, true, now(), now())",
                product, "var-" + grams, "SKU-" + grams, "Talla " + grams, grams);
    }
}
