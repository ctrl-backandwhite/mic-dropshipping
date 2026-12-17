package com.nexaplatform.dropshipping.infrastructure.integration.push;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.domain.model.UserDevice;
import com.nexaplatform.dropshipping.domain.repository.UserDeviceRepository;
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
    private static final UUID USUARIO = UUID.fromString("11111111-1111-1111-1111-111111111111");

    /** Lo que recibió el servidor simulado: ruta, cabecera de autorización y cuerpo, por petición. */
    private record Peticion(String ruta, String autorizacion, JsonNode cuerpo) {
    }

    private HttpServer servidor;
    private final List<Peticion> peticiones = new CopyOnWriteArrayList<>();
    private Function<String, int[]> estadoPorTestigo = t -> new int[]{200};
    private Function<String, String> cuerpoPorTestigo = t -> "{\"name\":\"projects/p/messages/1\"}";
    private UserDeviceRepository devices;
    private FcmPushSender sender;

    @BeforeEach
    void arranca() throws IOException {
        devices = mock(UserDeviceRepository.class);
        servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.createContext("/", exchange -> {
            JsonNode cuerpo = JSON.readTree(exchange.getRequestBody());
            String testigo = cuerpo.path("message").path("token").asText();
            peticiones.add(new Peticion(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"), cuerpo));
            byte[] respuesta = cuerpoPorTestigo.apply(testigo).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(estadoPorTestigo.apply(testigo)[0], respuesta.length);
            exchange.getResponseBody().write(respuesta);
            exchange.close();
        });
        servidor.start();
        sender = new FcmPushSender(WebClient.builder(), devices, () -> "token-de-acceso", "nx036-fc8b0",
                "http://127.0.0.1:" + servidor.getAddress().getPort());
    }

    @AfterEach
    void para() {
        servidor.stop(0);
    }

    private static UserDevice dispositivo(String testigo) {
        return UserDevice.builder().id(UUID.randomUUID()).userId(USUARIO).pushToken(testigo).plataforma("android")
                .build();
    }

    private void respondeError(String testigo, int estado, String cuerpo) {
        Function<String, int[]> anteriorEstado = estadoPorTestigo;
        Function<String, String> anteriorCuerpo = cuerpoPorTestigo;
        estadoPorTestigo = t -> t.equals(testigo) ? new int[]{estado} : anteriorEstado.apply(t);
        cuerpoPorTestigo = t -> t.equals(testigo) ? cuerpo : anteriorCuerpo.apply(t);
    }

    @Test
    @DisplayName("éxito: un mensaje por testigo, data-only con title/message/body/channelId y prioridad alta")
    void exitoConLaFormaDelContrato() {
        when(devices.deUsuario(USUARIO)).thenReturn(List.of(dispositivo("tok-1"), dispositivo("tok-2")));
        Map<String, Object> datos = Map.of("avisoId", "a1", "eventType", "ORDER_PAID", "target", "ORDER", "orderId",
                "o1");

        sender.reparte(USUARIO, "Pago confirmado", "Hemos recibido el pago", datos);

        assertThat(peticiones).hasSize(2);
        Peticion primera = peticiones.stream()
                .filter(p -> "tok-1".equals(p.cuerpo().path("message").path("token").asText())).findFirst()
                .orElseThrow();
        assertThat(primera.ruta()).isEqualTo("/v1/projects/nx036-fc8b0/messages:send");
        assertThat(primera.autorizacion()).isEqualTo("Bearer token-de-acceso");
        JsonNode mensaje = primera.cuerpo().path("message");
        // Data-only: SIN bloque notification (con él Android lo pinta el sistema y no expo-notifications).
        assertThat(mensaje.has("notification")).isFalse();
        JsonNode data = mensaje.path("data");
        assertThat(data.path("title").asText()).isEqualTo("Pago confirmado");
        assertThat(data.path("message").asText()).isEqualTo("Hemos recibido el pago");
        assertThat(data.path("channelId").asText()).isEqualTo("default");
        // data.body es una CADENA con el JSON de los datos del toque (FCM exige valores string).
        assertThat(data.path("body").isTextual()).isTrue();
        assertThat(data.path("body").asText()).contains("\"target\":\"ORDER\"").contains("\"orderId\":\"o1\"")
                .contains("\"avisoId\":\"a1\"").contains("\"eventType\":\"ORDER_PAID\"");
        data.forEach(v -> assertThat(v.isTextual()).isTrue());
        assertThat(mensaje.path("android").path("priority").asText()).isEqualTo("HIGH");
    }

    @Test
    @DisplayName("repartePorDispositivos devuelve cuántos aceptó Firebase")
    void devuelveLosAceptados() {
        respondeError("malo", 500, "{}");

        int aceptados = sender.repartePorDispositivos(List.of(dispositivo("bueno"), dispositivo("malo")), "t", "c",
                Map.of());

        assertThat(aceptados).isEqualTo(1);
    }

    @Test
    @DisplayName("UNREGISTERED: el testigo se borra de user_device")
    void testigoNoRegistradoSeBorra() {
        respondeError("muerto", 404,
                """
                        {"error":{"code":404,"message":"Requested entity was not found.","status":"NOT_FOUND",
                         "details":[{"@type":"type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode":"UNREGISTERED"}]}}""");

        int aceptados = sender.repartePorDispositivos(List.of(dispositivo("muerto"), dispositivo("vivo")), "t", "c",
                Map.of());

        verify(devices).retiraToken("muerto");
        verify(devices, never()).retiraToken("vivo");
        assertThat(aceptados).isEqualTo(1);
    }

    @Test
    @DisplayName("INVALID_ARGUMENT sobre el testigo: se borra")
    void testigoInvalidoSeBorra() {
        respondeError("basura", 400, """
                {"error":{"code":400,"message":"The registration token is not a valid FCM registration token",
                 "status":"INVALID_ARGUMENT"}}""");
        respondeError("basura2", 400, """
                {"error":{"code":400,"message":"Invalid value","status":"INVALID_ARGUMENT",
                 "details":[{"@type":"type.googleapis.com/google.rpc.BadRequest",
                 "fieldViolations":[{"field":"message.token","description":"bad"}]}]}}""");

        sender.repartePorDispositivos(List.of(dispositivo("basura"), dispositivo("basura2")), "t", "c", Map.of());

        verify(devices).retiraToken("basura");
        verify(devices).retiraToken("basura2");
    }

    /** Si lo inválido es el MENSAJE, borrar el dispositivo no lo arregla y se perdería a un usuario bueno. */
    @Test
    @DisplayName("INVALID_ARGUMENT sobre otra cosa que el testigo: NO se borra")
    void argumentoInvalidoDelMensajeNoBorra() {
        respondeError("tok", 400, """
                {"error":{"code":400,"message":"Invalid JSON payload received","status":"INVALID_ARGUMENT",
                 "details":[{"fieldViolations":[{"field":"message.data","description":"bad"}]}]}}""");

        sender.repartePorDispositivos(List.of(dispositivo("tok")), "t", "c", Map.of());

        verify(devices, never()).retiraToken("tok");
    }

    @Test
    @DisplayName("un 5xx de Firebase no se propaga ni borra el dispositivo")
    void errorDelServidorNoPropagaNiBorra() {
        respondeError("tok", 503, "{\"error\":{\"status\":\"UNAVAILABLE\",\"message\":\"down\"}}");
        when(devices.deUsuario(USUARIO)).thenReturn(List.of(dispositivo("tok")));

        assertThatCode(() -> sender.reparte(USUARIO, "t", "c", Map.of())).doesNotThrowAnyException();

        verify(devices, never()).retiraToken("tok");
    }

    @Test
    @DisplayName("un cuerpo de error que no es JSON tampoco tumba nada")
    void errorSinJsonNoTumba() {
        respondeError("tok", 502, "<html>bad gateway</html>");

        assertThatCode(() -> sender.repartePorDispositivos(List.of(dispositivo("tok")), "t", "c", Map.of()))
                .doesNotThrowAnyException();
        verify(devices, never()).retiraToken("tok");
    }

    @Test
    @DisplayName("si no se consigue el token de acceso no se envía nada y no se propaga")
    void sinTokenDeAccesoNoSeEnvia() {
        FcmPushSender sinToken = new FcmPushSender(WebClient.builder(), devices, () -> {
            throw new IllegalStateException("oauth caido");
        }, "p", "http://127.0.0.1:" + servidor.getAddress().getPort());

        int n = sinToken.repartePorDispositivos(List.of(dispositivo("tok")), "t", "c", Map.of());

        assertThat(n).isZero();
        assertThat(peticiones).isEmpty();
    }

    @Test
    @DisplayName("sin credencial el push queda desactivado, sin lanzar y sin llamar a nadie")
    void sinCredencialDesactivado() {
        FcmPushSender sinCredencial = new FcmPushSender(WebClient.builder(), devices, true, "nx036-fc8b0", "",
                "http://127.0.0.1:" + servidor.getAddress().getPort());

        assertThat(sinCredencial.activo()).isFalse();
        sinCredencial.reparte(USUARIO, "t", "c", Map.of());
        assertThat(sinCredencial.repartePorDispositivos(List.of(dispositivo("tok")), "t", "c", Map.of())).isZero();
        assertThat(peticiones).isEmpty();
        verify(devices, never()).deUsuario(USUARIO);
    }

    @Test
    @DisplayName("una credencial que no es un JSON de cuenta de servicio no tumba el arranque")
    void credencialInvalidaDesactivado() {
        FcmPushSender malo = new FcmPushSender(WebClient.builder(), devices, true, "nx036-fc8b0", "esto no es json",
                "http://127.0.0.1:1");

        assertThat(malo.activo()).isFalse();
    }

    @Test
    @DisplayName("sin proyecto, o con nexadrop.push.enabled=false, queda desactivado")
    void sinProyectoOApagadoDesactivado() {
        assertThat(new FcmPushSender(WebClient.builder(), devices, true, "", "{}", "http://x").activo()).isFalse();
        assertThat(new FcmPushSender(WebClient.builder(), devices, false, "p", "{}", "http://x").activo()).isFalse();
    }

    @Test
    @DisplayName("sin dispositivos no se llama a Firebase")
    void sinDispositivosNoHaceNada() {
        when(devices.deUsuario(USUARIO)).thenReturn(List.of());

        sender.reparte(USUARIO, "t", "c", Map.of());

        assertThat(peticiones).isEmpty();
        assertThat(sender.repartePorDispositivos(List.of(), "t", "c", Map.of())).isZero();
        assertThat(sender.repartePorDispositivos(null, "t", "c", Map.of())).isZero();
    }
}
