package com.nx036.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.nio.charset.StandardCharsets;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Transporte del cliente de YunExpress contra un servidor HTTP local (sin salir a internet): cacheo del
 * token, firma de cada llamada y qué respuestas se consideran error.
 *
 * <p>Las dos reglas caras de estos tests: (1) un {@code 400} con {@code success:false} es una respuesta de
 * NEGOCIO y se devuelve tal cual —tratarla como caída haría que un "la guía todavía no existe" tumbase el
 * sondeo de tracking—; y (2) un {@code 401} se reintenta UNA vez con token nuevo, porque el token dura 2 h
 * y puede caducar en el reloj del gateway antes que en el nuestro.
 */
class Cov09YunExpressClientTest {

    private static final String SECRET = "app-secret-de-prueba";
    private static final String TOKEN_PATH = "/openapi/oauth2/token";
    private static final String BUSINESS_PATH = "/v1/eco";

    private HttpServer server;
    private YunExpressClient client;

    /** Peticiones recibidas por el endpoint de negocio, en orden. */
    private final List<RequestData> received = new CopyOnWriteArrayList<>();
    /** Respuestas que dará el endpoint de negocio, una por llamada (la última se repite). */
    private final Deque<Reply> dash = new ConcurrentLinkedDeque<>();
    private final AtomicInteger requestedTokens = new AtomicInteger();
    private final Deque<Reply> tokenScript = new ConcurrentLinkedDeque<>();

    private record Reply(int status, String body) {
    }

    private record RequestData(String method, String uri, Map<String, String> headers, String body) {
    }

