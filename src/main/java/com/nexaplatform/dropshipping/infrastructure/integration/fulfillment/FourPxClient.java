package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cliente HTTP de bajo nivel para la <b>4PX Open Platform</b> (递四方, open.4px.com), el transportista
 * del canal 联邮通. Aquí vive solo la fontanería: firmar, llamar y desenvolver. El mapeo de negocio
 * (cotizar, crear envío, etiqueta, seguimiento) irá en el servicio de fulfillment.
 *
 * <p><b>Router único.</b> No hay una ruta por operación: todas van al mismo endpoint
 * {@code /router/api/service} y la operación viaja en el parámetro {@code method}. La ruta es parte del
 * contrato y no se configura; lo único que cambia entre entornos es el host
 * ({@code open-test.4px.com} → {@code open.4px.com}).
 *
 * <p><b>Firma.</b> Ninguno de los dos documentos de 4PX dice qué cadena se firma; sale de su SDK Java
 * oficial ({@code com.fpx.api.utils.SignUtil}) y está <b>confirmada contra su servidor</b> el
 * 9-nov-2026. Son los cinco parámetros comunes con su nombre delante y en orden alfabético, sin
 * separadores, seguidos del cuerpo y del secreto:
 *
 * <pre>
 * app_key{appKey}format{format}method{method}timestamp{ms}v{version}{cuerpo}{appSecret}
 * </pre>
 *
 * <p>y la firma es su MD5 en hexadecimal <b>minúscula</b> y <b>UTF-8</b>. {@code access_token} y
 * {@code language} <b>no</b> entran. Detalle y vectores de prueba en {@code docs/cainiao/API-4PX.md}.
 *
 * <p><b>El cuerpo se serializa UNA vez.</b> Se firma la misma cadena que se envía, no un objeto
 * equivalente: cualquier reserialización entre firmar y mandar —otro orden de claves, un espacio, otro
 * escapado— invalida la firma y 4PX responde un error genérico que no dice eso.
 *
 * <p><b>El secreto NO viaja.</b> Su documentación lista {@code secret_key} como parámetro común
 * obligatorio, pero su propio SDK no lo manda nunca y la llamada funciona igual (comprobado). Mandarlo
 * pondría el App Secret en la cadena de consulta de la URL, donde queda en los registros de todos los
 * intermediarios.
 *
 * <p><b>El código HTTP es siempre 200</b>, también cuando la firma es inválida. El estado real está en
 * {@code result}, y por eso {@link #call} devuelve {@link FourPxResponse} y no un {@code JsonNode}
 * crudo. Un código que no sea 2xx aquí significa problema de infraestructura, no rechazo de 4PX.
 */
@Slf4j
@Component
public class FourPxClient {

    /**
     * Ruta del router. Parte del CONTRATO y no un parámetro de despliegue: es idéntica en pruebas y en
     * producción, y lo único configurable es el host.
     */
    private static final String ROUTER_PATH = "/router/api/service"; // NOSONAR java:S1075 — ruta fija del contrato

    /** Único formato que admite su API. Entra en la firma, así que es constante y no configuración. */
    private static final String FORMAT = "json";

    /** Espera por defecto: crear envío, etiqueta, seguimiento. Operaciones no interactivas. */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Value("${nexadrop.fourpx.base-url:https://open-test.4px.com}")
    private String baseUrl;
    /** AppKey de la aplicación. */
    @Value("${nexadrop.fourpx.app-key:}")
    private String appKey;
    /** App Secret. Solo por variable de entorno; nunca se loguea y nunca viaja en la petición. */
    @Value("${nexadrop.fourpx.app-secret:}")
    private String appSecret;
    /**
     * Idioma de los mensajes de respuesta ({@code cn} o {@code en}). Traduce el {@code msg} de éxito,
     * pero NO los errores del gateway, que llegan en chino de todas formas: por eso los rechazos se
     * explican en {@link FourPxErrorCode} y no se reenvía su texto.
     */
    @Value("${nexadrop.fourpx.language:en}")
    private String language;

    /** ¿Hay credenciales para llamar? Sin ellas el transportista no se ofrece en el checkout. */
    public boolean hasCredentials() {
        return notBlank(appKey) && notBlank(appSecret);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    // ── Firma ────────────────────────────────────────────────────────────────────────────────────

    /**
     * Cadena a firmar. Los cinco parámetros comunes con su nombre delante y en orden alfabético, sin
     * separadores de ningún tipo, después el cuerpo tal cual y al final el secreto, <b>sin nombre
     * delante</b>.
     */
    static String signatureContent(String appKey, String format, String method, String timestamp, String version,
            String body, String appSecret) {
        return "app_key" + appKey + "format" + format + "method" + method + "timestamp" + timestamp + "v" + version
                + (body == null ? "" : body) + appSecret;
    }

    /** MD5 en hexadecimal minúscula sobre los bytes UTF-8 del contenido. */
    static String md5Hex(String content) {
        try {
            // NOSONAR java:S4790 — MD5 lo impone el contrato de firma de 4PX; no es una elección nuestra.
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            byte[] digest = md5.digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("4PX: no se pudo calcular la firma MD5", e);
        }
    }

    /** Firma de una llamada concreta con las credenciales configuradas. */
    String sign(String method, String version, String timestamp, String body) {
        return md5Hex(signatureContent(appKey, FORMAT, method, timestamp, version, body, appSecret));
    }

    // ── Llamadas ─────────────────────────────────────────────────────────────────────────────────

    /** Llama a una operación del router serializando el objeto de negocio a JSON. */
    public FourPxResponse call(String method, String version, Object payload) {
        return call(method, version, payload, DEFAULT_TIMEOUT);
    }

    /**
     * Llama a una operación del router con un tiempo de espera propio. Existe para el camino crítico —la
     * cotización del checkout—, donde esperar los 30 s por defecto dejaría al comprador mirando un
     * indicador de carga cuando la tarifa guardada puede responder al instante.
     *
     * @throws FulfillmentFailure si 4PX responde {@code result:"0"}, ya clasificado en transitorio o
     *     permanente por {@link FourPxErrorCode}
     */
    public FourPxResponse call(String method, String version, Object payload, Duration timeout) {
        String body = writeJson(payload);
        String timestamp = Long.toString(System.currentTimeMillis());
        String url = baseUrl + ROUTER_PATH + encodeQuery(commonParams(method, version, timestamp, body));
        HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).timeout(timeout)
                .header("Content-Type", "application/json;charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        FourPxResponse response = FourPxResponse.of(readJson(send(request, method)), JSON);
        if (!response.ok()) {
            log.warn("4PX {} rechazado: {}", method, response.errorDetail());
            throw FourPxErrorCode.failure(method, response);
        }
        return response;
    }

    /**
     * Los parámetros comunes que viajan en la URL. {@code secret_key} NO está a propósito: ver el
     * javadoc de la clase. {@code access_token} tampoco, porque es solo para plataformas y proveedores
     * de software, y aquí somos cliente directo de 4PX.
     */
    private Map<String, String> commonParams(String method, String version, String timestamp, String body) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("method", method);
        params.put("app_key", appKey);
        params.put("v", version);
        params.put("timestamp", timestamp);
        params.put("format", FORMAT);
        params.put("sign", sign(method, version, timestamp, body));
        params.put("language", language);
        return params;
    }

    /**
     * Ejecuta la petición y devuelve el cuerpo. Un código que no sea 2xx es problema de infraestructura
     * —un intermediario, su gateway caído—, porque los rechazos de 4PX llegan con 200 y
     * {@code result:"0"}.
     */
    private String send(HttpRequest request, String method) {
        try {
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException(
                        "4PX HTTP " + response.statusCode() + " en " + method + ": " + response.body());
            }
            return response.body();
        } catch (IOException e) {
            throw new IllegalStateException("4PX: fallo de red llamando a " + method, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("4PX: llamada interrumpida en " + method, e);
        }
    }

    private JsonNode readJson(String body) {
        try {
            return JSON.readTree(body);
        } catch (IOException e) {
            throw new IllegalStateException("4PX: respuesta no es JSON válido: " + body, e);
        }
    }

    private String writeJson(Object payload) {
        if (payload instanceof String texto) {
            return texto;
        }
        try {
            return JSON.writeValueAsString(payload);
        } catch (IOException e) {
            throw new IllegalStateException("4PX: no se pudo serializar el payload", e);
        }
    }

    static String encodeQuery(Map<String, String> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : query.entrySet()) {
            if (entry.getValue() == null || entry.getValue().isBlank()) {
                continue;
            }
            sb.append(sb.isEmpty() ? '?' : '&').append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=').append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }
}
