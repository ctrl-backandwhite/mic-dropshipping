package com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure.Kind;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Transporte del cliente de 4PX contra un servidor HTTP local (sin salir a internet).
 *
 * <p>Las tres reglas caras que se comprueban aquí, todas medidas contra su servidor el 9-nov-2026:
 *
 * <ol>
 *   <li><b>Se firma exactamente el cuerpo que se envía.</b> El test recalcula la firma desde el cuerpo
 *       que llegó al servidor y la compara con la que viajó en la URL. Si alguien mete una
 *       reserialización entre firmar y mandar, esto es lo único que avisa: 4PX contesta con un error
 *       genérico que no menciona la firma.</li>
 *   <li><b>El secreto NO viaja.</b> Su documentación lista {@code secret_key} como parámetro común
 *       obligatorio; mandarlo pondría el App Secret en la cadena de consulta de la URL.</li>
 *   <li><b>El código HTTP es siempre 200</b>, también cuando rechazan la llamada. Un 200 con
 *       {@code result:"0"} es un rechazo, y un código que no sea 2xx es infraestructura.</li>
 * </ol>
 */
class FourPxClientTest {

    private static final String APP_KEY = "app-key-de-prueba";
    private static final String SECRET = "app-secret-de-prueba";
    private static final String PATH = "/router/api/service";
    private static final String METHOD = "ds.xms.logistics_product.getlist";

    private HttpServer server;
    private FourPxClient client;

    /** Peticiones recibidas, en orden. */
    private final List<RequestData> received = new CopyOnWriteArrayList<>();
    /** Respuestas que dará el servidor, una por llamada (la última se repite). */
    private final Deque<Reply> dash = new ArrayDeque<>();

    private record Reply(int status, String body) {
    }

    private record RequestData(String method, String uri, Map<String, String> query, Map<String, String> headers,
            String body) {
    }