    @BeforeEach
    void startLocalServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            Assumptions.abort("No se pudo abrir un puerto local para el servidor de prueba: " + e.getMessage());
            return;
        }
        server.createContext(TOKEN_PATH, ex -> {
            requestedTokens.incrementAndGet();
            registrar(ex);
            Reply r = siguiente(tokenScript,
                    new Reply(200, "{\"accessToken\":\"tok-" + requestedTokens.get() + "\",\"expiresIn\":7200}"));
            respond(ex, r);
        });
        server.createContext(BUSINESS_PATH, ex -> {
            registrar(ex);
            respond(ex, siguiente(dash, new Reply(200, "{\"success\":true}")));
        });
        server.start();

        client = new YunExpressClient();
        set("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        set("appId", "app-1");
        set("appSecret", SECRET);
        set("sourceKey", "src-1");
    }

    @AfterEach
    void stopLocalServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void registrar(HttpExchange ex) throws IOException {
        Map<String, String> headers = new HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.get(0)));
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new RequestData(ex.getRequestMethod(), ex.getRequestURI().toString(), headers, body));
    }

    private static Reply siguiente(Deque<Reply> cola, Reply byDefault) {
        return cola.isEmpty() ? byDefault : (cola.size() == 1 ? cola.peek() : cola.poll());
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
            Field f = YunExpressClient.class.getDeclaredField(campo);
            f.setAccessible(true);
            f.set(client, valor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private RequestData lastBusinessRequest() {
        return received.stream().filter(p -> p.uri().startsWith(BUSINESS_PATH)).reduce((a, b) -> b).orElseThrow();
    }

    // ---------------------------------------------------------------- credenciales

    @Test
    void withoutAnyOfTheThreeCredentialsTheClientIsNotConfigured() {
        // hasCredentials es lo que decide si se llama a YunExpress o se usa el cálculo local: si diera true
        // con media credencial, cada envío se iría a un 401 en vez de caer al fallback.
        assertThat(client.hasCredentials()).isTrue();

        set("sourceKey", "  ");
        assertThat(client.hasCredentials()).isFalse();
        set("sourceKey", "src-1");
        set("appSecret", null);
        assertThat(client.hasCredentials()).isFalse();
        set("appSecret", SECRET);
        set("appId", "");
        assertThat(client.hasCredentials()).isFalse();
    }

    // ---------------------------------------------------------------- token

    @Test
    void theTokenIsCachedAndNotRequestedAgainOnEveryCall() {
        client.get(BUSINESS_PATH, Map.of());
        client.get(BUSINESS_PATH, Map.of());

        assertThat(requestedTokens.get()).isEqualTo(1);
    }

    @Test
    void theTokenRequestIsNotSignedBecauseThereIsNothingToAuthenticateWithYet() {
        client.get(BUSINESS_PATH, Map.of());

        RequestData token = received.stream().filter(p -> p.uri().startsWith(TOKEN_PATH)).findFirst().orElseThrow();
        assertThat(token.headers()).doesNotContainKey("sign").doesNotContainKey("token");
        assertThat(token.body()).contains("client_credentials").contains("app-1").contains("src-1");
    }

    @Test
    void aTokenResponseWithoutAccessTokenIsNotAccepted() {
        // Seguir adelante con un token vacío convierte un problema de credenciales en un 401 indescifrable.
        tokenScript.add(new Reply(200, "{\"success\":false,\"msg\":\"credenciales inválidas\"}"));

        assertThatThrownBy(() -> client.get(BUSINESS_PATH, Map.of())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no trae accessToken");
    }

    @Test
    void invalidatingTheTokenForcesANewOneOnTheNextCall() {
        client.get(BUSINESS_PATH, Map.of());
        client.invalidateToken();
        client.get(BUSINESS_PATH, Map.of());

        assertThat(requestedTokens.get()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- firma de cada llamada

    @Test
    void eachCallTravelsWithTokenDateAndPathSignatureWithoutQueryString() {
        // El gateway firma el path SIN query: incluirla hace que rechace todas las peticiones con filtros.
        client.get(BUSINESS_PATH, Map.of("trackingNumber", "YT123", "vacio", ""));

        RequestData p = lastBusinessRequest();
        assertThat(p.uri()).isEqualTo(BUSINESS_PATH + "?trackingNumber=YT123");
        assertThat(p.headers()).containsEntry("token", "tok-1");
        String date = p.headers().get("date");
        assertThat(Long.parseLong(date)).isPositive();
        assertThat(p.headers()).containsEntry("sign",
                YunExpressClient.sign(YunExpressClient.signatureContent("GET", BUSINESS_PATH, null, date), SECRET));
    }

    @Test
    void thePostBodyTravelsSerializedAndIsPartOfTheSignature() {
        client.post(BUSINESS_PATH, Map.of("weight", 1200));

        RequestData p = lastBusinessRequest();
        assertThat(p.method()).isEqualTo("POST");
        assertThat(p.body()).isEqualTo("{\"weight\":1200}");
        assertThat(p.headers()).containsEntry("sign",
                YunExpressClient.sign(
                        YunExpressClient.signatureContent("POST", BUSINESS_PATH, p.body(), p.headers().get("date")),
                        SECRET));
    }

    // ---------------------------------------------------------------- errores y reintento

    @Test
    void aRejectedTokenIsRenewedAndTheCallIsRetriedOnlyOnce() {
        dash.add(new Reply(401, "{\"msg\":\"token expired\"}"));
        dash.add(new Reply(200, "{\"success\":true,\"data\":42}"));

        JsonNode res = client.get(BUSINESS_PATH, Map.of());

        assertThat(res.path("data").asInt()).isEqualTo(42);
        assertThat(requestedTokens.get()).isEqualTo(2); // el token se pidió de nuevo tras el 401
    }

    @Test
    void ifTheSecondAttemptIsAlsoRejectedTheErrorPropagates() {
        // Reintentar en bucle contra un gateway que nos ha revocado las credenciales solo agrava el problema.
        dash.add(new Reply(401, "{\"msg\":\"token expired\"}"));

        assertThatThrownBy(() -> client.get(BUSINESS_PATH, Map.of()))
                .isInstanceOf(YunExpressClient.YunExpressAuthException.class).hasMessageContaining("401");
    }

    @Test
    void aBusinessErrorReachesTheCallerEvenIfItComesWithHttp400() {
        // "La guía aún no se ha propagado" es un 400 con success:false; tratarlo como caída rompe el sondeo.
        dash.add(new Reply(400, "{\"success\":false,\"code\":\"1001\",\"msg\":\"no existe todavía\"}"));

        JsonNode res = client.get(BUSINESS_PATH, Map.of());

        assertThat(res.path("success").asBoolean()).isFalse();
        assertThat(res.path("code").asText()).isEqualTo("1001");
    }

    @Test
    void aGatewayOutageWithAnUnparseableBodyIsAnError() {
        dash.add(new Reply(500, "<html>Bad Gateway</html>"));

        assertThatThrownBy(() -> client.get(BUSINESS_PATH, Map.of())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("YunExpress HTTP 500");
    }

    @Test
    void aSuccessfulNonJsonResponseIsAnError() {
        dash.add(new Reply(200, "no soy json"));

        assertThatThrownBy(() -> client.post(BUSINESS_PATH, "{}")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no es JSON válido");
    }
}
