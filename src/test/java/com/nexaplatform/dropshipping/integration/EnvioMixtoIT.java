package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
 * real: dos bolsos (sin batería) y dos relojes con pila a España (19-dic-2026).
 *
 * <p>Antes de este cambio ese carrito devolvía {@code SIN_CANAL_ADMISIBLE}. Aquí se comprueba el recorrido entero:
 * la cotización ofrece la combinada {@code THPHR+THZXR} (tipo {@code MIXTA}) junto a la línea común, el cobro y la vista
 * previa coinciden, y el pedido guarda su plan en {@code order_shipping_group} con la línea y el porte de cada clase.
 *
 * <p><b>Qué NO cubre.</b> No emite las guías: el transportista es un doble (la cotización real es una llamada a
 * YunExpress con credenciales de producción), y las líneas y reglas de mercancía sí son las reales del contrato. La
 * emisión por canal de cada bulto la prueba {@code YunExpressPedidoDivididoTest}, y la certificación en PRE la guía real.
 */
class EnvioMixtoIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String COTIZAR = "/api/shipping/quote";
    private static final String DIRECCIONES = "/api/me/addresses";
    private static final String PAIS = "ES";
    private static final String TRANSPORTISTA = "YUNEXPRESS";
    private static final long SALDO_HOLGADO = 10_000_000L;

    /** Lo que cotiza el transportista para CUALQUIER bulto: dos líneas generales y la de batería. */
    private static final List<ShippingOption> COTIZADAS = List.of(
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
    private UUID bolso;
    private UUID reloj;
    private UUID direccionId;

    @BeforeEach
    void prepararEscenario() {
        marginService.invalidateCache();
        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "mixto@nx036.local", "USER");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", userId, "mixto@nx036.local");
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", userId, SALDO_HOLGADO);
        // Los dos productos del caso real de PRE: el bolso (HS 420222, 350 g, 280x200x110 mm, sin batería) y el reloj
        // (HS 910211, 60 g, 120x100x80 mm, con pila).
        bolso = insertarProducto("420222", "NONE", 350, 280, 200, 110);
        reloj = insertarProducto("910211", "BUTTON_CELL", 60, 120, 100, 80);
        direccionId = crearDireccion();
        // Los límites de las líneas por bulto, como en producción: 2 kg y volumétrico a 8000 (12000 en la económica). La
        // base de pruebas parte vacía y sin ellos el canal cae al escalar de reserva, que no aplica volumétrico.
        for (Object[] fila : new Object[][]{{"THPHR", 8000}, {"THZXR", 8000}, {"ZBZXRPH", 12000}}) {
            jdbcTemplate.update("INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code,"
                    + " max_weight_grams, volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,"
                    + " max_height_mm, single_parcel_only, active, created_by) VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, '*',"
                    + " 2000, ?, 0, 0, 0, 0, false, true, 'it')", fila[0], fila[1]);
        }
        when(fulfillment.quote(anyString(), any())).thenReturn(
                new ShippingQuote(true, PAIS, 600, "Standard Shipping", "Standard Shipping", 5, 8, "EU", COTIZADAS));
        when(fulfillment.isSupported(anyString())).thenReturn(true);
        when(fulfillment.nombre()).thenReturn(TRANSPORTISTA);
        // YunExpress emite cada bulto por su canal: soporta el pedido dividido.
        when(fulfillment.admiteEnvioDividido()).thenReturn(true);
    }

    @Test
    @DisplayName("la cotización ofrece la combinada y la común; la combinada es MIXTA y más barata")
    void laCotizacionOfreceLaCombinadaYLaComun() {
        JsonNode previa = cuerpo(cotizarSpec(null).expectStatus().isOk());

        assertThat(previa.get("supported").asBoolean()).as("antes de este cambio: SIN_CANAL_ADMISIBLE").isTrue();
        JsonNode opciones = previa.get("options");
        assertThat(opciones).extracting(o -> o.get("code").asText()).containsExactly("THPHR+THZXR", "ZBZXRPH+THZXR",
                "THZXR");
        assertThat(opciones.get(0).get("lineType").asText()).isEqualTo("MIXTA");
        assertThat(opciones.get(0).get("amountUsdCents").asInt()).isEqualTo(600 + 990);
        assertThat(opciones.get(2).get("lineType").asText()).isEqualTo("CON_BATERIA");
        assertThat(opciones.get(2).get("amountUsdCents").asInt()).as("dos bultos por la línea común")
                .isEqualTo(2 * 990);
    }

    @Test
    @DisplayName("elegir la combinada: el pedido se cobra como la vista previa y guarda un grupo por clase")
    void elPedidoGuardaSuPlanDividido() {
        JsonNode previa = cuerpo(cotizarSpec("THPHR+THZXR").expectStatus().isOk());
        JsonNode pedido = cuerpo(checkoutSpec("THPHR+THZXR").expectStatus().isCreated());

        assertThat(previa.get("selectedShippingOptionCode").asText()).isEqualTo("THPHR+THZXR");
        assertThat(previa.get("amountUsdCents").asInt()).isEqualTo(1590);
        // Lo mostrado es lo cobrado: 4 x 10,00 $ + 15,90 $ de porte, sin impuesto ni aduana configurados.
        assertThat(pedido.get("shipping").decimalValue().movePointRight(2).intValue()).isEqualTo(1590);
        assertThat(totalCobrado()).isEqualTo(4 * 1000 + 1590);

        // El pedido: canal del grupo general y el transportista común.
        Map<String, Object> fila = jdbcTemplate.queryForMap(
                "SELECT shipping_channel_code, shipping_carrier, shipping_channel_name FROM customer_order WHERE user_id = ?",
                userId);
        assertThat(fila.get("shipping_channel_code")).isEqualTo("THPHR");
        assertThat(fila.get("shipping_carrier")).isEqualTo(TRANSPORTISTA);
        assertThat(fila.get("shipping_channel_name")).isEqualTo("Global general");

        // Y su plan: una fila por clase, con la línea, el nombre y el porte de cada una.
        List<Map<String, Object>> grupos = jdbcTemplate.queryForList(
                "SELECT g.clase, g.carrier, g.channel_code, g.channel_name, g.amount_cents FROM order_shipping_group g"
                        + " JOIN customer_order o ON o.id = g.order_id WHERE o.user_id = ? ORDER BY g.clase",
                userId);
        assertThat(grupos).hasSize(2);
        assertThat(grupos.get(0)).containsEntry("clase", "BATERIA").containsEntry("channel_code", "THZXR")
                .containsEntry("channel_name", "Global battery").containsEntry("amount_cents", 990)
                .containsEntry("carrier", TRANSPORTISTA);
        assertThat(grupos.get(1)).containsEntry("clase", "GENERAL").containsEntry("channel_code", "THPHR")
                .containsEntry("channel_name", "Global general").containsEntry("amount_cents", 600);
    }

    @Test
    @DisplayName("elegir la línea común: el pedido viaja junto y NO guarda grupos")
    void elEnvioJuntoNoGuardaGrupos() {
        JsonNode pedido = cuerpo(checkoutSpec("THZXR").expectStatus().isCreated());

        assertThat(pedido.get("shipping").decimalValue().movePointRight(2).intValue()).isEqualTo(2 * 990);
        assertThat(jdbcTemplate.queryForObject("SELECT shipping_channel_code FROM customer_order WHERE user_id = ?",
                String.class, userId)).isEqualTo("THZXR");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM order_shipping_group", Integer.class)).isZero();
    }

    @Test
    @DisplayName("un carrito SIN mezcla no ofrece combinadas: solo bolsos, como siempre")
    void sinMezclaNoHayCombinadas() {
        String cuerpo = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":null,
                 "items":[{"productId":"%s","quantity":4}]}
                """.formatted(PAIS, bolso);
        JsonNode previa = cuerpo(client.post().uri(COTIZAR).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange().expectStatus().isOk());

        assertThat(previa.get("options")).extracting(o -> o.get("lineType").asText()).doesNotContain("MIXTA");
        assertThat(previa.get("options")).extracting(o -> o.get("code").asText()).doesNotContain("THPHR+THZXR");
    }

    /* ---------- Peticiones ---------- */

    private String items() {
        return "[{\"productId\":\"" + bolso + "\",\"quantity\":2},{\"productId\":\"" + reloj + "\",\"quantity\":2}]";
    }

    private WebTestClient.ResponseSpec cotizarSpec(String canal) {
        String cuerpo = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":%s,"shippingCarrier":%s,
                 "items":%s}
                """.formatted(PAIS, canal == null ? "null" : "\"" + canal + "\"",
                canal == null ? "null" : "\"" + TRANSPORTISTA + "\"", items());
        return client.post().uri(COTIZAR).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange();
    }

    private WebTestClient.ResponseSpec checkoutSpec(String canal) {
        String cuerpo = "{\"shippingAddressId\":\"" + direccionId + "\",\"paymentMethod\":\"WALLET\","
                + "\"shippingOptionCode\":\"" + canal + "\",\"shippingCarrier\":\"" + TRANSPORTISTA + "\",\"items\":"
                + items() + "}";
        return client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(cuerpo).exchange();
    }

    /* ---------- Siembra y lecturas ---------- */

    private UUID insertarProducto(String hs, String bateria, int gramos, int largo, int ancho, int alto) {
        UUID id = UUID.randomUUID();
        String sufijo = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " shipping_cny, iva_cny, weight_grams, hs_code, battery_type, length_mm, width_mm, height_mm,"
                        + " created_at, updated_at) VALUES (?, ?, ?, 'TEST', 'Producto de prueba', 'ACTIVE', 1,"
                        + " 10.0000::numeric, 'USD', 0, 0, ?, ?, ?, ?, ?, ?, now(), now())",
                id, "producto-" + sufijo, "ext-" + sufijo, gramos, hs, bateria, largo, ancho, alto);
        return id;
    }

    private UUID crearDireccion() {
        String cuerpo = """
                {"fullName":"Comprador de prueba","phone":"+34600000000","line1":"Gran Via 1",
                 "city":"Madrid","postalCode":"28013","country":"%s","isDefault":true}
                """.formatted(PAIS);
        JsonNode creada = cuerpo(client.post().uri(DIRECCIONES).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange().expectStatus().isCreated());
        return UUID.fromString(creada.get("id").asText());
    }

    private int totalCobrado() {
        return jdbcTemplate.queryForObject("SELECT total_cents FROM customer_order WHERE user_id = ?", Integer.class,
                userId);
    }

    private JsonNode cuerpo(WebTestClient.ResponseSpec respuesta) {
        String texto = respuesta.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(texto == null ? "{}" : texto);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + texto, e);
        }
    }
}
