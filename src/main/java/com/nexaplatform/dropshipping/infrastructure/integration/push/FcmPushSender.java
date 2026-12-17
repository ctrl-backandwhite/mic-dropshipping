package com.nexaplatform.dropshipping.infrastructure.integration.push;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import com.nexaplatform.dropshipping.domain.model.UserDevice;
import com.nexaplatform.dropshipping.domain.repository.UserDeviceRepository;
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
    private static final Duration TIEMPO_MAXIMO = Duration.ofSeconds(10);
    private static final String INVALIDO = "INVALID_ARGUMENT";
    private static final String NO_REGISTRADO = "UNREGISTERED";

    private final WebClient.Builder webClientBuilder;
    private final UserDeviceRepository devices;
    private final String projectId;
    private final String baseUrl;
    /** {@code null} si el envío está apagado o no hay credencial. */
    private final Supplier<String> tokenDeAcceso;

    @Autowired
    public FcmPushSender(WebClient.Builder webClientBuilder, UserDeviceRepository devices,
            @Value("${nexadrop.push.enabled:false}") boolean enabled,
            @Value("${nexadrop.push.fcm.project-id:}") String projectId,
            @Value("${nexadrop.push.fcm.credentials:}") String credenciales,
            @Value("${nexadrop.push.fcm.base-url:" + ENLACE_FCM + "}") String baseUrl) {
        this(webClientBuilder, devices, enabled ? proveedorDeToken(projectId, credenciales) : null, projectId, baseUrl);
    }

    /** Para pruebas: el proveedor del token de acceso se inyecta, sin cuenta de servicio real. */
    FcmPushSender(WebClient.Builder webClientBuilder, UserDeviceRepository devices, Supplier<String> tokenDeAcceso,
            String projectId, String baseUrl) {
        this.webClientBuilder = webClientBuilder;
        this.devices = devices;
        this.tokenDeAcceso = tokenDeAcceso;
        this.projectId = projectId;
        this.baseUrl = baseUrl;
    }

    /**
     * El proveedor de tokens OAuth2, o {@code null} —con un aviso— si falta el proyecto o la credencial no es
     * válida. No lanza: un push mal configurado no puede impedir que la tienda arranque.
     */
    private static Supplier<String> proveedorDeToken(String projectId, String credenciales) {
        if (projectId == null || projectId.isBlank()) {
            log.warn("Push desactivado: falta nexadrop.push.fcm.project-id");
            return null;
        }
        if (credenciales == null || credenciales.isBlank()) {
            log.warn("Push desactivado: falta la credencial de Firebase (NEXADROP_FCM_CREDENTIALS)");
            return null;
        }
        try {
            GoogleCredentials cuenta = GoogleCredentials
                    .fromStream(new ByteArrayInputStream(credenciales.getBytes(StandardCharsets.UTF_8)))
                    .createScoped(List.of(AMBITO));
            return () -> {
                try {
                    cuenta.refreshIfExpired();
                    return cuenta.getAccessToken().getTokenValue();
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
    public boolean activo() {
        return tokenDeAcceso != null;
    }

    /** Manda el aviso a todos los dispositivos del usuario. Sin dispositivos o con el envío apagado no hace nada. */
    public void reparte(UUID userId, String titulo, String cuerpo, Map<String, Object> datos) {
        if (!activo()) {
            log.debug("Avisos push desactivados; no se reparte a {}", userId);
            return;
        }
        repartePorDispositivos(devices.deUsuario(userId), titulo, cuerpo, datos);
    }

    /**
     * Manda el aviso a esos dispositivos. Devuelve cuántos ha ACEPTADO Firebase (0 con el envío apagado).
     */
    public int repartePorDispositivos(List<UserDevice> destinos, String titulo, String cuerpo,
            Map<String, Object> datos) {
        if (!activo() || destinos == null || destinos.isEmpty()) {
            return 0;
        }
        String token;
        try {
            token = tokenDeAcceso.get();
        } catch (RuntimeException e) {
            log.warn("No se han podido repartir {} avisos push: {}", destinos.size(), e.getMessage());
            return 0;
        }
        String cuerpoJson = jsonDeLosDatos(datos);
        int aceptados = 0;
        for (UserDevice destino : destinos) {
            if (envia(destino, token, titulo, cuerpo, cuerpoJson)) {
                aceptados++;
            }
        }
        return aceptados;
    }

    private boolean envia(UserDevice destino, String token, String titulo, String cuerpo, String cuerpoJson) {
        try {
            webClientBuilder.build().post().uri(baseUrl + "/v1/projects/" + projectId + "/messages:send")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .bodyValue(mensaje(destino.getPushToken(), titulo, cuerpo, cuerpoJson)).retrieve()
                    .toBodilessEntity().timeout(TIEMPO_MAXIMO).block();
            return true;
        } catch (WebClientResponseException e) {
            if (testigoMuerto(e)) {
                devices.retiraToken(destino.getPushToken());
            } else {
                log.warn("Firebase rechazó un aviso push ({}): {}", e.getStatusCode().value(), resumen(e));
            }
            return false;
        } catch (RuntimeException e) {
            // Un aviso que no sale no puede tumbar lo que lo provocó: el mensaje ya está en el buzón.
            log.warn("No se ha podido repartir un aviso push: {}", e.getMessage());
            return false;
        }
    }

    /** El cuerpo exacto que se manda a FCM (público para que la prueba fije el contrato con la app). */
    static Map<String, Object> mensaje(String testigo, String titulo, String cuerpo, String cuerpoJson) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("title", titulo == null ? "" : titulo);
        data.put("message", cuerpo == null ? "" : cuerpo);
        data.put("body", cuerpoJson);
        data.put("channelId", CANAL);
        Map<String, Object> mensaje = new LinkedHashMap<>();
        mensaje.put("token", testigo);
        mensaje.put("data", data);
        mensaje.put("android", Map.of("priority", "HIGH"));
        return Map.of("message", mensaje);
    }

    private static String jsonDeLosDatos(Map<String, Object> datos) {
        Map<String, Object> d = datos == null ? Map.of() : datos;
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
    private static boolean testigoMuerto(WebClientResponseException e) {
        JsonNode error = errorDe(e);
        if (error == null) {
            return false;
        }
        for (JsonNode detalle : error.path("details")) {
            if (NO_REGISTRADO.equals(detalle.path("errorCode").asText())) {
                return true;
            }
        }
        String estado = error.path("status").asText();
        if (NO_REGISTRADO.equals(estado)) {
            return true;
        }
        if (!INVALIDO.equals(estado)) {
            return false;
        }
        for (JsonNode detalle : error.path("details")) {
            for (JsonNode violacion : detalle.path("fieldViolations")) {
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

    private static String resumen(WebClientResponseException e) {
        JsonNode error = errorDe(e);
        return error == null ? "sin detalle" : error.path("status").asText() + " " + error.path("message").asText();
    }
}
