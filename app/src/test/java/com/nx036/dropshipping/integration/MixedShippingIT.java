package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Un pedido que MEZCLA mercancía general y con batería, de la cotización al pedido guardado, por HTTP y con la base
 * real: dos bolsos (sin batería) y cinco relojes con pila a España, que no caben en un solo paquete.
 *
 * <p>Antes de este cambio ese carrito devolvía {@code SIN_CANAL_ADMISIBLE}. Aquí se comprueba el recorrido entero:
 * la cotización ofrece la combinada {@code THPHR+THZXR} junto a la línea común, el cobro y la vista
 * previa coinciden, y el pedido guarda su plan en {@code order_shipping_group} con la línea y el porte de cada clase.
 *
 * <p><b>Qué NO cubre.</b> No emite las guías: el transportista es un doble (la cotización real es una llamada a
 * YunExpress con credenciales de producción), y las líneas y reglas de mercancía sí son las reales del contrato. La
 * emisión por canal de cada bulto la prueba {@code YunExpressSplitOrderTest}, y la certificación en PRE la guía real.
 */
@Tag("shipping")
@Tag("orders")
@Tag("fulfillment")
class MixedShippingIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String QUOTE = "/api/shipping/quote";
    private static final String ADDRESSES = "/api/me/addresses";
    private static final String COUNTRY = "ES";
    private static final String CARRIER = "YUNEXPRESS";
    private static final long AMPLE_BALANCE = 10_000_000L;

    /** Lo que cotiza el transportista para CUALQUIER bulto: dos líneas generales y la de batería. */
    private static final List<ShippingOption> QUOTED = List.of(
            new ShippingOption("THPHR", "Global general", 600, 6, 10),
            new ShippingOption("ZBZXRPH", "Economy general", 650, 7, 12),
            new ShippingOption("THZXR", "Global battery", 990, 5, 8));

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /** Doble de la CLASE CONCRETA (ver la nota de {@code ShippingOptionCheckoutIT}). */
    @MockitoBean
    private YunExpressFulfillmentService fulfillment;

    @Autowired
    private MarginService marginService;

    private UUID userId;
    private String token;
    private UUID bag;
    private UUID clock;
    private UUID addressId;

    @BeforeEach
    void prepareScenario() {
        marginService.invalidateCache();
        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "mixto@nx036.local", "USER");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", userId, "mixto@nx036.local");
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", userId, AMPLE_BALANCE);
        // Los dos productos del caso real de PRE: el bolso (HS 420222, 350 g, 280x200x110 mm, sin batería) y el reloj
        // (HS 910211, 60 g, 120x100x80 mm, con pila).
        bag = insertProduct("420222", "NONE", 350, 280, 200, 110);
        clock = insertProduct("910211", "BUTTON_CELL", 60, 120, 100, 80);
        addressId = createAddress();
        // Los límites de las líneas por bulto, como en producción: 2 kg y volumétrico a 8000 (12000 en la económica). La
        // base de pruebas parte vacía y sin ellos el canal cae al escalar de reserva, que no aplica volumétrico.
        for (Object[] row : new Object[][]{{"THPHR", 8000}, {"THZXR", 8000}, {"ZBZXRPH", 12000}}) {
            jdbcTemplate.update("INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code,"
                    + " max_weight_grams, volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,"
                    + " max_height_mm, single_parcel_only, active, created_by) VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, '*',"
                    + " 2000, ?, 0, 0, 0, 0, false, true, 'it')", row[0], row[1]);
        }
        when(fulfillment.quote(anyString(), any())).thenReturn(
                new ShippingQuote(true, COUNTRY, 600, "Standard Shipping", "Standard Shipping", 5, 8, "EU", QUOTED));
        when(fulfillment.isSupported(anyString())).thenReturn(true);
        when(fulfillment.name()).thenReturn(CARRIER);
        // YunExpress emite cada bulto por su canal: soporta el pedido dividido.
        when(fulfillment.allowsSplitShipment()).thenReturn(true);
    }

    @Test
    @DisplayName("la cotización ofrece la combinada y la común; la combinada es más barata y no se anuncia como dos envíos")
    void theQuoteOffersTheCombinedAndTheCommonOne() {
        JsonNode previousOne = body(quoteSpec(null).expectStatus().isOk());

        assertThat(previousOne.get("supported").asBoolean()).as("antes de este cambio: SIN_CANAL_ADMISIBLE").isTrue();
        JsonNode options = previousOne.get("options");
        assertThat(options).extracting(o -> o.get("code").asText()).containsExactly("THPHR+THZXR", "ZBZXRPH+THZXR",
                "THZXR");
        assertThat(options.get(0).get("lineType").asText()).as("al comprador no se le dice que va en dos")
                .isEqualTo("CON_BATERIA");
        assertThat(options.get(0).get("amountUsdCents").asInt()).isEqualTo(600 + 990);
        assertThat(options.get(2).get("lineType").asText()).isEqualTo("CON_BATERIA");
        assertThat(options.get(2).get("amountUsdCents").asInt()).as("dos bultos por la línea común").isEqualTo(2 * 990);
    }

    @Test
    @DisplayName("elegir la combinada: el pedido se cobra como la vista previa y guarda un grupo por clase")
    void theOrderSavesItsSplitPlan() {
        JsonNode previousOne = body(quoteSpec("THPHR+THZXR").expectStatus().isOk());
        JsonNode order = body(checkoutSpec("THPHR+THZXR").expectStatus().isCreated());

        assertThat(previousOne.get("selectedShippingOptionCode").asText()).isEqualTo("THPHR+THZXR");
        assertThat(previousOne.get("amountUsdCents").asInt()).isEqualTo(1590);
        // Lo mostrado es lo cobrado: 7 x 10,00 $ + 15,90 $ de porte, sin impuesto ni aduana configurados.
        assertThat(order.get("shipping").decimalValue().movePointRight(2).intValue()).isEqualTo(1590);
        assertThat(totalCharged()).isEqualTo(7 * 1000 + 1590);

        // El pedido: canal del grupo general y el transportista común.
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT shipping_channel_code, shipping_carrier, shipping_channel_name FROM customer_order WHERE user_id = ?",
                userId);
        assertThat(row.get("shipping_channel_code")).isEqualTo("THPHR");
        assertThat(row.get("shipping_carrier")).isEqualTo(CARRIER);
        assertThat(row.get("shipping_channel_name")).isEqualTo("Global general");

        // Y su plan: una fila por clase, con la línea, el nombre y el porte de cada una.
        List<Map<String, Object>> groups = jdbcTemplate.queryForList(
                "SELECT g.clase, g.carrier, g.channel_code, g.channel_name, g.amount_cents FROM order_shipping_group g"
                        + " JOIN customer_order o ON o.id = g.order_id WHERE o.user_id = ? ORDER BY g.clase",
                userId);
        assertThat(groups).hasSize(2);
        assertThat(groups.get(0)).containsEntry("clase", "BATERIA").containsEntry("channel_code", "THZXR")
                .containsEntry("channel_name", "Global battery").containsEntry("amount_cents", 990)
                .containsEntry("carrier", CARRIER);
        assertThat(groups.get(1)).containsEntry("clase", "GENERAL").containsEntry("channel_code", "THPHR")
                .containsEntry("channel_name", "Global general").containsEntry("amount_cents", 600);
    }

    @Test
    @DisplayName("elegir la línea común: el pedido viaja junto y NO guarda grupos")
    void shippingTogetherSavesNoGroups() {
        JsonNode order = body(checkoutSpec("THZXR").expectStatus().isCreated());

        assertThat(order.get("shipping").decimalValue().movePointRight(2).intValue()).isEqualTo(2 * 990);
        assertThat(jdbcTemplate.queryForObject("SELECT shipping_channel_code FROM customer_order WHERE user_id = ?",
                String.class, userId)).isEqualTo("THZXR");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM order_shipping_group", Integer.class)).isZero();
    }

    @Test
    @DisplayName("lo que cabe en un paquete va en uno: 2 bolsos y 2 relojes no se ofrecen partidos")
    void whatFitsInOneParcelIsNotOfferedSplit() {
        String body = """
                {"country":"%s","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":2}]}
                """.formatted(COUNTRY, bag, clock);
        JsonNode quote = body(client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk());

        assertThat(quote.get("supported").asBoolean()).isTrue();
        assertThat(quote.has("parcelCount")).as("el comprador no ve paquetes").isFalse();
        assertThat(quote.get("options")).extracting(o -> o.get("code").asText()).containsExactly("THZXR");
        assertThat(quote.get("options").get(0).get("amountUsdCents").asInt()).isEqualTo(990);
    }

    @Test
    @DisplayName("un carrito SIN mezcla no ofrece combinadas: solo bolsos, como siempre")
    void withoutMixThereAreNoCombined() {
        String body = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":null,
                 "items":[{"productId":"%s","quantity":4}]}
                """.formatted(COUNTRY, bag);
        JsonNode previousOne = body(client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk());

        assertThat(previousOne.get("options")).extracting(o -> o.get("lineType").asText()).doesNotContain("MIXTA");
        assertThat(previousOne.get("options")).extracting(o -> o.get("code").asText()).doesNotContain("THPHR+THZXR");
    }

    /* ---------- Peticiones ---------- */

    private String items() {
        return "[{\"productId\":\"" + bag + "\",\"quantity\":2},{\"productId\":\"" + clock + "\",\"quantity\":5}]";
    }

    private WebTestClient.ResponseSpec quoteSpec(String channel) {
        String body = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":%s,"shippingCarrier":%s,
                 "items":%s}
                """.formatted(COUNTRY, channel == null ? "null" : "\"" + channel + "\"",
                channel == null ? "null" : "\"" + CARRIER + "\"", items());
        return client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private WebTestClient.ResponseSpec checkoutSpec(String channel) {
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\","
                + "\"shippingOptionCode\":\"" + channel + "\",\"shippingCarrier\":\"" + CARRIER + "\",\"items\":"
                + items() + "}";
        return client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange();
    }

    /* ---------- Siembra y lecturas ---------- */

    private UUID insertProduct(String hs, String battery, int grams, int length, int width, int height) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " shipping_cny, iva_cny, weight_grams, hs_code, battery_type, length_mm, width_mm, height_mm,"
                        + " created_at, updated_at) VALUES (?, ?, ?, 'TEST', 'Producto de prueba', 'ACTIVE', 1,"
                        + " 10.0000::numeric, 'USD', 0, 0, ?, ?, ?, ?, ?, ?, now(), now())",
                id, "producto-" + suffix, "ext-" + suffix, grams, hs, battery, length, width, height);
        return id;
    }

    private UUID createAddress() {
        String body = """
                {"fullName":"Comprador de prueba","phone":"+34600000000","line1":"Gran Via 1",
                 "city":"Madrid","postalCode":"28013","country":"%s","isDefault":true}
                """.formatted(COUNTRY);
        JsonNode created = body(client.post().uri(ADDRESSES).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(created.get("id").asText());
    }

    private int totalCharged() {
        return jdbcTemplate.queryForObject("SELECT total_cents FROM customer_order WHERE user_id = ?", Integer.class,
                userId);
    }

    private JsonNode body(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + text, e);
        }
    }
}
