package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * De «checkout real» a «cuerpo de la guía que se enviaría a YunExpress», sin tocar YunExpress.
 *
 * <p><b>Qué recorre.</b> Un comprador real compra por HTTP (cotización, vista previa y cobro con el monedero); el
 * pedido queda guardado y PAGADO; un administrador lo envía al proveedor ({@code POST /api/admin/orders/{id}/forward}) y
 * el servicio de despacho ({@link FulfillmentService#createShipment}, lo mismo que llama el sondeo) emite las guías con
 * la clase REAL {@link YunExpressFulfillmentService} y el cliente REAL {@code YunExpressClient}, que habla por HTTP con
 * un servidor local que solo captura. Nada de esto puede salir a internet: la URL base es {@code 127.0.0.1} y un
 * {@code @BeforeEach} lo comprueba. PRE tiene credenciales de producción de YunExpress y cada guía es real y facturable;
 * por eso esta prueba existe: es la única forma de ver el cuerpo antes de enviarlo.
 *
 * <p><b>Qué es real.</b> El checkout (cálculo de bultos, derechos, descuento por la compra, IVA, plan de envío mixto),
 * el pedido y su plan en {@code order_shipping_group}, las líneas y reglas del contrato ({@code carrier_channel_rule},
 * {@code carrier_channel_limit}, {@code country_customs_rule} con los valores de PRE), la cotización con la tarifa
 * guardada ({@code carrier_rate}, como en PRE y PRO: no se llama a YunExpress para cotizar), la revalidación del canal,
 * el reparto en bultos y la construcción del cuerpo.
 *
 * <p><b>Qué es doble.</b> Solo el otro extremo del HTTP: un {@link HttpServer} local que contesta «guía creada» y guarda
 * lo recibido.
 *
 * <p><b>Qué se afirma de cada guía</b> ({@code docs/valor-declarado.md}): una guía por bulto cobrado; el canal es el
 * elegido o el de su grupo; lo declarado de cada bulto es lo que paga el comprador sin impuestos, y la suma de todos
 * cuadra con {@code total − IVA} (a lo sumo un céntimo por unidad de más: el unitario se redondea hacia arriba); las
 * cantidades son las del pedido; el IVA que liquidaría YunExpress sobre lo declarado coincide con el cobrado; y el
 * cuerpo lleva peso, dirección con piso, PID y el servicio V1 donde toca.
 */
@TestPropertySource(properties = {
        // Con el proveedor «apagado» el servicio inventa guías y no construye ninguna petición: no habría nada que capturar.
        "nexadrop.yunexpress.enabled=true", "nexadrop.yunexpress.app-id=it", "nexadrop.yunexpress.app-secret=it-secret",
        "nexadrop.yunexpress.source-key=it-source",
        // Sin sondeo ni seguimiento de fondo: la emisión la lanza la prueba, no un planificador en carrera.
        "nexadrop.fulfillment.sync-enabled=false", "nexadrop.fulfillment.track-enabled=false"})
@Tag("fulfillment")
@Tag("orders")
@Tag("shipping")
class WaybillsFromCheckoutIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String QUOTE = "/api/shipping/quote";
    private static final String ADDRESSES = "/api/me/addresses";
    private static final String CREATE_PATH = "/v1/order/package/create";
    private static final String CARRIER = "YUNEXPRESS";
    private static final long AMPLE_BALANCE = 100_000_000L;

    /** Tasas de PRE (19-dic-2026): unidades de cada divisa por dólar. */
    private static final String EUR = "0.93690400";
    private static final String CNY = "6.70595000";
    private static final String MXN = "20.11985000";

    /** Lo que cuesta cada línea por bulto, en RMB: con las tasas de arriba son 6,00, 6,50 y 9,90 USD. */
    private static final Map<String, String> RATE_RMB = Map.of("THPHR", "40.24", "ZBZXRPH", "43.59", "THZXR", "66.39");
    private static final int THPHR_CENTS = 600;
    private static final int THZXR_CENTS = 990;

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /* ==================================================================================
     *  El otro extremo del HTTP: local, y solo captura
     * ================================================================================== */

    private record RequestData(String method, String path, String body, boolean hasToken, boolean hasSignature) {
    }

    private static final List<RequestData> REQUESTS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger WAYBILLS = new AtomicInteger();
    private static final HttpServer SERVER = startsTheStub();

    private static HttpServer startsTheStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", WaybillsFromCheckoutIT::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = exchange.getRequestURI().getPath();
        REQUESTS.add(new RequestData(exchange.getRequestMethod(), path, body,
                exchange.getRequestHeaders().containsKey("Token"), exchange.getRequestHeaders().containsKey("Sign")));
        String reply;
        if (path.endsWith("/oauth2/token")) {
            reply = "{\"accessToken\":\"token-de-la-prueba\",\"expiresIn\":7200}";
        } else if (path.equals(CREATE_PATH)) {
            reply = "{\"success\":true,\"result\":{\"waybill_number\":\"YTIT" + WAYBILLS.incrementAndGet()
                    + "\",\"tracking_number\":\"\"}}";
        } else {
            reply = "{\"success\":true,\"result\":{}}"; // suscripción al seguimiento y lo que venga
        }
        byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @DynamicPropertySource
    static void stubUrl(DynamicPropertyRegistry record) {
        record.add("nexadrop.yunexpress.base-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
    }

    /* ==================================================================================
     *  Montaje
     * ================================================================================== */

    @Autowired
    private MarginService marginService;
    @Autowired
    private FulfillmentService fulfillmentService;
    @Autowired
    private org.springframework.core.env.Environment environment;

    private UUID userId;
    private String token;
    private String tokenAdmin;

    @BeforeEach
    void prepareScenario() {
        // NUNCA a YunExpress de verdad: PRE y PRO tienen credenciales de producción.
        assertThat(environment.getProperty("nexadrop.yunexpress.base-url")).startsWith("http://127.0.0.1:");
        REQUESTS.clear();
        WAYBILLS.set(0);
        marginService.invalidateCache();
        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "guias@nx036.local", "USER");
        tokenAdmin = jwt.userToken(UUID.randomUUID(), "admin@nx036.local", "ADMIN");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", userId, "guias@nx036.local");
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", userId, AMPLE_BALANCE);
        for (Object[] rate : new Object[][]{{"EUR", EUR}, {"CNY", CNY}, {"MXN", MXN}}) {
            jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active)"
                    + " VALUES (gen_random_uuid(), ?, ?, ?, 'es-ES', ?::numeric, true) ON CONFLICT (code) DO NOTHING",
                    rate[0], rate[0], rate[0], rate[1]);
        }
        // Los límites de las líneas por bulto, como en PRE: 2 kg y volumétrico a 8000 (12000 en la económica).
        for (Object[] row : new Object[][]{{"THPHR", 8000}, {"THZXR", 8000}, {"ZBZXRPH", 12000}}) {
            jdbcTemplate.update("INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code,"
                    + " max_weight_grams, volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,"
                    + " max_height_mm, single_parcel_only, active, created_by) VALUES (gen_random_uuid(), 'YUNEXPRESS',"
                    + " ?, '*', 2000, ?, 0, 0, 0, 0, false, true, 'it')", row[0], row[1]);
        }
        for (String country : List.of("ES", "MX")) {
            // Cobertura del destino y tarifa guardada de cada línea (un tramo hasta 2 kg, tarifa plana por bulto).
            jdbcTemplate.update(
                    "INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone,"
                            + " base_cents, per_kg_cents, eta_min_days, eta_max_days, enabled)"
                            + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, 'EU', 500, 0, 5, 10, true)",
                    country, country);
            RATE_RMB.forEach((channel,
                    rmb) -> jdbcTemplate.update("INSERT INTO carrier_rate (id, carrier, channel_code,"
                            + " country_code, hasta_gramos, registro_rmb, precio_rmb_kg, min_gramos, escalon_gramos,"
                            + " nombre_canal, dias_min, dias_max, desvio_rmb, activo, medido_en, created_at, updated_at)"
                            + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, 2000, ?::numeric, 0, 0, 0, ?, 5, 10, 0, true,"
                            + " now(), now(), now())", channel, country, rmb, "Linea " + channel));
        }
        // Las reglas aduaneras de PRE (19-dic-2026): España con IVA prepagado por YunExpress (V1), 5 EUR por partida y
        // bulto, franquicia de 150 EUR y tope del transportista min(150 EUR, 155 USD); México con el 33,5 % prepagado
        // sobre lo declarado (sin servicio que pedir) y tope de 300 USD (constante del código).
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " carrier_max_amount, carrier_max_currency, carrier_max_alt_amount, carrier_max_alt_currency,"
                + " carrier_prepays_vat, vat_prepay_service_code, group_declaration_lines, de_minimis_applies, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), 'ES', 'DDP', 150, 'EUR', 'SPLIT', 5.00, 'EUR',"
                + " 150, 'EUR', 155, 'USD', true, 'V1', true, true, true, now(), now())");
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " carrier_max_amount, carrier_max_currency, carrier_max_alt_amount, carrier_max_alt_currency,"
                + " carrier_prepays_vat, vat_prepay_service_code, group_declaration_lines, de_minimis_applies, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), 'MX', 'DDP', 50, 'USD', 'BLOCK', 0, 'EUR',"
                + " 0, 'USD', 0, 'USD', true, NULL, true, true, true, now(), now())");
        insertVat("ES", 2100);
        insertVat("MX", 3350);
    }

    /* ==================================================================================
     *  a · Subvención de arancel: bruto > 150, neto no
     * ================================================================================== */

    @Test
    @DisplayName("España, bruto 169,85 $ y neto 148,50 $ por la subvención: UNA guía por el canal elegido y lo declarado es lo pagado sin IVA")
    void subsidyBringingItUnder150GoesOutAsASingleWaybill() {
        // El caso de PRE: 5 unidades de 33,97 $ (28,63 de proveedor + 5 EUR = 5,34 $ de subvención del arancel).
        setsPricingCountry("ES");
        UUID tShirt = product("6109100000", "NONE", 150, 28.63, 5.00, "Cotton T-shirt");
        UUID address = address("ES", "Madrid", "28013", "M");

        Order p = purchase("ES", address, "THPHR", item(tShirt, 5));

        assertThat(p.subtotal).as("bruto: 5 x 33,97 $").isEqualTo(16_985);
        assertThat(p.purchaseDiscount).as("sobran 20 EUR de los 25 de la bolsa, convertidos una vez").isEqualTo(2_135);
        assertThat(p.discount).as("el descuento por la compra va sumado al del pedido").isEqualTo(2_135);
        assertThat(p.actualDuty).as("la aduana cobra la partida (neto 148,50 $ = 139 EUR, bajo 150 EUR)")
                .isEqualTo(534);
        assertThat(p.chargedDuty).as("y la cubre la bolsa: no se cobra aparte").isZero();
        assertThat(p.chargedFreight).isEqualTo(THPHR_CENTS);
        assertThat(p.chargedParcels(THPHR_CENTS)).isEqualTo(1);

        List<Waybill> waybills = issue(p);

        assertThat(waybills).as("neto 148,50 + porte 6,00 = 154,50 < 155 $: no se parte").hasSize(1);
        Waybill g = waybills.getFirst();
        assertThat(g.productCode).isEqualTo("THPHR");
        assertThat(g.declaredCents()).as("mercancía neta 14.850 + porte 600").isBetween(15_450, 15_450 + 5);
        assertThat(p.netOf(g)).isEqualTo(14_850);
        certifiesTheCommonParts(p, waybills, Map.of("6109100000", 5), "ES");
        assertThat(g.extraServices).as("V1: YunExpress liquida el IVA de la UE con su IOSS").containsExactly("V1");
    }

    /* ==================================================================================
     *  b · El cobro parte el pedido en 2 bultos
     * ================================================================================== */

    @Test
    @DisplayName("España, 2 x 1,2 kg: el cobro parte por el peso de 2 kg y salen DOS guías, cada una con su mitad y su porte")
    void twoKiloWeightSplitByWeightGoesOutAsTwoWaybills() {
        setsPricingCountry("ES");
        UUID sneakers = product("640399", "NONE", 1_200, 40.00, 0, "Leather boots"); // 640399: calzado, línea general
        UUID address = address("ES", "Madrid", "28013", "M");

        Order p = purchase("ES", address, "THPHR", variantItem(sneakers, 1_200, 40.00, 2));

        assertThat(p.chargedParcels(THPHR_CENTS)).as("porte cobrado = 2 x 6,00 $").isEqualTo(2);
        assertThat(p.actualDuty).as("5,34 $ por partida y bulto: 1 partida x 2 bultos").isEqualTo(1_067);
        assertThat(p.chargedDuty).isEqualTo(1_067);

        List<Waybill> waybills = issue(p);

        assertThat(waybills).hasSize(2);
        for (Waybill g : waybills) {
            assertThat(g.productCode).isEqualTo("THPHR");
            assertThat(g.units()).isEqualTo(1);
            assertThat(g.weightGrams()).as("una unidad por bulto, bajo los 2 kg").isEqualTo(1_200);
            assertThat(p.netOf(g)).as("la mitad de la mercancía").isEqualTo(4_000);
            assertThat(g.declaredCents()).as("4.000 + porte 600 + derechos 534").isBetween(5_133, 5_134);
        }
        certifiesTheCommonParts(p, waybills, Map.of("640399", 2), "ES");
    }

    @Test
    @DisplayName("España, 2 x 76 $: neto 152 $ (bajo la franquicia) pero con porte y derechos pasa de 155 $; el cobro parte por VALOR y salen DOS guías bajo el tope")
    void perParcelValueCapSplitByValueGoesOutAsTwoWaybills() {
        setsPricingCountry("ES");
        UUID clock = product("910211", "NONE", 100, 76.00, 0, "Quartz watch"); // ligero: el peso no parte, el valor sí.
        UUID address = address("ES", "Madrid", "28013", "M");

        Order p = purchase("ES", address, "THPHR", item(clock, 2));

        assertThat(p.chargedParcels(THPHR_CENTS)).as("2 x 6,00 $ de porte: el valor parte en dos").isEqualTo(2);
        assertThat(p.chargedDuty).as("1 partida x 2 bultos x 5,34 $").isEqualTo(1_067);

        List<Waybill> waybills = issue(p);

        assertThat(waybills).hasSize(2);
        for (Waybill g : waybills) {
            assertThat(g.units()).isEqualTo(1);
            assertThat(g.declaredCents()).as("7.600 + 600 + 534: por debajo del tope de 15.500").isBetween(8_733, 8_734)
                    .isLessThan(15_500);
        }
        certifiesTheCommonParts(p, waybills, Map.of("910211", 2), "ES");
    }

    @Test
    @DisplayName("España, 5 x 76 $ (más de 150 EUR): se vende, y se emiten los mismos cinco paquetes que se cobraron")
    void anOrderOver150EurosIsSplitAndIssuesTheParcelsItCharged() {
        setsPricingCountry("ES");
        UUID clock = product("910211", "NONE", 100, 76.00, 0, "Quartz watch");
        UUID address = address("ES", "Madrid", "28013", "M");

        Order p = purchase("ES", address, "THPHR", item(clock, 5));

        assertThat(p.chargedParcels(THPHR_CENTS)).as("dos relojes con porte y derechos pasan de 155 $").isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject("SELECT max_parcel_value_cents FROM customer_order WHERE id = ?",
                Integer.class, p.id)).as("el límite con el que se cobró queda en el pedido").isBetween(7_600, 15_199);

        List<Waybill> waybills = issue(p);

        assertThat(waybills).hasSize(5).allSatisfy(g -> assertThat(g.declaredCents()).isLessThan(15_500));
        certifiesTheCommonParts(p, waybills, Map.of("910211", 5), "ES");
    }

    /* ==================================================================================
     *  c · Mixto: mercancía general y con batería
     * ================================================================================== */

    @Test
    @DisplayName("Mixto G+B a España: una guía por grupo, cada una por el canal de su clase y con su mercancía")
    void aMixedOrderGetsOneWaybillPerGroupWithItsClassChannel() {
        setsPricingCountry("ES");
        // Dos bolsos y cinco relojes no caben en un paquete: salen dos, juntos o por clase.
        UUID bag = product("420222", "NONE", 350, 10.00, 0, "Handbag", 280, 200, 110);
        UUID clock = product("910211", "BUTTON_CELL", 60, 10.00, 0, "Quartz watch", 120, 100, 80);
        UUID address = address("ES", "Madrid", "28013", "M");

        Order p = purchase("ES", address, "THPHR+THZXR", item(bag, 2), item(clock, 5));

        assertThat(p.chargedFreight).as("porte de la combinada: 6,00 + 9,90").isEqualTo(THPHR_CENTS + THZXR_CENTS);
        assertThat(p.chargedDuty).as("una partida por bulto: 2 x 5,34 $").isEqualTo(1_067);
        List<Map<String, Object>> groups = jdbcTemplate.queryForList("SELECT clase, channel_code, amount_cents FROM"
                + " order_shipping_group WHERE order_id = ? ORDER BY clase", p.id);
        assertThat(groups).extracting(g -> g.get("clase") + ":" + g.get("channel_code") + ":" + g.get("amount_cents"))
                .containsExactly("BATERIA:THZXR:990", "GENERAL:THPHR:600");

        List<Waybill> waybills = issue(p);

        assertThat(waybills).as("un bulto por clase").hasSize(2);
        Waybill general = waybills.stream().filter(g -> g.has("420222")).findFirst().orElseThrow();
        Waybill battery = waybills.stream().filter(g -> g.has("910211")).findFirst().orElseThrow();
        assertThat(general.productCode).as("los bolsos por la línea general del grupo GENERAL").isEqualTo("THPHR");
        assertThat(battery.productCode).as("los relojes con pila por la línea con batería del grupo BATERIA")
                .isEqualTo("THZXR");
        assertThat(general.units()).isEqualTo(2);
        assertThat(battery.units()).isEqualTo(5);
        assertThat(p.netOf(general)).isEqualTo(2_000);
        assertThat(p.netOf(battery)).isEqualTo(5_000);
        assertThat(general.weightGrams()).isEqualTo(700);
        assertThat(battery.weightGrams()).isEqualTo(300);
        // El porte declarado de cada bulto sigue la tarifa de SU línea (6,00 y 9,90), no el peso.
        assertThat(general.declaredCents()).as("2.000 + 600 + 534").isBetween(3_133, 3_134 + 2);
        assertThat(battery.declaredCents()).as("5.000 + 990 + 534").isBetween(6_523, 6_524 + 5);
        certifiesTheCommonParts(p, waybills, Map.of("420222", 2, "910211", 5), "ES");
    }

    /* ==================================================================================
     *  d · México
     * ================================================================================== */

    @Test
    @DisplayName("México: una guía por THPHR, sin servicio V1, lo declarado es lo pagado sin el 33,5 % y no lleva derecho fijo")
    void mexicoDeclaresTheAmountPaidWithoutTaxAndDoesNotRequestV1() {
        setsPricingCountry("MX");
        UUID cap = product("650400", "NONE", 120, 15.00, 0, "Cotton cap");
        UUID address = address("MX", "Ciudad de Mexico", "06600", "CDMX");

        Order p = purchase("MX", address, "THPHR", item(cap, 2));

        assertThat(p.chargedDuty).as("México no cobra derecho fijo por partida").isZero();
        assertThat(p.chargedFreight).isEqualTo(THPHR_CENTS);
        assertThat(p.chargedParcels(THPHR_CENTS)).isEqualTo(1);
        assertThat(p.tax).as("33,5 % de (mercancía 30,00 + porte 6,00)").isEqualTo(1_206);

        List<Waybill> waybills = issue(p);

        assertThat(waybills).hasSize(1);
        Waybill g = waybills.getFirst();
        assertThat(g.productCode).isEqualTo("THPHR");
        assertThat(g.declaredCents()).as("3.000 + 600").isEqualTo(3_600);
        assertThat(g.extraServices).as("el canal ya va DDP por contrato: pedir V1 aquí tumba el alta").isEmpty();
        assertThat(g.iossCode).as("no hay IOSS que declarar en México").isNull();
        certifiesTheCommonParts(p, waybills, Map.of("650400", 2), "MX");
    }

    /* ==================================================================================
     *  Lo que se afirma de TODA guía
     * ================================================================================== */

    private void certifiesTheCommonParts(Order p, List<Waybill> waybills, Map<String, Integer> unitsPerHsCode,
            String country) {
        // 1 · Guías emitidas = bultos del pedido guardado, y cada una con su número de cliente único.
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT sequence_no, product_code, weight_grams,"
                + " declared_value_cents, waybill_number FROM order_shipment WHERE order_id = ? ORDER BY sequence_no",
                p.id);
        assertThat(rows).as("una fila de order_shipment por guía capturada").hasSameSizeAs(waybills);
        assertThat(waybills).extracting(g -> g.customerOrderNumber).containsExactlyElementsOf(
                java.util.stream.IntStream.rangeClosed(1, waybills.size()).mapToObj(i -> p.number + "-" + i).toList());
        for (int i = 0; i < waybills.size(); i++) {
            Waybill g = waybills.get(i);
            Map<String, Object> row = rows.get(i);
            assertThat(row.get("product_code")).as("canal guardado en la guía %d", i + 1).isEqualTo(g.productCode);
            assertThat(((Number) row.get("declared_value_cents")).intValue()).as("lo archivado es lo transmitido")
                    .isEqualTo(g.declaredCents());
            assertThat(((Number) row.get("weight_grams")).intValue()).isEqualTo(g.weightGrams());
            assertThat(row.get("waybill_number")).isNotNull();
        }

        // 2 · Cantidades: las unidades del pedido, por partida, sumadas entre bultos.
        Map<String, Integer> declaredOnes = new TreeMap<>();
        waybills.forEach(g -> g.lines.forEach(l -> declaredOnes.merge(l.hs, l.quantity, Integer::sum)));
        assertThat(declaredOnes).isEqualTo(new TreeMap<>(unitsPerHsCode));
        int units = unitsPerHsCode.values().stream().mapToInt(Integer::intValue).sum();

        // 3 · Valor: lo declarado entre todas las guías es lo que paga el comprador sin impuestos (total − IVA). El
        // unitario se redondea hacia arriba al céntimo, así que sobra a lo sumo un céntimo por unidad y nunca falta.
        int withoutTaxes = p.total - p.tax;
        int declared = waybills.stream().mapToInt(Waybill::declaredCents).sum();
        assertThat(declared).as("Σ declarado (%d) frente a total − IVA (%d)", declared, withoutTaxes)
                .isBetween(withoutTaxes, withoutTaxes + units);
        assertThat(p.subtotal - p.discount + p.shipping).as("= subtotal − descuento + shipping_cents")
                .isEqualTo(withoutTaxes);

        // 4 · IVA: el que liquidaría YunExpress sobre lo declarado es el que se cobró al comprador.
        BigDecimal rate = BigDecimal.valueOf(country.equals("MX") ? 3350 : 2100, 4);
        long wouldSettle = rate.multiply(BigDecimal.valueOf(declared)).setScale(0, java.math.RoundingMode.HALF_UP)
                .longValue();
        assertThat(Math.abs(wouldSettle - p.tax)).as("IVA liquidado %d frente a cobrado %d", wouldSettle, p.tax)
                .isLessThanOrEqualTo(2L);

        // 5 · Lo que todo cuerpo debe llevar.
        for (Waybill g : waybills) {
            assertThat(g.hasTokenAndSignature).as("petición autenticada y firmada").isTrue();
            assertThat(g.weightKg).as("peso del bulto en kg").isGreaterThan(BigDecimal.ZERO);
            assertThat(g.platformOrderNumber).isEqualTo(p.number);
            assertThat(g.destinationCountry).isEqualTo(country);
            assertThat(g.name).isEqualTo("Comprador");
            assertThat(g.lastName).isEqualTo("De Prueba");
            assertThat(g.postalCode).isNotBlank();
            assertThat(g.phone).isEqualTo("+34600000000");
            assertThat(g.email).isEqualTo("guias@nx036.local");
            assertThat(g.addressLines).as("calle con su número y, aparte, el piso").containsExactly("Gran Via 12",
                    "3º B, puerta izquierda");
            assertThat(g.houseNumber).isEqualTo("12");
            assertThat(g.senderCountry).isEqualTo("US");
            g.lines.forEach(l -> {
                assertThat(l.quantity).isPositive();
                assertThat(l.unitPrice).isGreaterThan(BigDecimal.ZERO);
                assertThat(l.hs).isNotBlank();
                assertThat(l.nameEn).isNotBlank();
                assertThat(l.currency).isEqualTo("USD");
                if (country.equals("ES")) {
                    assertThat(l.mpid).as("PID de la UE").isNotBlank();
                    assertThat(l.nspid).as("PID de la UE").isNotBlank();
                }
            });
        }
    }

    /* ==================================================================================
     *  El recorrido: compra por HTTP, pedido PAGADO, envío al proveedor y emisión
     * ================================================================================== */

    private record Line(UUID product, UUID variant, int quantity) {
    }

    private static Line item(UUID product, int quantity) {
        return new Line(product, null, quantity);
    }

    /** Lo que compra casi todo el mundo: una variante, con su propio peso. */
    private Line variantItem(UUID product, int grams, double price, int quantity) {
        UUID variant = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, external_id, sku, title, price, stock, weight_grams,"
                        + " active, created_at, updated_at) VALUES (?, ?, ?, ?, 'Talla 42', ?::numeric, 100, ?, true,"
                        + " now(), now())",
                variant, product, "var-" + variant, "SKU-" + variant,
                String.format(java.util.Locale.ROOT, "%.4f", price), grams);
        return new Line(product, variant, quantity);
    }

    private Order purchase(String country, UUID address, String channel, Line... lines) {
        String items = "[" + java.util.Arrays.stream(lines)
                .map(l -> "{\"productId\":\"" + l.product() + "\""
                        + (l.variant() == null ? "" : ",\"variantId\":\"" + l.variant() + "\"") + ",\"quantity\":"
                        + l.quantity() + "}")
                .collect(java.util.stream.Collectors.joining(",")) + "]";
        // La vista previa y el cobro tienen que coincidir antes de emitir nada.
        JsonNode previousOne = body(client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"country\":\"" + country + "\",\"region\":null,"
                        + "\"couponCode\":null,\"shippingOptionCode\":\"" + channel + "\",\"shippingCarrier\":\""
                        + CARRIER + "\",\"items\":" + items + "}")
                .exchange().expectStatus().isOk());
        assertThat(previousOne.get("supported").asBoolean()).isTrue();
        WebTestClient.ResponseSpec charge = client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"shippingAddressId\":\"" + address + "\",\"paymentMethod\":\"WALLET\","
                        + "\"shippingOptionCode\":\"" + channel + "\",\"shippingCarrier\":\"" + CARRIER
                        + "\",\"items\":" + items + "}")
                .exchange();
        String raw = charge.expectBody(String.class).returnResult().getResponseBody();
        assertThat(charge.returnResult(String.class).getStatus().value()).as("cobro: %s", raw).isEqualTo(201);
        JsonNode order = body(raw);
        UUID id = UUID.fromString(order.get("id").asText());
        Map<String, Object> f = jdbcTemplate.queryForMap("SELECT order_number, status, subtotal_cents, discount_cents,"
                + " shipping_cents, tax_cents, total_cents, customs_duty_cents, porte_cobrado_cents,"
                + " arancel_cobrado_cents, descuento_compra_cents FROM customer_order WHERE id = ?", id);
        assertThat(f.get("status")).isEqualTo("PAID");
        assertThat(previousOne.get("totalUsdCents").asInt()).as("lo mostrado es lo cobrado")
                .isEqualTo(((Number) f.get("total_cents")).intValue());
        int units = java.util.Arrays.stream(lines).mapToInt(Line::quantity).sum();
        return new Order(id, (String) f.get("order_number"), units, n(f, "subtotal_cents"), n(f, "discount_cents"),
                n(f, "shipping_cents"), n(f, "tax_cents"), n(f, "total_cents"), n(f, "customs_duty_cents"),
                n(f, "porte_cobrado_cents"), n(f, "arancel_cobrado_cents"), n(f, "descuento_compra_cents"));
    }

    private static int n(Map<String, Object> row, String column) {
        Object v = row.get(column);
        return v == null ? 0 : ((Number) v).intValue();
    }

    /** Lo que hace el panel y el sondeo: «enviar al proveedor» y emitir las guías del pedido pagado. */
    private List<Waybill> issue(Order p) {
        List<String> planned = shipmentsInThePanel(p, true);
        client.post().uri("/api/admin/orders/" + p.id + "/forward")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenAdmin)).exchange().expectStatus().isOk();
        fulfillmentService.createShipment(p.id);
        Map<String, Object> status = jdbcTemplate
                .queryForMap("SELECT fulfillment_error, tracking_number FROM" + " customer_order WHERE id = ?", p.id);
        assertThat(status.get("fulfillment_error")).as("la emisión no falló").isNull();
        assertThat(status.get("tracking_number")).isNotNull();
        List<Waybill> waybills = new ArrayList<>();
        for (RequestData request : REQUESTS) {
            if (CREATE_PATH.equals(request.path())) {
                waybills.add(Waybill.de(request));
            }
        }
        // Lo que el panel enseñaba antes de emitir es lo que se ha emitido: mismos envíos, línea, peso y contenido.
        assertThat(planned).isEqualTo(waybills.size() > 1 ? shipmentsInThePanel(p, false) : List.of());
        buyerSeesASinglePurchase(p);
        return waybills;
    }

    /** Los envíos del pedido en el panel: los mismos en la lista (buscando por el número del segundo) y en la ficha. */
    private List<String> shipmentsInThePanel(Order p, boolean planned) {
        JsonNode sheet = get("/api/admin/orders/" + p.id, tokenAdmin);
        JsonNode page = get("/api/admin/orders?page=0&size=20&q=" + p.number + "-2", tokenAdmin);
        assertThat(page.get("items")).as("«NX-…-2» encuentra el pedido, y en una sola entrada").hasSize(1);
        List<String> inTheSheet = described(sheet.get("shipments"));
        assertThat(described(page.get("items").get(0).get("shipments")))
                .isEqualTo(inTheSheet.size() > 1 ? inTheSheet : List.of());
        sheet.get("shipments").forEach(s -> assertThat(s.get("planned").asBoolean()).isEqualTo(planned));
        assertThat(sheet.path("splitReason").isTextual()).as("dividido, dice por qué").isEqualTo(inTheSheet.size() > 1);
        return inTheSheet;
    }

    private static List<String> described(JsonNode shipments) {
        List<String> out = new ArrayList<>();
        shipments.forEach(s -> {
            List<String> items = new ArrayList<>();
            s.get("items").forEach(i -> items.add(i.get("title").asText() + " x" + i.get("quantity").asInt()));
            out.add(s.get("sequenceNo").asInt() + " " + s.get("productCode").asText() + " "
                    + s.get("weightGrams").asInt() + " g " + items);
        });
        return out;
    }

    private void buyerSeesASinglePurchase(Order p) {
        JsonNode tracking = get("/api/me/orders/" + p.id + "/tracking", token);
        assertThat(tracking.path("shipments").size()).as("el comprador no ve los paquetes").isZero();
        assertThat(tracking.get("trackingNumber").asText()).isNotBlank();
    }

    private JsonNode get(String path, String bearerToken) {
        String text = client.get().uri(path).header(HttpHeaders.AUTHORIZATION, bearer(bearerToken)).exchange()
                .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
        return JSON.readTree(text);
    }

    /* ==================================================================================
     *  Lo capturado
     * ================================================================================== */

    private record Order(UUID id, String number, int units, int subtotal, int discount, int shipping, int tax,
            int total, int actualDuty, int chargedFreight, int chargedDuty, int purchaseDiscount) {

        /**
         * Mercancía NETA que lleva un bulto: su parte de (subtotal − descuento). Con precio igual por unidad es el
         * reparto proporcional a las unidades; con un solo bulto, todo.
         */
        int netOf(Waybill g) {
            return BigDecimal.valueOf(subtotal - discount).multiply(BigDecimal.valueOf(g.units()))
                    .divide(BigDecimal.valueOf(units), 0, java.math.RoundingMode.HALF_UP).intValueExact();
        }

        /** Bultos que cobró el checkout: el porte es una tarifa plana por bulto. */
        int chargedParcels(int ratePerParcel) {
            assertThat(chargedFreight % ratePerParcel).as("el porte cobrado es múltiplo de la tarifa por bulto")
                    .isZero();
            return chargedFreight / ratePerParcel;
        }
    }

    private static final class DeclaredLine {
        String hs;
        int quantity;
        BigDecimal unitPrice;
        String currency;
        String nameEn;
        String mpid;
        String nspid;
    }

    private static final class Waybill {
        String productCode;
        String customerOrderNumber;
        String platformOrderNumber;
        BigDecimal weightKg;
        List<DeclaredLine> lines = new ArrayList<>();
        List<String> extraServices = new ArrayList<>();
        String iossCode;
        boolean hasTokenAndSignature;
        String destinationCountry, name, lastName, postalCode, phone, email, houseNumber, senderCountry;
        List<String> addressLines = new ArrayList<>();

        static Waybill de(RequestData request) {
            JsonNode c;
            try {
                c = JSON.readTree(request.body());
            } catch (JacksonException e) {
                throw new IllegalStateException(e);
            }
            Waybill g = new Waybill();
            g.hasTokenAndSignature = request.hasToken() && request.hasSignature();
            g.productCode = c.path("product_code").asText();
            g.customerOrderNumber = c.path("customer_order_number").asText();
            g.platformOrderNumber = c.path("order_numbers").path("platform_order_number").asText();
            g.weightKg = c.path("packages").get(0).path("weight").decimalValue();
            JsonNode r = c.path("receiver");
            g.destinationCountry = r.path("country_code").asText();
            g.name = r.path("first_name").asText();
            g.lastName = r.path("last_name").asText();
            g.postalCode = r.path("postal_code").asText();
            g.phone = r.path("phone_number").asText();
            g.email = r.path("email").asText();
            g.houseNumber = r.path("house_number").asText(null);
            r.path("address_lines").forEach(l -> g.addressLines.add(l.asText()));
            g.senderCountry = c.path("sender").path("country_code").asText();
            c.path("extra_services").forEach(s -> g.extraServices.add(s.path("extra_code").asText()));
            g.iossCode = c.path("customs_number").path("ioss_code").asText(null);
            c.path("declaration_info").forEach(d -> {
                DeclaredLine l = new DeclaredLine();
                l.hs = d.path("hs_code").asText();
                l.quantity = d.path("quantity").asInt();
                l.unitPrice = d.path("unit_price").decimalValue();
                l.currency = d.path("currency").asText();
                l.nameEn = d.path("name_en").asText();
                l.mpid = d.path("mpid").asText(null);
                l.nspid = d.path("nspid").asText(null);
                g.lines.add(l);
            });
            return g;
        }

        int declaredCents() {
            return lines.stream().map(l -> l.unitPrice.multiply(BigDecimal.valueOf(l.quantity)))
                    .reduce(BigDecimal.ZERO, BigDecimal::add).movePointRight(2)
                    .setScale(0, java.math.RoundingMode.HALF_UP).intValueExact();
        }

        int units() {
            return lines.stream().mapToInt(l -> l.quantity).sum();
        }

        int weightGrams() {
            return weightKg.movePointRight(3).intValue();
        }

        boolean has(String hs) {
            return lines.stream().anyMatch(l -> l.hs.equals(hs));
        }
    }

    /* ==================================================================================
     *  Siembra
     * ================================================================================== */

    private void setsPricingCountry(String country) {
        jdbcTemplate.update("UPDATE users SET country = ? WHERE id = ?", country, userId);
    }

    private UUID product(String hs, String battery, int grams, double price, double subsidyEur, String titleEn) {
        return product(hs, battery, grams, price, subsidyEur, titleEn, 100, 100, 50);
    }

    private UUID product(String hs, String battery, int grams, double price, double subsidyEur, String titleEn,
            int length, int width, int height) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " shipping_cny, iva_cny, weight_grams, hs_code, battery_type, length_mm, width_mm, height_mm,"
                        + " customs_material, customs_usage, country_of_origin, duty_user_eur, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'TEST', '测试商品', 'ACTIVE', 1, ?::numeric, 'USD', 0, 0, ?, ?, ?, ?, ?, ?,"
                        + " 'Cotton', 'Daily wear', 'CN', ?::numeric, now(), now())",
                id, "producto-" + suffix, "ext-" + suffix, String.format(java.util.Locale.ROOT, "%.4f", price), grams,
                hs, battery, length, width, height, String.format(java.util.Locale.ROOT, "%.2f", subsidyEur));
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, 'en', ?, now(), now())", id, titleEn);
        return id;
    }

    private UUID address(String country, String city, String cp, String province) {
        String body = """
                {"fullName":"Comprador De Prueba","phone":"+34600000000","line1":"Gran Via","houseNumber":"12",
                 "line2":"3º B, puerta izquierda","city":"%s","state":"%s","postalCode":"%s","country":"%s",
                 "email":"guias@nx036.local","isDefault":true}
                """.formatted(city, province, cp, country);
        JsonNode created = body(client.post().uri(ADDRESSES).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(created.get("id").asText());
    }

    private void insertVat(String country, int bps) {
        jdbcTemplate.update("INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active, created_at,"
                + " updated_at) VALUES (gen_random_uuid(), ?, 'IVA', ?, true, now(), now())", country, bps);
    }

    private JsonNode body(String text) {
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + text, e);
        }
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
