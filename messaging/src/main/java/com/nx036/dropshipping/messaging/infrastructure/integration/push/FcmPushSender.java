package com.nx036.dropshipping.messaging.infrastructure.integration.push;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import com.nx036.dropshipping.identity.domain.model.UserDevice;
import com.nx036.dropshipping.identity.domain.repository.UserDeviceRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Reparte un aviso a los dispositivos de una persona DIRECTAMENTE por Firebase Cloud Messaging (HTTP v1).
 *
 * <p><b>Forma del mensaje</b> (la app usa la librería local {@code expo-notifications}, no el servicio de
 * Expo; para que la pinte y entregue el toque con su {@code data} el mensaje sigue el formato que Expo documenta
 * para enviar por FCM sin su servicio): mensaje {@code data}-only, SIN bloque {@code notification}, con
 * {@code data.title}, {@code data.message} (el texto), {@code data.body} (el JSON, como cadena, de los datos del
 * toque) y {@code data.channelId=default}; y {@code android.priority=HIGH} para que despierte el teléfono. FCM
 * exige que todos los valores de {@code data} sean cadenas.
 *
 * <p>Un mensaje por testigo (la API v1 no admite lotes). OAuth2 con la cuenta de servicio de Firebase mediante
 * {@code google-auth-library-oauth2-http}, que cachea y renueva el token de acceso.
 *
 * <p><b>Nunca tumba lo que lo llamó</b> y <b>nunca tumba el arranque</b>: sin credencial el envío queda
 * desactivado con un aviso en el registro. El buzón dentro de la aplicación es la fuente de verdad; el push es
 * el toque en el hombro.
 */
@Slf4j
@Service
public class FcmPushSender {

    static final String ENLACE_FCM = "https://fcm.googleapis.com";
    static final String AMBITO = "https://www.googleapis.com/auth/firebase.messaging";
    static final String CANAL = "default";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration MAX_TIME = Duration.ofSeconds(10);
    private static final String INVALIDO = "INVALID_ARGUMENT";
    private static final String NO_REGISTRADO = "UNREGISTERED";

    private final WebClient.Builder webClientBuilder;
    private final UserDeviceRepository devices;
    private final String projectId;
    private final String baseUrl;
    /** {@code null} si el envío está apagado o no hay credencial. */
    private final Supplier<String> accessToken;

    @Autowired
    public FcmPushSender(WebClient.Builder webClientBuilder, UserDeviceRepository devices,
            @Value("${nexadrop.push.enabled:false}") boolean enabled,
            @Value("${nexadrop.push.fcm.project-id:}") String projectId,
            @Value("${nexadrop.push.fcm.credentials:}") String credenciales,
            @Value("${nexadrop.push.fcm.base-url:" + ENLACE_FCM + "}") String baseUrl) {
        this(webClientBuilder, devices, enabled ? tokenProvider(projectId, credenciales) : null, projectId, baseUrl);
    }

    /** Para pruebas: el proveedor del token de acceso se inyecta, sin cuenta de servicio real. */
    FcmPushSender(WebClient.Builder webClientBuilder, UserDeviceRepository devices, Supplier<String> accessToken,
            String projectId, String baseUrl) {
        this.webClientBuilder = webClientBuilder;
        this.devices = devices;
        this.accessToken = accessToken;
        this.projectId = projectId;
        this.baseUrl = baseUrl;
    }

    /**
     * El proveedor de tokens OAuth2, o {@code null} —con un aviso— si falta el proyecto o la credencial no es
     * válida. No lanza: un push mal configurado no puede impedir que la tienda arranque.
     */
    private static Supplier<String> tokenProvider(String projectId, String credenciales) {
        if (projectId == null || projectId.isBlank()) {
            log.warn("Push desactivado: falta nexadrop.push.fcm.project-id");
            return null;
        }
        if (credenciales == null || credenciales.isBlank()) {
            log.warn("Push desactivado: falta la credencial de Firebase (NEXADROP_FCM_CREDENTIALS)");
            return null;
        }
        try {
            GoogleCredentials account = GoogleCredentials
                    .fromStream(new ByteArrayInputStream(credenciales.getBytes(StandardCharsets.UTF_8)))
                    .createScoped(List.of(AMBITO));
            return () -> {
                try {
                    account.refreshIfExpired();
                    return account.getAccessToken().getTokenValue();
                } catch (IOException e) {
                    throw new IllegalStateException("No se pudo obtener el token de acceso de Firebase", e);
                }
            };
        } catch (IOException | RuntimeException e) {
            // Sin el detalle de la excepción: puede citar fragmentos de la credencial.
            log.warn("Push desactivado: la credencial de Firebase no es un JSON de cuenta de servicio válido");
            return null;
        }
    }

