package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderRow;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lo que se pide junto llega junto, y varios pedidos del mismo comprador pueden compartir paquete: de la compra por
 * HTTP a la guía, el almacén, el seguimiento y el correo, contra un Postgres real.
 *
 * <p>YunExpress es un servidor local que solo captura ({@code 127.0.0.1}): ninguna guía real puede salir de aquí.
 */
@DisplayName("Envío conjunto · migración v223, una guía para varios pedidos")
@TestPropertySource(properties = {"nexadrop.yunexpress.enabled=true", "nexadrop.yunexpress.app-id=it",
        "nexadrop.yunexpress.app-secret=it-secret", "nexadrop.yunexpress.source-key=it-source",
        "nexadrop.fulfillment.joint-shipment.enabled=true",
        // La pasada la lanza la prueba; la del planificador, una vez al día, no estorba.
        "nexadrop.fulfillment.sync-interval-ms=86400000", "nexadrop.fulfillment.sync-enabled=true",
        "nexadrop.fulfillment.track-enabled=true"})
@Tag("fulfillment")
@Tag("orders")
class JointShipmentIT extends BaseIntegration {

    private static final String CREATE_PATH = "/v1/order/package/create";
    private static final String TRACK_PATH = "/v1/track-service/info/get";
    private static final String JOINT = "/api/admin/purchases/joint-shipments";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private static final List<String> CREATED = new CopyOnWriteArrayList<>();
    private static final AtomicInteger WAYBILLS = new AtomicInteger();
    private static volatile String trackEvents = "[]";
    private static final HttpServer SERVER = startStub();

    @Autowired
    private FulfillmentSyncScheduler scheduler;
    @Autowired
    private PackOrderExportService packOrders;
    @Autowired
    private OrderUseCase orderUseCase;
    @Autowired
    private Environment environment;

