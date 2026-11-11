package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentFailure.Kind;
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
    private static final String SECRETO = "app-secret-de-prueba";
    private static final String RUTA = "/router/api/service";
    private static final String METODO = "ds.xms.logistics_product.getlist";

    private HttpServer server;
    private FourPxClient client;

    /** Peticiones recibidas, en orden. */
    private final List<Peticion> recibidas = new CopyOnWriteArrayList<>();
    /** Respuestas que dará el servidor, una por llamada (la última se repite). */
    private final Deque<Respuesta> guion = new ArrayDeque<>();

    private record Respuesta(int status, String body) {
    }

    private record Peticion(String metodo, String uri, Map<String, String> query, Map<String, String> cabeceras,
            String cuerpo) {
    }

    @BeforeEach
    void arrancarServidorLocal() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            Assumptions.abort("No se pudo abrir un puerto local para el servidor de prueba: " + e.getMessage());
            return;
        }
        server.createContext(RUTA, ex -> {
            registrar(ex);
            responder(ex, siguiente());
        });
        server.start();

        client = new FourPxClient();
        set("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        set("appKey", APP_KEY);
        set("appSecret", SECRETO);
        set("language", "en");
    }

    @AfterEach
    void pararServidorLocal() {
        if (server != null) {
            server.stop(0);
        }
    }

    // ── La firma de lo que realmente se envía ────────────────────────────────────────────────────

    @Test
    void la_firma_que_viaja_corresponde_al_cuerpo_que_llega_al_servidor() {
        guion.add(new Respuesta(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METODO, "1.0.0", Map.of("transport_mode", "5"));

        Peticion p = recibidas.getFirst();
        String esperada = FourPxClient.md5Hex(FourPxClient.signatureContent(APP_KEY, "json", METODO,
                p.query().get("timestamp"), "1.0.0", p.cuerpo(), SECRETO));
        assertThat(p.query().get("sign")).as("se firma el cuerpo literal que se manda").isEqualTo(esperada);
    }

    /**
     * El caso que rompe en producción y no en las pruebas si no se vigila: la declaración aduanera lleva
     * chino obligatorio, y una firma calculada sobre otra codificación pasa desapercibida con cuerpos
     * latinos.
     */
    @Test
    void un_cuerpo_con_chino_viaja_en_utf8_y_su_firma_cuadra() {
        guion.add(new Respuesta(200, "{\"result\":\"1\",\"data\":[{\"ok\":1}]}"));
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("declare_product_name_cn", "猫碗");
        payload.put("city", "Alcalá");

        client.call("ds.xms.order.create", "1.1.0", payload);

        Peticion p = recibidas.getFirst();
        assertThat(p.cuerpo()).contains("猫碗").contains("Alcalá");
        String esperada = FourPxClient.md5Hex(FourPxClient.signatureContent(APP_KEY, "json", "ds.xms.order.create",
                p.query().get("timestamp"), "1.1.0", p.cuerpo(), SECRETO));
        assertThat(p.query().get("sign")).isEqualTo(esperada);
    }

    @Test
    void los_comunes_van_en_la_url_y_el_cuerpo_en_el_body_como_json() {
        guion.add(new Respuesta(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METODO, "1.0.0", Map.of("transport_mode", "5"));

        Peticion p = recibidas.getFirst();
        assertThat(p.metodo()).isEqualTo("POST");
        assertThat(p.query()).containsEntry("method", METODO).containsEntry("app_key", APP_KEY)
                .containsEntry("v", "1.0.0").containsEntry("format", "json").containsEntry("language", "en")
                .containsKeys("timestamp", "sign");
        assertThat(p.cabeceras().get("content-type")).contains("application/json");
        assertThat(p.cuerpo()).isEqualTo("{\"transport_mode\":\"5\"}");
    }

    /** Su documentación lo pide; su propio SDK no lo manda y la llamada funciona igual. */
    @Test
    void el_secreto_no_viaja_nunca_en_la_peticion() {
        guion.add(new Respuesta(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METODO, "1.0.0", Map.of("transport_mode", "5"));

        Peticion p = recibidas.getFirst();
        assertThat(p.query()).doesNotContainKeys("secret_key", "app_secret");
        assertThat(p.uri()).doesNotContain(SECRETO);
        assertThat(p.cuerpo()).doesNotContain(SECRETO);
    }

    @Test
    void el_timestamp_va_en_milisegundos() {
        guion.add(new Respuesta(200, "{\"result\":\"1\",\"data\":[]}"));
        long antes = System.currentTimeMillis();

        client.call(METODO, "1.0.0", Map.of());

        long enviado = Long.parseLong(recibidas.getFirst().query().get("timestamp"));
        assertThat(enviado).isBetween(antes, System.currentTimeMillis());
    }

    @Test
    void un_cuerpo_que_ya_es_cadena_se_manda_tal_cual_sin_reserializar() {
        guion.add(new Respuesta(200, "{\"result\":\"1\",\"data\":[]}"));

        client.call(METODO, "1.0.0", "{\"b\":2,\"a\":1}");

        assertThat(recibidas.getFirst().cuerpo()).as("el orden de claves se conserva, o la firma no cuadraría")
                .isEqualTo("{\"b\":2,\"a\":1}");
    }

    // ── Qué es un rechazo y qué es una caída ─────────────────────────────────────────────────────

    /** Medido: con la firma mal, 4PX responde HTTP 200 y el estado real va en {@code result}. */
    @Test
    void un_200_con_result_cero_es_un_rechazo_y_no_un_exito() {
        guion.add(new Respuesta(200, """
                {"result":"0","msg":"系统处理失败","errors":[{"error_code":"000012","error_msg":"签名验证错误"}]}"""));

        assertThatThrownBy(() -> client.call(METODO, "1.0.0", Map.of())).isInstanceOf(FulfillmentFailure.class)
                .hasMessageContaining("签名验证错误").extracting(e -> ((FulfillmentFailure) e).kind())
                .isEqualTo(Kind.PERMANENT);
    }

    @Test
    void un_rechazo_transitorio_se_clasifica_como_tal() {
        guion.add(new Respuesta(200, "{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000007\"}]}"));

        assertThatThrownBy(() -> client.call("ds.xms.order.create", "1.1.0", Map.of()))
                .isInstanceOf(FulfillmentFailure.class).extracting(e -> ((FulfillmentFailure) e).isPermanent())
                .isEqualTo(false);
    }

    /**
     * El pedido que no existe llega como éxito con la lista vacía. Tiene que devolver normalmente, porque
     * es justo lo que se consulta antes de reintentar un alta para no duplicar la guía.
     */
    @Test
    void un_pedido_que_no_existe_devuelve_sin_datos_y_sin_lanzar() {
        guion.add(new Respuesta(200, """
                {"data":[],"msg":"System processing succeeded","result":"1"}"""));

        FourPxResponse r = client.call("ds.xms.order.get", "1.1.0", Map.of("request_no", "NX036-NO-EXISTE"));

        assertThat(r.ok()).isTrue();
        assertThat(r.hasData()).isFalse();
    }

    @Test
    void un_codigo_que_no_es_2xx_es_infraestructura_y_no_un_rechazo() {
        guion.add(new Respuesta(502, "<html>bad gateway</html>"));

        assertThatThrownBy(() -> client.call(METODO, "1.0.0", Map.of())).isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(FulfillmentFailure.class).hasMessageContaining("4PX HTTP 502");
    }

    @Test
    void una_respuesta_que_no_es_json_se_denuncia_con_su_cuerpo() {
        guion.add(new Respuesta(200, "no soy json"));

        assertThatThrownBy(() -> client.call(METODO, "1.0.0", Map.of())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no es JSON válido").hasMessageContaining("no soy json");
    }

    @Test
    void un_data_que_viene_como_cadena_con_json_dentro_llega_parseado_al_llamador() {
        guion.add(new Respuesta(200, """
                {"result":"1","data":"[{\\"4px_tracking_no\\":\\"500112999268\\"}]"}"""));

        FourPxResponse r = client.call(METODO, "1.0.0", Map.of());

        assertThat(r.data().isArray()).isTrue();
        assertThat(r.data().get(0).path("4px_tracking_no").asText()).isEqualTo("500112999268");
    }

    // ── Arnés ────────────────────────────────────────────────────────────────────────────────────

    private Respuesta siguiente() {
        if (guion.isEmpty()) {
            return new Respuesta(200, "{\"result\":\"1\",\"data\":[]}");
        }
        return guion.size() == 1 ? guion.peek() : guion.poll();
    }

    private void registrar(HttpExchange ex) throws IOException {
        Map<String, String> cabeceras = new HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> cabeceras.put(k.toLowerCase(), v.getFirst()));
        String cuerpo = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        recibidas.add(new Peticion(ex.getRequestMethod(), ex.getRequestURI().toString(),
                parsearQuery(ex.getRequestURI().getRawQuery()), cabeceras, cuerpo));
    }

    private static Map<String, String> parsearQuery(String raw) {
        Map<String, String> params = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return params;
        }
        for (String par : raw.split("&")) {
            int igual = par.indexOf('=');
            if (igual > 0) {
                params.put(URLDecoder.decode(par.substring(0, igual), StandardCharsets.UTF_8),
                        URLDecoder.decode(par.substring(igual + 1), StandardCharsets.UTF_8));
            }
        }
        return params;
    }

    private static void responder(HttpExchange ex, Respuesta r) throws IOException {
        byte[] salida = r.body().getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(r.status(), salida.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(salida);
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