    @BeforeEach
    void startLocalServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            Assumptions.abort("No se pudo abrir un puerto local para el servidor de prueba: " + e.getMessage());
            return;
        }
        server.createContext(PATH, ex -> {
            registrar(ex);
            respond(ex, siguiente());
        });
        server.start();

        client = new FourPxClient();
        set("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        set("appKey", APP_KEY);
        set("appSecret", SECRET);
        set("language", "en");
    }

    @AfterEach
    void stopLocalServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    // ── La firma de lo que realmente se envía ────────────────────────────────────────────────────

    @Test
    void the_signature_sent_matches_the_body_that_reaches_the_server() {
        dash.add(new Reply(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METHOD, "1.0.0", Map.of("transport_mode", "5"));

        RequestData p = received.getFirst();
        String expected = FourPxClient.md5Hex(FourPxClient.signatureContent(APP_KEY, "json", METHOD,
                p.query().get("timestamp"), "1.0.0", p.body(), SECRET));
        assertThat(p.query().get("sign")).as("se firma el cuerpo literal que se manda").isEqualTo(expected);
    }

    /**
     * El caso que rompe en producción y no en las pruebas si no se vigila: la declaración aduanera lleva
     * chino obligatorio, y una firma calculada sobre otra codificación pasa desapercibida con cuerpos
     * latinos.
     */
    @Test
    void a_body_with_chinese_travels_as_utf8_and_its_signature_matches() {
        dash.add(new Reply(200, "{\"result\":\"1\",\"data\":[{\"ok\":1}]}"));
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("declare_product_name_cn", "猫碗");
        payload.put("city", "Alcalá");

        client.call("ds.xms.order.create", "1.1.0", payload);

        RequestData p = received.getFirst();
        assertThat(p.body()).contains("猫碗").contains("Alcalá");
        String expected = FourPxClient.md5Hex(FourPxClient.signatureContent(APP_KEY, "json", "ds.xms.order.create",
                p.query().get("timestamp"), "1.1.0", p.body(), SECRET));
        assertThat(p.query().get("sign")).isEqualTo(expected);
    }

    @Test
    void common_params_go_in_the_url_and_the_payload_in_the_body_as_json() {
        dash.add(new Reply(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METHOD, "1.0.0", Map.of("transport_mode", "5"));

        RequestData p = received.getFirst();
        assertThat(p.method()).isEqualTo("POST");
        assertThat(p.query()).containsEntry("method", METHOD).containsEntry("app_key", APP_KEY)
                .containsEntry("v", "1.0.0").containsEntry("format", "json").containsEntry("language", "en")
                .containsKeys("timestamp", "sign");
        assertThat(p.headers().get("content-type")).contains("application/json");
        assertThat(p.body()).isEqualTo("{\"transport_mode\":\"5\"}");
    }

    /** Su documentación lo pide; su propio SDK no lo manda y la llamada funciona igual. */
    @Test
    void the_secret_never_travels_in_the_request() {
        dash.add(new Reply(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METHOD, "1.0.0", Map.of("transport_mode", "5"));

        RequestData p = received.getFirst();
        assertThat(p.query()).doesNotContainKeys("secret_key", "app_secret");
        assertThat(p.uri()).doesNotContain(SECRET);
        assertThat(p.body()).doesNotContain(SECRET);
    }

    @Test
    void the_timestamp_is_in_milliseconds() {
        dash.add(new Reply(200, "{\"result\":\"1\",\"data\":[]}"));
        long antes = System.currentTimeMillis();

        client.call(METHOD, "1.0.0", Map.of());

        long sent = Long.parseLong(received.getFirst().query().get("timestamp"));
        assertThat(sent).isBetween(antes, System.currentTimeMillis());
    }

    @Test
    void a_body_already_a_string_is_sent_as_is_without_reserializing() {
        dash.add(new Reply(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METHOD, "1.0.0", "{\"b\":2,\"a\":1}");

        assertThat(received.getFirst().body()).as("el orden de claves se conserva, o la firma no cuadraría")
                .isEqualTo("{\"b\":2,\"a\":1}");
    }

    // ── Qué es un rechazo y qué es una caída ─────────────────────────────────────────────────────

    /** Medido: con la firma mal, 4PX responde HTTP 200 y el estado real va en {@code result}. */
    @Test
    void a_200_with_result_zero_is_a_rejection_not_a_success() {
        dash.add(new Reply(200, """
                {"result":"0","msg":"系统处理失败","errors":[{"error_code":"000012","error_msg":"签名验证错误"}]}"""));

        assertThatThrownBy(() -> client.call(METHOD, "1.0.0", Map.of())).isInstanceOf(FulfillmentFailure.class)
                .hasMessageContaining("签名验证错误").extracting(e -> ((FulfillmentFailure) e).kind())
                .isEqualTo(Kind.PERMANENT);
    }

    @Test
    void a_transient_rejection_is_classified_as_such() {
        dash.add(new Reply(200, "{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000007\"}]}"));

        assertThatThrownBy(() -> client.call("ds.xms.order.create", "1.1.0", Map.of()))
                .isInstanceOf(FulfillmentFailure.class).extracting(e -> ((FulfillmentFailure) e).isPermanent())
                .isEqualTo(false);
    }

    /**
     * El pedido que no existe llega como éxito con la lista vacía. Tiene que devolver normalmente, porque
     * es justo lo que se consulta antes de reintentar un alta para no duplicar la guía.
     */
    @Test
    void an_order_that_does_not_exist_returns_no_data_without_throwing() {
        dash.add(new Reply(200, """
                {"data":[],"msg":"System processing succeeded","result":"1"}"""));

        FourPxResponse r = client.call("ds.xms.order.get", "1.1.0", Map.of("request_no", "NX036-NO-EXISTE"));

        assertThat(r.ok()).isTrue();
        assertThat(r.hasData()).isFalse();
    }

    @Test
    void a_non_2xx_code_is_infrastructure_not_a_rejection() {
        dash.add(new Reply(502, "<html>bad gateway</html>"));

        assertThatThrownBy(() -> client.call(METHOD, "1.0.0", Map.of())).isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(FulfillmentFailure.class).hasMessageContaining("4PX HTTP 502");
    }

    @Test
    void a_non_json_response_is_reported_with_its_body() {
        dash.add(new Reply(200, "no soy json"));

        assertThatThrownBy(() -> client.call(METHOD, "1.0.0", Map.of())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no es JSON válido").hasMessageContaining("no soy json");
    }

    @Test
    void data_coming_as_a_string_with_json_inside_reaches_the_caller_parsed() {
        dash.add(new Reply(200, """
                {"result":"1","data":"[{\\"4px_tracking_no\\":\\"500112999268\\"}]"}"""));

        FourPxResponse r = client.call(METHOD, "1.0.0", Map.of());

        assertThat(r.data().isArray()).isTrue();
        assertThat(r.data().get(0).path("4px_tracking_no").asText()).isEqualTo("500112999268");
    }

    // ── Arnés ────────────────────────────────────────────────────────────────────────────────────

    private Reply siguiente() {
        if (dash.isEmpty()) {
            return new Reply(200, "{\"result\":\"1\",\"data\":[]}");
        }
        return dash.size() == 1 ? dash.peek() : dash.poll();
    }

    private void registrar(HttpExchange ex) throws IOException {
        Map<String, String> headers = new HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.getFirst()));
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new RequestData(ex.getRequestMethod(), ex.getRequestURI().toString(),
                parseQuery(ex.getRequestURI().getRawQuery()), headers, body));
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> params = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return params;
        }
        for (String par : raw.split("&")) {
            int equal = par.indexOf('=');
            if (equal > 0) {
                params.put(URLDecoder.decode(par.substring(0, equal), StandardCharsets.UTF_8),
                        URLDecoder.decode(par.substring(equal + 1), StandardCharsets.UTF_8));
            }
        }
        return params;
    }

    private static void respond(HttpExchange ex, Reply r) throws IOException {
        byte[] output = r.body().getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(r.status(), output.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(output);
        }
    }

    private void set(String campo, String valor) {
        try {
            Field f = FourPxClient.class.getDeclaredField(campo);
            f.setAccessible(true);
            f.set(client, valor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("no se pudo inyectar " + campo, e);
        }
    }
}