    /** Si hay con qué enviar. */
    public boolean isActive() {
        return accessToken != null;
    }

    /** Manda el aviso a todos los dispositivos del usuario. Sin dispositivos o con el envío apagado no hace nada. */
    public void reparte(UUID userId, String titulo, String body, Map<String, Object> data) {
        if (!isActive()) {
            log.debug("Avisos push desactivados; no se reparte a {}", userId);
            return;
        }
        splitByDevices(devices.ofUser(userId), titulo, body, data);
    }

    /**
     * Manda el aviso a esos dispositivos. Devuelve cuántos ha ACEPTADO Firebase (0 con el envío apagado).
     */
    public int splitByDevices(List<UserDevice> destinations, String titulo, String body, Map<String, Object> data) {
        if (!isActive() || destinations == null || destinations.isEmpty()) {
            return 0;
        }
        String token;
        try {
            token = accessToken.get();
        } catch (RuntimeException e) {
            log.warn("No se han podido repartir {} avisos push: {}", destinations.size(), e.getMessage());
            return 0;
        }
        String bodyJson = dataJson(data);
        int aceptados = 0;
        for (UserDevice destination : destinations) {
            if (envia(destination, token, titulo, body, bodyJson)) {
                aceptados++;
            }
        }
        return aceptados;
    }

    private boolean envia(UserDevice destination, String token, String titulo, String body, String bodyJson) {
        try {
            webClientBuilder.build().post().uri(baseUrl + "/v1/projects/" + projectId + "/messages:send")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .bodyValue(message(destination.getPushToken(), titulo, body, bodyJson)).retrieve()
                    .toBodilessEntity().timeout(MAX_TIME).block();
            return true;
        } catch (WebClientResponseException e) {
            if (deadToken(e)) {
                devices.retiraToken(destination.getPushToken());
            } else {
                log.warn("Firebase rechazó un aviso push ({}): {}", e.getStatusCode().value(), summary(e));
            }
            return false;
        } catch (RuntimeException e) {
            // Un aviso que no sale no puede tumbar lo que lo provocó: el mensaje ya está en el buzón.
            log.warn("No se ha podido repartir un aviso push: {}", e.getMessage());
            return false;
        }
    }

    /** El cuerpo exacto que se manda a FCM (público para que la prueba fije el contrato con la app). */
    static Map<String, Object> message(String token, String titulo, String body, String bodyJson) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("title", titulo == null ? "" : titulo);
        data.put("message", body == null ? "" : body);
        data.put("body", bodyJson);
        data.put("channelId", CANAL);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("token", token);
        message.put("data", data);
        message.put("android", Map.of("priority", "HIGH"));
        return Map.of("message", message);
    }

    private static String dataJson(Map<String, Object> data) {
        Map<String, Object> d = data == null ? Map.of() : data;
        try {
            return JSON.writeValueAsString(d);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    /**
     * Un testigo muerto se retira en vez de reintentarlo: {@code UNREGISTERED} (app desinstalada o testigo
     * caducado), o {@code INVALID_ARGUMENT} cuando lo inválido ES el testigo —no el resto del mensaje, que no se
     * arregla borrando al dispositivo.
     */
    private static boolean deadToken(WebClientResponseException e) {
        JsonNode error = errorDe(e);
        if (error == null) {
            return false;
        }
        for (JsonNode detail : error.path("details")) {
            if (NO_REGISTRADO.equals(detail.path("errorCode").asText())) {
                return true;
            }
        }
        String status = error.path("status").asText();
        if (NO_REGISTRADO.equals(status)) {
            return true;
        }
        if (!INVALIDO.equals(status)) {
            return false;
        }
        for (JsonNode detail : error.path("details")) {
            for (JsonNode violacion : detail.path("fieldViolations")) {
                if (violacion.path("field").asText().endsWith("token")) {
                    return true;
                }
            }
        }
        return error.path("message").asText().toLowerCase().contains("registration token");
    }

    private static JsonNode errorDe(WebClientResponseException e) {
        try {
            JsonNode error = JSON.readTree(e.getResponseBodyAsString()).path("error");
            return error.isMissingNode() ? null : error;
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static String summary(WebClientResponseException e) {
        JsonNode error = errorDe(e);
        return error == null ? "sin detalle" : error.path("status").asText() + " " + error.path("message").asText();
    }
}
