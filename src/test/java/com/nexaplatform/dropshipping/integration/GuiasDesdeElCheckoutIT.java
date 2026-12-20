package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.FulfillmentService;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
class GuiasDesdeElCheckoutIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String COTIZAR = "/api/shipping/quote";
    private static final String DIRECCIONES = "/api/me/addresses";
    private static final String RUTA_ALTA = "/v1/order/package/create";
    private static final String TRANSPORTISTA = "YUNEXPRESS";
    private static final long SALDO_HOLGADO = 100_000_000L;

    /** Tasas de PRE (19-dic-2026): unidades de cada divisa por dólar. */
    private static final String EUR = "0.93690400";
    private static final String CNY = "6.70595000";
    private static final String MXN = "20.11985000";

    /** Lo que cuesta cada línea por bulto, en RMB: con las tasas de arriba son 6,00, 6,50 y 9,90 USD. */
    private static final Map<String, String> TARIFA_RMB = Map.of("THPHR", "40.24", "ZBZXRPH", "43.59", "THZXR",
            "66.39");
    private static final int THPHR_CENTS = 600;
    private static final int THZXR_CENTS = 990;

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /* ==================================================================================
     *  El otro extremo del HTTP: local, y solo captura
     * ================================================================================== */

    private record Peticion(String metodo, String ruta, String cuerpo, boolean llevaToken, boolean llevaFirma) {
    }

    private static final List<Peticion> PETICIONES = new CopyOnWriteArrayList<>();
    private static final AtomicInteger GUIAS = new AtomicInteger();
    private static final HttpServer SERVIDOR = arrancaElDoble();

    private static HttpServer arrancaElDoble() {
        try {
            HttpServer servidor = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            servidor.createContext("/", GuiasDesdeElCheckoutIT::atiende);
            servidor.start();
            return servidor;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void atiende(HttpExchange intercambio) throws IOException {
        String cuerpo = new String(intercambio.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String ruta = intercambio.getRequestURI().getPath();
        PETICIONES.add(new Peticion(intercambio.getRequestMethod(), ruta, cuerpo,
                intercambio.getRequestHeaders().containsKey("Token"),
                intercambio.getRequestHeaders().containsKey("Sign")));
        String respuesta;
        if (ruta.endsWith("/oauth2/token")) {
            respuesta = "{\"accessToken\":\"token-de-la-prueba\",\"expiresIn\":7200}";
        } else if (ruta.equals(RUTA_ALTA)) {
            respuesta = "{\"success\":true,\"result\":{\"waybill_number\":\"YTIT" + GUIAS.incrementAndGet()
                    + "\",\"tracking_number\":\"\"}}";
        } else {
            respuesta = "{\"success\":true,\"result\":{}}"; // suscripción al seguimiento y lo que venga
        }
        byte[] bytes = respuesta.getBytes(StandardCharsets.UTF_8);
        intercambio.getResponseHeaders().add("Content-Type", "application/json");
        intercambio.sendResponseHeaders(200, bytes.length);
        intercambio.getResponseBody().write(bytes);
        intercambio.close();
    }

    @DynamicPropertySource
    static void urlDelDoble(DynamicPropertyRegistry registro) {
        registro.add("nexadrop.yunexpress.base-url", () -> "http://127.0.0.1:" + SERVIDOR.getAddress().getPort());
    }

    /* ==================================================================================
     *  Montaje
     * ================================================================================== */

    @Autowired
    private MarginService marginService;
    @Autowired
    private FulfillmentService fulfillmentService;
    @Autowired
    private org.springframework.core.env.Environment entorno;

    private UUID userId;
    private String token;
    private String tokenAdmin;

    @BeforeEach
    void prepararEscenario() {
        // NUNCA a YunExpress de verdad: PRE y PRO tienen credenciales de producción.
        assertThat(entorno.getProperty("nexadrop.yunexpress.base-url")).startsWith("http://127.0.0.1:");
        PETICIONES.clear();
        GUIAS.set(0);
        marginService.invalidateCache();
        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "guias@nx036.local", "USER");
        tokenAdmin = jwt.userToken(UUID.randomUUID(), "admin@nx036.local", "ADMIN");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", userId, "guias@nx036.local");
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", userId, SALDO_HOLGADO);
        for (Object[] tasa : new Object[][]{{"EUR", EUR}, {"CNY", CNY}, {"MXN", MXN}}) {
            jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active)"
                    + " VALUES (gen_random_uuid(), ?, ?, ?, 'es-ES', ?::numeric, true) ON CONFLICT (code) DO NOTHING",
                    tasa[0], tasa[0], tasa[0], tasa[1]);
        }
        // Los límites de las líneas por bulto, como en PRE: 2 kg y volumétrico a 8000 (12000 en la económica).
        for (Object[] fila : new Object[][]{{"THPHR", 8000}, {"THZXR", 8000}, {"ZBZXRPH", 12000}}) {
            jdbcTemplate.update("INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code,"
                    + " max_weight_grams, volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,"
                    + " max_height_mm, single_parcel_only, active, created_by) VALUES (gen_random_uuid(), 'YUNEXPRESS',"
                    + " ?, '*', 2000, ?, 0, 0, 0, 0, false, true, 'it')", fila[0], fila[1]);
        }
        for (String pais : List.of("ES", "MX")) {
            // Cobertura del destino y tarifa guardada de cada línea (un tramo hasta 2 kg, tarifa plana por bulto).
            jdbcTemplate.update("INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone,"
                    + " base_cents, per_kg_cents, eta_min_days, eta_max_days, enabled)"
                    + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, 'EU', 500, 0, 5, 10, true)", pais, pais);
            TARIFA_RMB.forEach((canal,
                    rmb) -> jdbcTemplate.update("INSERT INTO carrier_rate (id, carrier, channel_code,"
                            + " country_code, hasta_gramos, registro_rmb, precio_rmb_kg, min_gramos, escalon_gramos,"
                            + " nombre_canal, dias_min, dias_max, desvio_rmb, activo, medido_en, created_at, updated_at)"
                            + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, 2000, ?::numeric, 0, 0, 0, ?, 5, 10, 0, true,"
                            + " now(), now(), now())", canal, pais, rmb, "Linea " + canal));
        }
        // Las reglas aduaneras de PRE (19-dic-2026): España con IVA prepagado por YunExpress (V1), 5 EUR por partida y
        // bulto, franquicia de 150 EUR y tope del transportista min(150 EUR, 155 USD); México con el 33,5 % prepagado
        // sobre lo declarado (sin servicio que pedir) y tope de 300 USD (constante del código).
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " carrier_max_amount, carrier_max_currency, carrier_max_alt_amount, carrier_max_alt_currency,"
                + " carrier_prepays_vat, vat_prepay_service_code, group_declaration_lines, de_minimis_applies, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), 'ES', 'DDP', 150, 'EUR', 'BLOCK', 5.00, 'EUR',"
                + " 150, 'EUR', 155, 'USD', true, 'V1', true, true, true, now(), now())");
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " carrier_max_amount, carrier_max_currency, carrier_max_alt_amount, carrier_max_alt_currency,"
                + " carrier_prepays_vat, vat_prepay_service_code, group_declaration_lines, de_minimis_applies, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), 'MX', 'DDP', 50, 'USD', 'BLOCK', 0, 'EUR',"
                + " 0, 'USD', 0, 'USD', true, NULL, true, true, true, now(), now())");
        insertarIva("ES", 2100);
        insertarIva("MX", 3350);
    }

    /* ==================================================================================
     *  a · Subvención de arancel: bruto > 150, neto no
     * ================================================================================== */

    @Test
    @DisplayName("España, bruto 169,85 $ y neto 148,49 $ por la subvención: UNA guía por el canal elegido y lo declarado es lo pagado sin IVA")
    void subvencionQueBajaDeLos150SaleEnUnaSolaGuia() {
        // El caso de PRE: 5 unidades de 33,97 $ (28,63 de proveedor + 5 EUR = 5,34 $ de subvención del arancel).
        fijaPaisDePrecio("ES");
        UUID camiseta = producto("6109100000", "NONE", 150, 28.63, 5.00, "Cotton T-shirt");
        UUID direccion = direccion("ES", "Madrid", "28013", "M");

        Pedido p = compra("ES", direccion, "THPHR", item(camiseta, 5));

        assertThat(p.subtotal).as("bruto: 5 x 33,97 $").isEqualTo(16_985);
        assertThat(p.descuentoCompra).as("sobrante de la bolsa de 26,70 $ tras pagar el arancel de 5,34 $")
                .isEqualTo(2_136);
        assertThat(p.descuento).as("el descuento por la compra va sumado al del pedido").isEqualTo(2_136);
        assertThat(p.arancelReal).as("la aduana cobra la partida (neto 148,49 $ = 139 EUR, bajo 150 EUR)")
                .isEqualTo(534);
        assertThat(p.arancelCobrado).as("y la cubre la bolsa: no se cobra aparte").isZero();
        assertThat(p.porteCobrado).isEqualTo(THPHR_CENTS);
        assertThat(p.bultosCobrados(THPHR_CENTS)).isEqualTo(1);

        List<Guia> guias = emite(p);

        assertThat(guias).as("neto 148,49 + porte 6,00 = 154,49 < 155 $: no se parte").hasSize(1);
        Guia g = guias.getFirst();
        assertThat(g.productCode).isEqualTo("THPHR");
        assertThat(g.declaradoCents()).as("mercancía neta 14.849 + porte 600").isBetween(15_449, 15_449 + 5);
        assertThat(p.netoDe(g)).isEqualTo(14_849);
        certificaLoComun(p, guias, Map.of("6109100000", 5), "ES");
        assertThat(g.extraServices).as("V1: YunExpress liquida el IVA de la UE con su IOSS").containsExactly("V1");
    }

    /* ==================================================================================
     *  b · El cobro parte el pedido en 2 bultos
     * ================================================================================== */

    @Test
    @DisplayName("España, 2 x 1,2 kg: el cobro parte por el peso de 2 kg y salen DOS guías, cada una con su mitad y su porte")
    void elPesoDeDosKilosPartePorPesoSaleEnDosGuias() {
        fijaPaisDePrecio("ES");
        UUID zapatillas = producto("640399", "NONE", 1_200, 40.00, 0, "Leather boots"); // 640399: calzado, línea general
        UUID direccion = direccion("ES", "Madrid", "28013", "M");

        Pedido p = compra("ES", direccion, "THPHR", item(zapatillas, 2));

        assertThat(p.bultosCobrados(THPHR_CENTS)).as("porte cobrado = 2 x 6,00 $").isEqualTo(2);
        assertThat(p.arancelReal).as("5,34 $ por partida y bulto: 1 partida x 2 bultos").isEqualTo(1_067);
        assertThat(p.arancelCobrado).isEqualTo(1_067);

        List<Guia> guias = emite(p);

        assertThat(guias).hasSize(2);
        for (Guia g : guias) {
            assertThat(g.productCode).isEqualTo("THPHR");
            assertThat(g.unidades()).isEqualTo(1);
            assertThat(g.pesoGramos()).as("una unidad por bulto, bajo los 2 kg").isEqualTo(1_200);
            assertThat(p.netoDe(g)).as("la mitad de la mercancía").isEqualTo(4_000);
            assertThat(g.declaradoCents()).as("4.000 + porte 600 + derechos 534").isBetween(5_133, 5_134);
        }
        certificaLoComun(p, guias, Map.of("640399", 2), "ES");
    }

    @Test
    @DisplayName("España, 2 x 76 $: neto 152 $ (bajo la franquicia) pero con porte y derechos pasa de 155 $; el cobro parte por VALOR y salen DOS guías bajo el tope")
    void elTopeDeValorPorBultoPartePorValorSaleEnDosGuias() {
        fijaPaisDePrecio("ES");
        UUID reloj = producto("910211", "NONE", 100, 76.00, 0, "Quartz watch"); // ligero: el peso no parte, el valor sí. La franquicia (150 EUR) se mide sobre el pedido ENTERO y bloquea por encima: el reparto por valor solo se ve en la franja 155 $ < neto + porte + derechos, neto < 150 EUR
        UUID direccion = direccion("ES", "Madrid", "28013", "M");

        Pedido p = compra("ES", direccion, "THPHR", item(reloj, 2));

        assertThat(p.bultosCobrados(THPHR_CENTS)).as("2 x 6,00 $ de porte: el valor parte en dos").isEqualTo(2);
        assertThat(p.arancelCobrado).as("1 partida x 2 bultos x 5,34 $").isEqualTo(1_067);

        List<Guia> guias = emite(p);

        assertThat(guias).hasSize(2);
        for (Guia g : guias) {
            assertThat(g.unidades()).isEqualTo(1);
            assertThat(g.declaradoCents()).as("7.600 + 600 + 534: por debajo del tope de 15.500")
                    .isBetween(8_733, 8_734).isLessThan(15_500);
        }
        certificaLoComun(p, guias, Map.of("910211", 2), "ES");
    }

    /* ==================================================================================
     *  c · Mixto: mercancía general y con batería
     * ================================================================================== */

    @Test
    @DisplayName("Mixto G+B a España: una guía por grupo, cada una por el canal de su clase y con su mercancía")
    void elPedidoMixtoSaleUnaGuiaPorGrupoConElCanalDeSuClase() {
        fijaPaisDePrecio("ES");
        UUID bolso = producto("420222", "NONE", 350, 25.00, 0, "Handbag", 280, 200, 110);
        UUID reloj = producto("910211", "BUTTON_CELL", 60, 25.00, 0, "Quartz watch", 120, 100, 80);
        UUID direccion = direccion("ES", "Madrid", "28013", "M");

        Pedido p = compra("ES", direccion, "THPHR+THZXR", item(bolso, 2), item(reloj, 2));

        assertThat(p.porteCobrado).as("porte de la combinada: 6,00 + 9,90").isEqualTo(THPHR_CENTS + THZXR_CENTS);
        assertThat(p.arancelCobrado).as("una partida por bulto: 2 x 5,34 $").isEqualTo(1_067);
        List<Map<String, Object>> grupos = jdbcTemplate.queryForList("SELECT clase, channel_code, amount_cents FROM"
                + " order_shipping_group WHERE order_id = ? ORDER BY clase", p.id);
        assertThat(grupos).extracting(g -> g.get("clase") + ":" + g.get("channel_code") + ":" + g.get("amount_cents"))
                .containsExactly("BATERIA:THZXR:990", "GENERAL:THPHR:600");

        List<Guia> guias = emite(p);

        assertThat(guias).as("un bulto por clase").hasSize(2);
        Guia general = guias.stream().filter(g -> g.tiene("420222")).findFirst().orElseThrow();
        Guia bateria = guias.stream().filter(g -> g.tiene("910211")).findFirst().orElseThrow();
        assertThat(general.productCode).as("los bolsos por la línea general del grupo GENERAL").isEqualTo("THPHR");
        assertThat(bateria.productCode).as("los relojes con pila por la línea con batería del grupo BATERIA")
                .isEqualTo("THZXR");
        assertThat(general.unidades()).isEqualTo(2);
        assertThat(bateria.unidades()).isEqualTo(2);
        assertThat(p.netoDe(general)).isEqualTo(5_000);
        assertThat(p.netoDe(bateria)).isEqualTo(5_000);
        assertThat(general.pesoGramos()).isEqualTo(700);
        assertThat(bateria.pesoGramos()).isEqualTo(120);
        // El porte declarado de cada bulto sigue la tarifa de SU línea (6,00 y 9,90), no el peso.
        assertThat(general.declaradoCents()).as("5.000 + 600 + 534").isBetween(6_133, 6_134 + 2);
        assertThat(bateria.declaradoCents()).as("5.000 + 990 + 534").isBetween(6_523, 6_524 + 2);
        certificaLoComun(p, guias, Map.of("420222", 2, "910211", 2), "ES");
    }

    /* ==================================================================================
     *  d · México
     * ================================================================================== */

    @Test
    @DisplayName("México: una guía por THPHR, sin servicio V1, lo declarado es lo pagado sin el 33,5 % y no lleva derecho fijo")
    void mexicoDeclaraLoPagadoSinImpuestoYNoPideV1() {
        fijaPaisDePrecio("MX");
        UUID gorra = producto("650400", "NONE", 120, 15.00, 0, "Cotton cap");
        UUID direccion = direccion("MX", "Ciudad de Mexico", "06600", "CDMX");

        Pedido p = compra("MX", direccion, "THPHR", item(gorra, 2));

        assertThat(p.arancelCobrado).as("México no cobra derecho fijo por partida").isZero();
        assertThat(p.porteCobrado).isEqualTo(THPHR_CENTS);
        assertThat(p.bultosCobrados(THPHR_CENTS)).isEqualTo(1);
        assertThat(p.tax).as("33,5 % de (mercancía 30,00 + porte 6,00)").isEqualTo(1_206);

        List<Guia> guias = emite(p);

        assertThat(guias).hasSize(1);
        Guia g = guias.getFirst();
        assertThat(g.productCode).isEqualTo("THPHR");
        assertThat(g.declaradoCents()).as("3.000 + 600").isEqualTo(3_600);
        assertThat(g.extraServices).as("el canal ya va DDP por contrato: pedir V1 aquí tumba el alta").isEmpty();
        assertThat(g.iossCode).as("no hay IOSS que declarar en México").isNull();
        certificaLoComun(p, guias, Map.of("650400", 2), "MX");
    }

    /* ==================================================================================
     *  Lo que se afirma de TODA guía
     * ================================================================================== */

    private void certificaLoComun(Pedido p, List<Guia> guias, Map<String, Integer> unidadesPorPartida, String pais) {
        // 1 · Guías emitidas = bultos del pedido guardado, y cada una con su número de cliente único.
        List<Map<String, Object>> filas = jdbcTemplate.queryForList("SELECT sequence_no, product_code, weight_grams,"
                + " declared_value_cents, waybill_number FROM order_shipment WHERE order_id = ? ORDER BY sequence_no",
                p.id);
        assertThat(filas).as("una fila de order_shipment por guía capturada").hasSameSizeAs(guias);
        assertThat(guias).extracting(g -> g.customerOrderNumber).containsExactlyElementsOf(
                java.util.stream.IntStream.rangeClosed(1, guias.size()).mapToObj(i -> p.numero + "-" + i).toList());
        for (int i = 0; i < guias.size(); i++) {
            Guia g = guias.get(i);
            Map<String, Object> fila = filas.get(i);
            assertThat(fila.get("product_code")).as("canal guardado en la guía %d", i + 1).isEqualTo(g.productCode);
            assertThat(((Number) fila.get("declared_value_cents")).intValue()).as("lo archivado es lo transmitido")
                    .isEqualTo(g.declaradoCents());
            assertThat(((Number) fila.get("weight_grams")).intValue()).isEqualTo(g.pesoGramos());
            assertThat(fila.get("waybill_number")).isNotNull();
        }

        // 2 · Cantidades: las unidades del pedido, por partida, sumadas entre bultos.
        Map<String, Integer> declaradas = new TreeMap<>();
        guias.forEach(g -> g.lineas.forEach(l -> declaradas.merge(l.hs, l.cantidad, Integer::sum)));
        assertThat(declaradas).isEqualTo(new TreeMap<>(unidadesPorPartida));
        int unidades = unidadesPorPartida.values().stream().mapToInt(Integer::intValue).sum();

        // 3 · Valor: lo declarado entre todas las guías es lo que paga el comprador sin impuestos (total − IVA). El
        // unitario se redondea hacia arriba al céntimo, así que sobra a lo sumo un céntimo por unidad y nunca falta.
        int sinImpuestos = p.total - p.tax;
        int declarado = guias.stream().mapToInt(Guia::declaradoCents).sum();
        assertThat(declarado).as("Σ declarado (%d) frente a total − IVA (%d)", declarado, sinImpuestos)
                .isBetween(sinImpuestos, sinImpuestos + unidades);
        assertThat(p.subtotal - p.descuento + p.shipping).as("= subtotal − descuento + shipping_cents")
                .isEqualTo(sinImpuestos);

        // 4 · IVA: el que liquidaría YunExpress sobre lo declarado es el que se cobró al comprador.
        BigDecimal tasa = BigDecimal.valueOf(pais.equals("MX") ? 3350 : 2100, 4);
        long liquidaria = tasa.multiply(BigDecimal.valueOf(declarado)).setScale(0, java.math.RoundingMode.HALF_UP)
                .longValue();
        assertThat(Math.abs(liquidaria - p.tax)).as("IVA liquidado %d frente a cobrado %d", liquidaria, p.tax)
                .isLessThanOrEqualTo(2L);

        // 5 · Lo que todo cuerpo debe llevar.
        for (Guia g : guias) {
            assertThat(g.llevaTokenYFirma).as("petición autenticada y firmada").isTrue();
            assertThat(g.pesoKg).as("peso del bulto en kg").isGreaterThan(BigDecimal.ZERO);
            assertThat(g.platformOrderNumber).isEqualTo(p.numero);
            assertThat(g.paisDestino).isEqualTo(pais);
            assertThat(g.nombre).isEqualTo("Comprador");
            assertThat(g.apellidos).isEqualTo("De Prueba");
            assertThat(g.codigoPostal).isNotBlank();
            assertThat(g.telefono).isEqualTo("+34600000000");
            assertThat(g.email).isEqualTo("guias@nx036.local");
            assertThat(g.lineasDeDireccion).as("calle con su número y, aparte, el piso").containsExactly("Gran Via 12",
                    "3º B, puerta izquierda");
            assertThat(g.numeroDeCasa).isEqualTo("12");
            assertThat(g.remitentePais).isEqualTo("US");
            g.lineas.forEach(l -> {
                assertThat(l.cantidad).isPositive();
                assertThat(l.precioUnitario).isGreaterThan(BigDecimal.ZERO);
                assertThat(l.hs).isNotBlank();
                assertThat(l.nombreEn).isNotBlank();
                assertThat(l.moneda).isEqualTo("USD");
                if (pais.equals("ES")) {
                    assertThat(l.mpid).as("PID de la UE").isNotBlank();
                    assertThat(l.nspid).as("PID de la UE").isNotBlank();
                }
            });
        }
    }

    /* ==================================================================================
     *  El recorrido: compra por HTTP, pedido PAGADO, envío al proveedor y emisión
     * ================================================================================== */

    private record Linea(UUID producto, int cantidad) {
    }

    private static Linea item(UUID producto, int cantidad) {
        return new Linea(producto, cantidad);
    }

    private Pedido compra(String pais, UUID direccion, String canal, Linea... lineas) {
        String items = "[" + java.util.Arrays.stream(lineas)
                .map(l -> "{\"productId\":\"" + l.producto() + "\",\"quantity\":" + l.cantidad() + "}")
                .collect(java.util.stream.Collectors.joining(",")) + "]";
        // La vista previa y el cobro tienen que coincidir antes de emitir nada.
        JsonNode previa = cuerpo(client.post().uri(COTIZAR).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"country\":\"" + pais + "\",\"region\":null,"
                        + "\"couponCode\":null,\"shippingOptionCode\":\"" + canal + "\",\"shippingCarrier\":\""
                        + TRANSPORTISTA + "\",\"items\":" + items + "}")
                .exchange().expectStatus().isOk());
        assertThat(previa.get("supported").asBoolean()).isTrue();
        WebTestClient.ResponseSpec cobro = client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"shippingAddressId\":\"" + direccion + "\",\"paymentMethod\":\"WALLET\","
                        + "\"shippingOptionCode\":\"" + canal + "\",\"shippingCarrier\":\"" + TRANSPORTISTA
                        + "\",\"items\":" + items + "}")
                .exchange();
        String crudo = cobro.expectBody(String.class).returnResult().getResponseBody();
        assertThat(cobro.returnResult(String.class).getStatus().value()).as("cobro: %s", crudo).isEqualTo(201);
        JsonNode pedido = cuerpo(crudo);
        UUID id = UUID.fromString(pedido.get("id").asText());
        Map<String, Object> f = jdbcTemplate.queryForMap("SELECT order_number, status, subtotal_cents, discount_cents,"
                + " shipping_cents, tax_cents, total_cents, customs_duty_cents, porte_cobrado_cents,"
                + " arancel_cobrado_cents, descuento_compra_cents FROM customer_order WHERE id = ?", id);
        assertThat(f.get("status")).isEqualTo("PAID");
        assertThat(previa.get("totalUsdCents").asInt()).as("lo mostrado es lo cobrado")
                .isEqualTo(((Number) f.get("total_cents")).intValue());
        int unidades = java.util.Arrays.stream(lineas).mapToInt(Linea::cantidad).sum();
        return new Pedido(id, (String) f.get("order_number"), unidades, n(f, "subtotal_cents"), n(f, "discount_cents"),
                n(f, "shipping_cents"), n(f, "tax_cents"), n(f, "total_cents"), n(f, "customs_duty_cents"),
                n(f, "porte_cobrado_cents"), n(f, "arancel_cobrado_cents"), n(f, "descuento_compra_cents"));
    }

    private static int n(Map<String, Object> fila, String columna) {
        Object v = fila.get(columna);
        return v == null ? 0 : ((Number) v).intValue();
    }

    /** Lo que hace el panel y el sondeo: «enviar al proveedor» y emitir las guías del pedido pagado. */
    private List<Guia> emite(Pedido p) {
        client.post().uri("/api/admin/orders/" + p.id + "/forward")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenAdmin)).exchange().expectStatus().isOk();
        fulfillmentService.createShipment(p.id);
        Map<String, Object> estado = jdbcTemplate
                .queryForMap("SELECT fulfillment_error, tracking_number FROM" + " customer_order WHERE id = ?", p.id);
        assertThat(estado.get("fulfillment_error")).as("la emisión no falló").isNull();
        assertThat(estado.get("tracking_number")).isNotNull();
        List<Guia> guias = new ArrayList<>();
        for (Peticion peticion : PETICIONES) {
            if (RUTA_ALTA.equals(peticion.ruta())) {
                guias.add(Guia.de(peticion));
            }
        }
        return guias;
    }

    /* ==================================================================================
     *  Lo capturado
     * ================================================================================== */

    private record Pedido(UUID id, String numero, int unidades, int subtotal, int descuento, int shipping, int tax,
            int total, int arancelReal, int porteCobrado, int arancelCobrado, int descuentoCompra) {

        /**
         * Mercancía NETA que lleva un bulto: su parte de (subtotal − descuento). Con precio igual por unidad es el
         * reparto proporcional a las unidades; con un solo bulto, todo.
         */
        int netoDe(Guia g) {
            return BigDecimal.valueOf(subtotal - descuento).multiply(BigDecimal.valueOf(g.unidades()))
                    .divide(BigDecimal.valueOf(unidades), 0, java.math.RoundingMode.HALF_UP).intValueExact();
        }

        /** Bultos que cobró el checkout: el porte es una tarifa plana por bulto. */
        int bultosCobrados(int tarifaPorBulto) {
            assertThat(porteCobrado % tarifaPorBulto).as("el porte cobrado es múltiplo de la tarifa por bulto")
                    .isZero();
            return porteCobrado / tarifaPorBulto;
        }
    }

    private static final class LineaDeclarada {
        String hs;
        int cantidad;
        BigDecimal precioUnitario;
        String moneda;
        String nombreEn;
        String mpid;
        String nspid;
    }

    private static final class Guia {
        String productCode;
        String customerOrderNumber;
        String platformOrderNumber;
        BigDecimal pesoKg;
        List<LineaDeclarada> lineas = new ArrayList<>();
        List<String> extraServices = new ArrayList<>();
        String iossCode;
        boolean llevaTokenYFirma;
        String paisDestino, nombre, apellidos, codigoPostal, telefono, email, numeroDeCasa, remitentePais;
        List<String> lineasDeDireccion = new ArrayList<>();

        static Guia de(Peticion peticion) {
            JsonNode c;
            try {
                c = JSON.readTree(peticion.cuerpo());
            } catch (JacksonException e) {
                throw new IllegalStateException(e);
            }
            Guia g = new Guia();
            g.llevaTokenYFirma = peticion.llevaToken() && peticion.llevaFirma();
            g.productCode = c.path("product_code").asText();
            g.customerOrderNumber = c.path("customer_order_number").asText();
            g.platformOrderNumber = c.path("order_numbers").path("platform_order_number").asText();
            g.pesoKg = c.path("packages").get(0).path("weight").decimalValue();
            JsonNode r = c.path("receiver");
            g.paisDestino = r.path("country_code").asText();
            g.nombre = r.path("first_name").asText();
            g.apellidos = r.path("last_name").asText();
            g.codigoPostal = r.path("postal_code").asText();
            g.telefono = r.path("phone_number").asText();
            g.email = r.path("email").asText();
            g.numeroDeCasa = r.path("house_number").asText(null);
            r.path("address_lines").forEach(l -> g.lineasDeDireccion.add(l.asText()));
            g.remitentePais = c.path("sender").path("country_code").asText();
            c.path("extra_services").forEach(s -> g.extraServices.add(s.path("extra_code").asText()));
            g.iossCode = c.path("customs_number").path("ioss_code").asText(null);
            c.path("declaration_info").forEach(d -> {
                LineaDeclarada l = new LineaDeclarada();
                l.hs = d.path("hs_code").asText();
                l.cantidad = d.path("quantity").asInt();
                l.precioUnitario = d.path("unit_price").decimalValue();
                l.moneda = d.path("currency").asText();
                l.nombreEn = d.path("name_en").asText();
                l.mpid = d.path("mpid").asText(null);
                l.nspid = d.path("nspid").asText(null);
                g.lineas.add(l);
            });
            return g;
        }

        int declaradoCents() {
            return lineas.stream().map(l -> l.precioUnitario.multiply(BigDecimal.valueOf(l.cantidad)))
                    .reduce(BigDecimal.ZERO, BigDecimal::add).movePointRight(2)
                    .setScale(0, java.math.RoundingMode.HALF_UP).intValueExact();
        }

        int unidades() {
            return lineas.stream().mapToInt(l -> l.cantidad).sum();
        }

        int pesoGramos() {
            return pesoKg.movePointRight(3).intValue();
        }

        boolean tiene(String hs) {
            return lineas.stream().anyMatch(l -> l.hs.equals(hs));
        }
    }

    /* ==================================================================================
     *  Siembra
     * ================================================================================== */

    private void fijaPaisDePrecio(String pais) {
        jdbcTemplate.update("UPDATE users SET country = ? WHERE id = ?", pais, userId);
    }

    private UUID producto(String hs, String bateria, int gramos, double precio, double subsidioEur, String tituloEn) {
        return producto(hs, bateria, gramos, precio, subsidioEur, tituloEn, 100, 100, 50);
    }

    private UUID producto(String hs, String bateria, int gramos, double precio, double subsidioEur, String tituloEn,
            int largo, int ancho, int alto) {
        UUID id = UUID.randomUUID();
        String sufijo = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " shipping_cny, iva_cny, weight_grams, hs_code, battery_type, length_mm, width_mm, height_mm,"
                        + " customs_material, customs_usage, country_of_origin, duty_user_eur, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'TEST', '测试商品', 'ACTIVE', 1, ?::numeric, 'USD', 0, 0, ?, ?, ?, ?, ?, ?,"
                        + " 'Cotton', 'Daily wear', 'CN', ?::numeric, now(), now())",
                id, "producto-" + sufijo, "ext-" + sufijo, String.format(java.util.Locale.ROOT, "%.4f", precio), gramos,
                hs, bateria, largo, ancho, alto, String.format(java.util.Locale.ROOT, "%.2f", subsidioEur));
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, 'en', ?, now(), now())", id, tituloEn);
        return id;
    }

    private UUID direccion(String pais, String ciudad, String cp, String provincia) {
        String cuerpo = """
                {"fullName":"Comprador De Prueba","phone":"+34600000000","line1":"Gran Via","houseNumber":"12",
                 "line2":"3º B, puerta izquierda","city":"%s","state":"%s","postalCode":"%s","country":"%s",
                 "email":"guias@nx036.local","isDefault":true}
                """.formatted(ciudad, provincia, cp, pais);
        JsonNode creada = cuerpo(client.post().uri(DIRECCIONES).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange().expectStatus().isCreated());
        return UUID.fromString(creada.get("id").asText());
    }

    private void insertarIva(String pais, int bps) {
        jdbcTemplate.update("INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active, created_at,"
                + " updated_at) VALUES (gen_random_uuid(), ?, 'IVA', ?, true, now(), now())", pais, bps);
    }

    private JsonNode cuerpo(String texto) {
        try {
            return JSON.readTree(texto == null ? "{}" : texto);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + texto, e);
        }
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