    private String buyerToken;
    private String adminToken;

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", JointShipmentIT::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = exchange.getRequestURI().getPath();
        String reply = "{\"success\":true,\"result\":{}}";
        if (path.endsWith("/oauth2/token")) {
            reply = "{\"accessToken\":\"token-de-la-prueba\",\"expiresIn\":7200}";
        } else if (path.equals(CREATE_PATH)) {
            CREATED.add(body);
            String waybill = "YTJT" + WAYBILLS.incrementAndGet();
            reply = "{\"success\":true,\"result\":{\"waybill_number\":\"" + waybill + "\",\"tracking_number\":\"\"}}";
        } else if (path.equals(TRACK_PATH)) {
            reply = "{\"success\":true,\"result\":[{\"track_Info\":{\"track_events\":" + trackEvents + "}}]}";
        }
        byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @DynamicPropertySource
    static void stubUrl(DynamicPropertyRegistry registry) {
        registry.add("nexadrop.yunexpress.base-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
    }

    @BeforeEach
    void prepareScenario() {
        // NUNCA a YunExpress de verdad.
        assertThat(environment.getProperty("nexadrop.yunexpress.base-url")).startsWith("http://127.0.0.1:");
        CREATED.clear();
        WAYBILLS.set(0);
        trackEvents = "[]";
        UUID buyer = UUID.randomUUID();
        buyerToken = jwt.userToken(buyer, "junto@nx036.local", "USER");
        adminToken = jwt.userToken(UUID.randomUUID(), "admin@nx036.local", "ADMIN");
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, country, created_at, updated_at)"
                + " VALUES (?, 'junto@nx036.local', 'USER', true, 'es', 'ES', now(), now())", buyer);
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents, currency_default,"
                + " status, created_at, updated_at) VALUES (gen_random_uuid(), ?, 100000000, 0, 'USD', 'ACTIVE', now(),"
                + " now())", buyer);
        for (String[] rate : new String[][]{{"EUR", "0.93690400"}, {"CNY", "6.70595000"}}) {
            jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active)"
                    + " VALUES (gen_random_uuid(), ?, ?, ?, 'es-ES', ?::numeric, true) ON CONFLICT (code) DO NOTHING",
                    rate[0], rate[0], rate[0], rate[1]);
        }
        jdbcTemplate.update("INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code,"
                + " max_weight_grams, volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,"
                + " max_height_mm, single_parcel_only, active, created_by) VALUES (gen_random_uuid(), 'YUNEXPRESS',"
                + " 'THPHR', '*', 2000, 8000, 0, 0, 0, 0, false, true, 'it')");
        jdbcTemplate.update("INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone,"
                + " base_cents, per_kg_cents, eta_min_days, eta_max_days, enabled) VALUES (gen_random_uuid(),"
                + " 'YUNEXPRESS', 'ES', 'ES', 'EU', 500, 0, 5, 10, true)");
        jdbcTemplate.update("INSERT INTO carrier_rate (id, carrier, channel_code, country_code, hasta_gramos,"
                + " registro_rmb, precio_rmb_kg, min_gramos, escalon_gramos, nombre_canal, dias_min, dias_max,"
                + " desvio_rmb, activo, medido_en, created_at, updated_at) VALUES (gen_random_uuid(), 'YUNEXPRESS',"
                + " 'THPHR', 'ES', 2000, 40.24, 0, 0, 0, 'Linea THPHR', 5, 10, 0, true, now(), now(), now())");
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " carrier_max_amount, carrier_max_currency, carrier_max_alt_amount, carrier_max_alt_currency,"
                + " carrier_prepays_vat, vat_prepay_service_code, group_declaration_lines, de_minimis_applies, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), 'ES', 'DDP', 150, 'EUR', 'BLOCK', 5.00, 'EUR',"
                + " 150, 'EUR', 155, 'USD', true, 'V1', true, true, true, now(), now())");
        jdbcTemplate.update("INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active, created_at,"
                + " updated_at) VALUES (gen_random_uuid(), 'ES', 'IVA', 2100, true, now(), now())");
    }

    @Test
    @DisplayName("un pedido de vaquero, zapatos y anillo de tres proveedores: un paquete, una guía y un registro de almacén")
    void jeansShoesAndRingArriveTogether() {
        UUID address = address();
        UUID order = buy(address, product("6203423500", 560, 20, "Cotton jeans"),
                product("6404110000", 720, 25, "Canvas shoes"), product("7117190000", 15, 3, "Metal ring"));
        assertThat(count("SELECT count(*) FROM supplier_purchase WHERE order_id = ?", order)).isEqualTo(3);

        goodsLeave(order, "SF-VAQUERO", "SF-ZAPATOS", "SF-ANILLO");
        pass();

        assertThat(CREATED).as("una sola guía").hasSize(1);
        assertThat(CREATED.get(0)).contains("6203423500", "6404110000", "7117190000");
        assertThat(count("SELECT count(*) FROM order_shipment WHERE order_id = ?", order)).isEqualTo(1);
        PackOrderRow row = onlyWarehouseRow();
        assertThat(row.service()).isEqualTo(PackServiceType.CONSOLIDATE);
        assertThat(row.domesticNumbers()).containsExactlyInAnyOrder("SF-VAQUERO", "SF-ZAPATOS", "SF-ANILLO");
        assertThat(row.ytNumbers()).containsExactly("YTJT1");
    }

    @Test
    @DisplayName("dos pedidos juntados: una guía, un registro de almacén, el seguimiento en los dos y un solo correo")
    void twoJoinedOrdersShareEverything() {
        UUID address = address();
        UUID first = buy(address, product("6109100000", 300, 12, "Cotton T-shirt"));
        UUID second = buy(address, product("6110200000", 500, 18, "Cotton sweater"));
        List<Integer> chargedBefore = totals(first, second);

        JsonNode proposal = overview(first).get("proposals").get(0);
        assertThat(numbers(proposal)).containsExactly(number(first), number(second));
        assertThat(proposal.get("weightGrams").asInt()).isEqualTo(800);
        assertThat(proposal.get("savingsFormatted").asText()).contains("€");
        assertThat(proposal.get("deadlineAt").isNull()).as("aún no ha salido nada").isTrue();

        // Con la mercancía del primero en camino no se emite: hay otro con el que puede ir.
        goodsLeave(first, "SF-1");
        pass();
        assertThat(CREATED).isEmpty();

        post("/join", adminToken, first, second).expectStatus().isOk();
        post("/join", adminToken, first, second).expectStatus().isEqualTo(409);
        pass();
        assertThat(CREATED).as("falta la mercancía del segundo").isEmpty();
        goodsLeave(second, "SF-2");
        pass();
        pass();

        assertThat(CREATED).as("dos pasadas, una guía").hasSize(1);
        assertThat(CREATED.get(0)).contains("6109100000", "6110200000", number(first));
        assertThat(tracking(first)).isEqualTo("YTJT1");
        assertThat(tracking(second)).isEqualTo("YTJT1");
        assertThat(count("SELECT count(*) FROM order_shipment WHERE order_id IN (?, ?)", first, second)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM order_shipment_item")).as("el bulto lleva lo de los dos").isEqualTo(2);
        assertThat(totals(first, second)).as("no cambia lo cobrado").isEqualTo(chargedBefore);
        PackOrderRow row = onlyWarehouseRow();
        assertThat(row.service()).isEqualTo(PackServiceType.CONSOLIDATE);
        assertThat(row.domesticNumbers()).containsExactlyInAnyOrder("SF-1", "SF-2");
        assertThat(travelsWith(second)).containsExactly(number(first));
        assertThat(overview(second).get("joined").get(0).get("status").asText()).isEqualTo("ISSUED");
        post("/separate", adminToken, first, second).expectStatus().isEqualTo(409);

        trackEvents = """
                [{"track_node_code":"DELIVERED","process_content":"Delivered","process_utc_time":"2026-12-30T10:00:00Z"}]
                """;
        pass();
        pass();

        assertThat(status(first)).isEqualTo("DELIVERED");
        assertThat(status(second)).isEqualTo("DELIVERED");
        String both = number(first) + " + " + number(second);
        assertThat(count("SELECT count(*) FROM outbound_email WHERE body_html LIKE ?", "%" + both + "%"))
                .as("«en camino» y «entregado», una vez cada uno y con los dos números").isEqualTo(2);
    }

    @Test
    @DisplayName("cancelar uno antes de la guía libera al otro, que sale solo")
    void cancellingOneBeforeTheWaybillFreesTheOther() {
        UUID address = address();
        UUID first = buy(address, product("6109100000", 300, 12, "Cotton T-shirt"));
        UUID second = buy(address, product("6110200000", 500, 18, "Cotton sweater"));
        post("/join", adminToken, first, second).expectStatus().isOk();
        goodsLeave(second, "SF-2");

        orderUseCase.cancelOrder(first);
        pass();
        pass();

        assertThat(CREATED).hasSize(1);
        assertThat(CREATED.get(0)).contains("6110200000").doesNotContain("6109100000");
        assertThat(tracking(first)).isNull();
        assertThat(tracking(second)).isEqualTo("YTJT1");
        assertThat(jdbcTemplate.queryForObject("SELECT dissolve_reason FROM joint_shipment", String.class))
                .isEqualTo("ORDER_GONE");
    }

    @Test
    @DisplayName("cancelar el principal después de la guía no deja sin seguimiento al otro")
    void cancellingTheHostAfterTheWaybillKeepsTheOtherMoving() {
        UUID address = address();
        UUID first = buy(address, product("6109100000", 300, 12, "Cotton T-shirt"));
        UUID second = buy(address, product("6110200000", 500, 18, "Cotton sweater"));
        post("/join", adminToken, first, second).expectStatus().isOk();
        goodsLeave(first, "SF-1");
        goodsLeave(second, "SF-2");
        pass();
        assertThat(tracking(second)).isEqualTo("YTJT1");

        orderUseCase.cancelOrder(first);
        trackEvents = """
                [{"track_node_code":"DELIVERED","process_content":"Delivered","process_utc_time":"2026-12-30T10:00:00Z"}]
                """;
        pass();

        assertThat(status(first)).isEqualTo("CANCELLED");
        assertThat(status(second)).isEqualTo("DELIVERED");
        assertThat(count("SELECT count(*) FROM outbound_email WHERE body_html LIKE ? AND body_html NOT LIKE ?",
                "%" + number(second) + "%", "%" + number(first) + "%")).isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("por separado o con las 48 h vencidas, cada pedido saca su guía")
    void separatedOrOverdueOrdersLeaveOnTheirOwn() {
        UUID address = address();
        UUID first = buy(address, product("6109100000", 300, 12, "Cotton T-shirt"));
        UUID second = buy(address, product("6110200000", 500, 18, "Cotton sweater"));
        goodsLeave(first, "SF-1");
        jdbcTemplate.update("UPDATE supplier_purchase SET shipped_at = now() - interval '49 hours' WHERE order_id = ?",
                first);
        pass();
        assertThat(tracking(first)).as("plazo vencido").isEqualTo("YTJT1");

        UUID third = buy(address, product("6109100000", 300, 12, "Cotton T-shirt"));
        post("/separate", adminToken, second, third).expectStatus().isNoContent();
        goodsLeave(second, "SF-2");
        goodsLeave(third, "SF-3");
        pass();

        assertThat(List.of(tracking(second), tracking(third))).containsExactlyInAnyOrder("YTJT2", "YTJT3");
    }

    @Test
    @DisplayName("dos administradores juntan a la vez: una sola unión")
    void twoSimultaneousJoinsCreateOneUnion() throws Exception {
        UUID address = address();
        UUID first = buy(address, product("6109100000", 300, 12, "Cotton T-shirt"));
        UUID second = buy(address, product("6110200000", 500, 18, "Cotton sweater"));
        Callable<Integer> join = () -> post("/join", adminToken, first, second).returnResult(String.class).getStatus()
                .value();
        List<Integer> codes;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> done = pool.invokeAll(List.of(join, join));
            codes = List.of(done.get(0).get(), done.get(1).get());
        }

        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        assertThat(count("SELECT count(*) FROM joint_shipment")).isEqualTo(1);
    }

    @Test
    @DisplayName("solo un administrador puede juntar o separar")
    void onlyAnAdministratorDecides() {
        UUID any = UUID.randomUUID();
        post("/join", buyerToken, any, any).expectStatus().isForbidden();
        post("/separate", buyerToken, any, any).expectStatus().isForbidden();
    }

    // ---------------------------------------------------------------- apoyo

    /** Una pasada del planificador, sin su cerrojo entre réplicas: dos seguidas en menos de 5 s se saltarían. */
    private void pass() {
        AopTestUtils.<FulfillmentSyncScheduler>getUltimateTargetObject(scheduler).run();
    }

    private UUID product(String hs, int grams, int priceUsd, String titleEn) {
        UUID supplier = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name) VALUES (?, ?, '1688', 'Fabrica')",
                supplier, "SUP-" + supplier);
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price,"
                + " currency, shipping_cny, iva_cny, weight_grams, hs_code, battery_type, length_mm, width_mm,"
                + " height_mm, customs_material, customs_usage, country_of_origin, supplier_id, created_at, updated_at)"
                + " VALUES (?, ?, ?, 'TEST', '测试商品', 'ACTIVE', 1, ?, 'USD', 0, 0, ?, ?, 'NONE', 100, 100, 50,"
                + " 'Cotton', 'Daily wear', 'CN', ?, now(), now())", id, "producto-" + suffix, "ext-" + suffix,
                priceUsd, grams, hs, supplier);
        jdbcTemplate.update("INSERT INTO product_translation (id, product_id, language, title, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, 'en', ?, now(), now())", id, titleEn);
        return id;
    }

    private UUID address() {
        return UUID.fromString(json(client.post().uri("/api/me/addresses")
                .header(HttpHeaders.AUTHORIZATION, bearer(buyerToken)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"fullName":"Comprador De Prueba","phone":"+34600000000","line1":"Gran Via","houseNumber":"12",
                         "line2":"3º B","city":"Madrid","state":"M","postalCode":"28013","country":"ES",
                         "email":"junto@nx036.local","isDefault":true}
                        """).exchange()).get("id").asText());
    }

    private UUID buy(UUID address, UUID... products) {
        String items = Arrays.stream(products).map(p -> "{\"productId\":\"" + p + "\",\"quantity\":1}")
                .collect(Collectors.joining(","));
        JsonNode created = json(
                client.post().uri("/api/me/orders/checkout").header(HttpHeaders.AUTHORIZATION, bearer(buyerToken))
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .bodyValue("{\"shippingAddressId\":\"" + address + "\",\"paymentMethod\":\"WALLET\","
                                + "\"shippingOptionCode\":\"THPHR\",\"shippingCarrier\":\"YUNEXPRESS\",\"items\":["
                                + items + "]}")
                        .exchange());
        assertThat(created.has("id")).as("compra: %s", created).isTrue();
        UUID id = UUID.fromString(created.get("id").asText());
        assertThat(status(id)).isEqualTo("PAID");
        return id;
    }

    /** Lo que hace el administrador en la cola: comprar cada parte y anotar su número nacional. */
    private void goodsLeave(UUID order, String... domestic) {
        List<UUID> purchases = jdbcTemplate.queryForList("SELECT id FROM supplier_purchase WHERE order_id = ?",
                UUID.class, order);
        assertThat(purchases).hasSize(domestic.length);
        for (UUID p : purchases) {
            admin("/api/admin/purchases/" + p + "/bought", "{\"purchaseRef\":\"1688\",\"costCny\":10}");
        }
        for (int i = 0; i < domestic.length; i++) {
            admin("/api/admin/purchases/" + purchases.get(i) + "/shipped",
                    "{\"domesticTracking\":\"" + domestic[i] + "\",\"domesticCarrier\":\"SF\"}");
        }
        assertThat(status(order)).isEqualTo("FORWARDED");
    }

    private void admin(String uri, String body) {
        client.post().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk();
    }

    private WebTestClient.ResponseSpec post(String action, String token, UUID... orders) {
        String ids = Arrays.stream(orders).map(o -> "\"" + o + "\"").collect(Collectors.joining(","));
        return client.post().uri(JOINT + action).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"orderIds\":[" + ids + "]}").exchange();
    }

    private JsonNode overview(UUID order) {
        return json(client.get().uri(JOINT + "?orderIds=" + order).header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                .exchange());
    }

    private List<String> travelsWith(UUID order) {
        JsonNode detail = json(client.get().uri("/api/me/orders/" + order)
                .header(HttpHeaders.AUTHORIZATION, bearer(buyerToken)).exchange());
        return detail.get("travelsWith").valueStream().map(JsonNode::asText).toList();
    }

    private static List<String> numbers(JsonNode group) {
        return group.get("orders").valueStream().map(o -> o.get("orderNumber").asText()).toList();
    }

    private PackOrderRow onlyWarehouseRow() {
        PackOrderExportService.PackOrderPlan plan = packOrders.plan();
        assertThat(plan.issues()).isEmpty();
        assertThat(plan.rows()).hasSize(1);
        return plan.rows().get(0);
    }

    private static JsonNode json(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        return JSON.readTree(text == null ? "{}" : text);
    }

    private String status(UUID order) {
        return column("status", order);
    }

    private String tracking(UUID order) {
        return column("tracking_number", order);
    }

    private String number(UUID order) {
        return column("order_number", order);
    }

    private String column(String name, UUID order) {
        return jdbcTemplate.queryForObject(
                String.format(Locale.ROOT, "SELECT %s FROM customer_order WHERE id = ?", name), String.class, order);
    }

    private List<Integer> totals(UUID... orders) {
        return Arrays
                .stream(orders).map(o -> jdbcTemplate
                        .queryForObject("SELECT total_cents FROM customer_order WHERE id = ?", Integer.class, o))
                .toList();
    }

    private int count(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }
}
