package com.nx036.dropshipping.infrastructure.integration.push;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.domain.model.UserDevice;
import com.nx036.dropshipping.domain.repository.UserDeviceRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El emisor de FCM contra un servidor HTTP simulado (el JDK, sin dependencias nuevas).
 *
 * <p>Fija lo que es responsabilidad nuestra: la forma EXACTA del mensaje (de ella depende que
 * {@code expo-notifications} lo pinte y entregue el toque con su {@code data}), retirar los testigos muertos,
 * y no tumbar nunca lo que provocó el aviso ni el arranque.
 */
@DisplayName("Emisor FCM HTTP v1")
class FcmPushSenderTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID USER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    /** Lo que recibió el servidor simulado: ruta, cabecera de autorización y cuerpo, por petición. */
    private record RequestData(String path, String autorizacion, JsonNode body) {
    }

    private HttpServer server;
    private final List<RequestData> requests = new CopyOnWriteArrayList<>();
    private Function<String, int[]> statusByToken = t -> new int[]{200};
    private Function<String, String> bodyByToken = t -> "{\"name\":\"projects/p/messages/1\"}";
    private UserDeviceRepository devices;
    private FcmPushSender sender;

    @BeforeEach
    void starts() throws IOException {
        devices = mock(UserDeviceRepository.class);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            JsonNode body = JSON.readTree(exchange.getRequestBody());
            String token = body.path("message").path("token").asText();
            requests.add(new RequestData(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"), body));
            byte[] reply = bodyByToken.apply(token).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusByToken.apply(token)[0], reply.length);
            exchange.getResponseBody().write(reply);
            exchange.close();
        });
        server.start();
        sender = new FcmPushSender(WebClient.builder(), devices, () -> "token-de-acceso", "nx036-fc8b0",
                "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void forTarget() {
        server.stop(0);
    }

    private static UserDevice dispositivo(String token) {
        return UserDevice.builder().id(UUID.randomUUID()).userId(USER).pushToken(token).platform("android")
                .build();
    }

    private void answerError(String token, int status, String body) {
        Function<String, int[]> previousStatus = statusByToken;
        Function<String, String> previousBody = bodyByToken;
        statusByToken = t -> t.equals(token) ? new int[]{status} : previousStatus.apply(t);
        bodyByToken = t -> t.equals(token) ? body : previousBody.apply(t);
    }

    @Test
    @DisplayName("éxito: un mensaje por testigo, data-only con title/message/body/channelId y prioridad alta")
    void successWithTheContractShape() {
        when(devices.ofUser(USER)).thenReturn(List.of(dispositivo("tok-1"), dispositivo("tok-2")));
        Map<String, Object> payloadData = Map.of("avisoId", "a1", "eventType", "ORDER_PAID", "target", "ORDER", "orderId",
                "o1");

        sender.reparte(USER, "Pago confirmado", "Hemos recibido el pago", payloadData);

        assertThat(requests).hasSize(2);
        RequestData first = requests.stream()
                .filter(p -> "tok-1".equals(p.body().path("message").path("token").asText())).findFirst()
                .orElseThrow();
        assertThat(first.path()).isEqualTo("/v1/projects/nx036-fc8b0/messages:send");
        assertThat(first.autorizacion()).isEqualTo("Bearer token-de-acceso");
        JsonNode message = first.body().path("message");
        // Data-only: SIN bloque notification (con él Android lo pinta el sistema y no expo-notifications).
        assertThat(message.has("notification")).isFalse();
        JsonNode data = message.path("data");
        assertThat(data.path("title").asText()).isEqualTo("Pago confirmado");
        assertThat(data.path("message").asText()).isEqualTo("Hemos recibido el pago");
        assertThat(data.path("channelId").asText()).isEqualTo("default");
        // data.body es una CADENA con el JSON de los datos del toque (FCM exige valores string).
        assertThat(data.path("body").isTextual()).isTrue();
        assertThat(data.path("body").asText()).contains("\"target\":\"ORDER\"").contains("\"orderId\":\"o1\"")
                .contains("\"avisoId\":\"a1\"").contains("\"eventType\":\"ORDER_PAID\"");
        data.forEach(v -> assertThat(v.isTextual()).isTrue());
        assertThat(message.path("android").path("priority").asText()).isEqualTo("HIGH");
    }

    @Test
    @DisplayName("repartePorDispositivos devuelve cuántos aceptó Firebase")
    void returnsTheAcceptedOnes() {
        answerError("malo", 500, "{}");

        int aceptados = sender.splitByDevices(List.of(dispositivo("bueno"), dispositivo("malo")), "t", "c",
                Map.of());

        assertThat(aceptados).isEqualTo(1);
    }

    @Test
    @DisplayName("UNREGISTERED: el testigo se borra de user_device")
    void unregisteredTokenIsDeleted() {
        answerError("muerto", 404,
                """
                        {"error":{"code":404,"message":"Requested entity was not found.","status":"NOT_FOUND",
                         "details":[{"@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode":"UNREGISTERED"}]}}""");

        int aceptados = sender.splitByDevices(List.of(dispositivo("muerto"), dispositivo("vivo")), "t", "c",
                Map.of());

        verify(devices).retiraToken("muerto");
        verify(devices, never()).retiraToken("vivo");
        assertThat(aceptados).isEqualTo(1);
    }

    @Test
    @DisplayName("INVALID_ARGUMENT sobre el testigo: se borra")
    void invalidTokenIsDeleted() {
        answerError("basura", 400, """
                {"error":{"code":400,"message":"The registration token is not a valid FCM registration token",
                 "status":"INVALID_ARGUMENT"}}""");
        answerError("basura2", 400, """
                {"error":{"code":400,"message":"Invalid value","status":"INVALID_ARGUMENT",
                 "details":[{"@type":"type.googleapis.com/google.rpc.BadRequest",
                 "fieldViolations":[{"field":"message.token","description":"bad"}]}]}}""");

        sender.splitByDevices(List.of(dispositivo("basura"), dispositivo("basura2")), "t", "c", Map.of());

        verify(devices).retiraToken("basura");
        verify(devices).retiraToken("basura2");
    }

    /** Si lo inválido es el MENSAJE, borrar el dispositivo no lo arregla y se perdería a un usuario bueno. */
    @Test
    @DisplayName("INVALID_ARGUMENT sobre otra cosa que el testigo: NO se borra")
    void invalidMessageArgumentDoesNotDelete() {
        answerError("tok", 400, """
                {"error":{"code":400,"message":"Invalid JSON payload received","status":"INVALID_ARGUMENT",
                 "details":[{"fieldViolations":[{"field":"message.data","description":"bad"}]}]}}""");

        sender.splitByDevices(List.of(dispositivo("tok")), "t", "c", Map.of());

        verify(devices, never()).retiraToken("tok");
    }

    @Test
    @DisplayName("un 5xx de Firebase no se propaga ni borra el dispositivo")
    void serverErrorDoesNotPropagateOrDelete() {
        answerError("tok", 503, "{\"error\":{\"status\":\"UNAVAILABLE\",\"message\":\"down\"}}");
        when(devices.ofUser(USER)).thenReturn(List.of(dispositivo("tok")));

        assertThatCode(() -> sender.reparte(USER, "t", "c", Map.of())).doesNotThrowAnyException();

        verify(devices, never()).retiraToken("tok");
    }

    @Test
    @DisplayName("un cuerpo de error que no es JSON tampoco tumba nada")
    void errorWithoutJsonDoesNotBreak() {
        answerError("tok", 502, "<html>bad gateway</html>");

        assertThatCode(() -> sender.splitByDevices(List.of(dispositivo("tok")), "t", "c", Map.of()))
                .doesNotThrowAnyException();
        verify(devices, never()).retiraToken("tok");
    }

    @Test
    @DisplayName("si no se consigue el token de acceso no se envía nada y no se propaga")
    void withoutAccessTokenItIsNotSent() {
        FcmPushSender noToken = new FcmPushSender(WebClient.builder(), devices, () -> {
            throw new IllegalStateException("oauth caido");
        }, "p", "http://127.0.0.1:" + server.getAddress().getPort());

        int n = noToken.splitByDevices(List.of(dispositivo("tok")), "t", "c", Map.of());

        assertThat(n).isZero();
        assertThat(requests).isEmpty();
    }

    @Test
    @DisplayName("sin credencial el push queda desactivado, sin lanzar y sin llamar a nadie")
    void withoutCredentialDisabled() {
        FcmPushSender noCredential = new FcmPushSender(WebClient.builder(), devices, true, "nx036-fc8b0", "",
                "http://127.0.0.1:" + server.getAddress().getPort());

        assertThat(noCredential.isActive()).isFalse();
        noCredential.reparte(USER, "t", "c", Map.of());
        assertThat(noCredential.splitByDevices(List.of(dispositivo("tok")), "t", "c", Map.of())).isZero();
        assertThat(requests).isEmpty();
        verify(devices, never()).ofUser(USER);
    }

    @Test
    @DisplayName("una credencial que no es un JSON de cuenta de servicio no tumba el arranque")
    void invalidCredentialDisabled() {
        FcmPushSender bad = new FcmPushSender(WebClient.builder(), devices, true, "nx036-fc8b0", "esto no es json",
                "http://127.0.0.1:1");

        assertThat(bad.isActive()).isFalse();
    }

    @Test
    @DisplayName("sin proyecto, o con nexadrop.push.enabled=false, queda desactivado")
    void withoutProjectOrSwitchedOffDisabled() {
        assertThat(new FcmPushSender(WebClient.builder(), devices, true, "", "{}", "http://x").isActive()).isFalse();
        assertThat(new FcmPushSender(WebClient.builder(), devices, false, "p", "{}", "http://x").isActive()).isFalse();
    }

    @Test
    @DisplayName("sin dispositivos no se llama a Firebase")
    void withoutDevicesDoesNothing() {
        when(devices.ofUser(USER)).thenReturn(List.of());

        sender.reparte(USER, "t", "c", Map.of());

        assertThat(requests).isEmpty();
        assertThat(sender.splitByDevices(List.of(), "t", "c", Map.of())).isZero();
        assertThat(sender.splitByDevices(null, "t", "c", Map.of())).isZero();
    }
}
