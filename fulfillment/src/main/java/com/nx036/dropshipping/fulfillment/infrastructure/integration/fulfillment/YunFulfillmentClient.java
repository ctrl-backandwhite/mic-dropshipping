package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.domain.enums.WarehouseStatus;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/**
 * Cliente SOAP del OMS de Yunfulfillment (集运业务接口): el almacén de YunExpress en Dongguan.
 *
 * <p>Un solo endpoint, {@code POST {base}/default/svc/web-service}, con un sobre {@code callService} que
 * lleva {@code paramsJson} (JSON escapado como texto XML), {@code appToken}, {@code appKey} y el nombre
 * del {@code service}. La respuesta trae un {@code <response>} con otro JSON cuyo {@code ask} es
 * {@code Success} o {@code Failure}; en el segundo caso el motivo va en {@code Error.errMessage}.
 *
 * <p>Las credenciales no se escriben ni en el log ni en los mensajes de error. Documentación:
 * {@code docs/yunexpress/yunfulfillment-2026-12-03/api-consolidacion.txt}.
 */
@Slf4j
@Component
public class YunFulfillmentClient {

    private static final String SERVICE_PATH = "/default/svc/web-service"; // NOSONAR java:S1075 — ruta fija del contrato
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter OMS_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** El OMS está en China: sus fechas son de allí. Si fuera UTC, la ventana solo sale más ancha. */
    private static final ZoneId OMS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 5;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();

    @Value("${nexadrop.yunfulfillment.base-url:}")
    private String baseUrl;
    @Value("${nexadrop.yunfulfillment.app-token:}")
    private String appToken;
    @Value("${nexadrop.yunfulfillment.app-key:}")
    private String appKey;

    /** Lo que se manda para crear la orden de consolidación o reempaquetado. */
    public record CreateRequest(String warehouseCode, String serviceTypeName, List<String> domesticNumbers,
            List<String> trackingNumbers, String comment, boolean verify) {
    }

    /**
     * La respuesta de negocio del almacén. {@code success} es {@code ask == "Success"}; en un
     * {@code Failure} vienen {@code errCode} y {@code errMessage}.
     */
    public record Outcome(boolean success, String orderCode, String message, String errCode, String errMessage) {

        /** El motivo en una sola frase, para guardarlo y enseñárselo al admin. */
        public String reason() {
            String detail = errMessage != null && !errMessage.isBlank() ? errMessage : message;
            String prefix = errCode != null && !errCode.isBlank() ? "[" + errCode + "] " : "";
            return prefix + (detail == null || detail.isBlank()
                    ? FulfillmentMessage.WAREHOUSE_FAILURE_NO_REASON.of(LocaleHolder.get())
                    : detail);
        }
    }

    /** Una orden que el almacén ya tiene (getConsolidationOrderList). */
    public record RemoteOrder(String orderCode, String serviceTypeName, String orderStatus,
            List<String> domesticNumbers, List<String> trackingNumbers) {

        /** Estado 4 = 废弃 (descartada): no cuenta como orden viva. */
        public boolean discarded() {
            return "4".equals(orderStatus);
        }
    }

    public boolean hasCredentials() {
        return notBlank(baseUrl) && notBlank(appToken) && notBlank(appKey);
    }

    /**
     * Crea la orden. Un {@code Failure} del almacén NO es una excepción: se devuelve en el
     * {@link Outcome} para que el llamante guarde el motivo. Solo el fallo de transporte lanza
     * {@link YunFulfillmentException}.
     */
    public Outcome createConsolidationOrder(CreateRequest req) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("warehouse_code", req.warehouseCode());
        params.put("service_type_name", req.serviceTypeName());
        params.put("domestic_number", String.join(",", req.domesticNumbers()));
        params.put("tracking_number", String.join(",", req.trackingNumbers()));
        if (notBlank(req.comment())) {
            params.put("comment", req.comment());
        }
        params.put("verify", req.verify() ? "1" : "0");
        JsonNode response = call("createConsolidationOrder", params);
        return parseOutcome(response);
    }

    /**
     * Anula una orden ya creada ({@code cancelConsolidationOrder}). Como en la creación, un Failure del
     * almacén (por ejemplo, orden ya procesada) vuelve en el {@link Outcome}, no como excepción.
     */
    public Outcome cancelConsolidationOrder(String orderCode, String reason) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("order_code", orderCode);
        params.put("reason", reason);
        return parseOutcome(call("cancelConsolidationOrder", params));
    }

    /**
     * Las órdenes creadas desde {@code since}, para averiguar si una creación dudosa llegó a existir.
     * Se pagina hasta {@value #MAX_PAGES} páginas de {@value #PAGE_SIZE}; el almacén no filtra por YT.
     */
    public List<RemoteOrder> listOrdersCreatedSince(Instant since) {
        List<RemoteOrder> out = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("pageSize", String.valueOf(PAGE_SIZE));
            params.put("page", page);
            params.put("create_date_from", OMS_DATE.format(since.atZone(OMS_ZONE)));
            JsonNode response = call("getConsolidationOrderList", params);
            Outcome outcome = parseOutcome(response);
            if (!outcome.success()) {
                throw new YunFulfillmentException(FulfillmentMessage.WAREHOUSE_REJECTED.of(LocaleHolder.get(),
                        "getConsolidationOrderList", outcome.reason()), false, null);
            }
            JsonNode data = response.path("data");
            if (data.isArray()) {
                for (JsonNode n : data) {
                    out.add(new RemoteOrder(n.path("order_code").asText(null), n.path("service_type_name").asText(null),
                            n.path("order_status").asText(null), splitCsv(n.path("domestic_number").asText("")),
                            splitCsv(n.path("tracking_number").asText(""))));
                }
            }
            if (!"true".equalsIgnoreCase(response.path("nextPage").asText("false"))) {
                break;
            }
        }
        return out;
    }

    /**
     * Lo que el almacén dice hoy de una orden ({@code getConsolidationOrderByCode}), solo lectura. Yunfulfillment
     * no tiene webhook: hay que preguntar. Cualquier cosa que impida leer el estado (SOAP Fault, HTTP 5xx, corte,
     * tiempo agotado o un {@code Failure}) sale como {@link WarehouseUnreachableException}, que el seguimiento tolera.
     */
    public WarehouseOrderStatus queryOrder(String orderCode) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("order_code", orderCode);
        JsonNode response;
        try {
            response = call("getConsolidationOrderByCode", params);
        } catch (YunFulfillmentException e) {
            throw new WarehouseUnreachableException(e.getMessage(), e);
        }
        Outcome outcome = parseOutcome(response);
        if (!outcome.success()) {
            throw new WarehouseUnreachableException(FulfillmentMessage.WAREHOUSE_REJECTED.of(LocaleHolder.get(),
                    "getConsolidationOrderByCode", outcome.reason()), null);
        }
        return parseStatus(response.path("data"));
    }

    /** Interpreta el {@code data} de getConsolidationOrderByCode. */
    static WarehouseOrderStatus parseStatus(JsonNode data) {
        String code = data.path("order_status").asText(null);
        Map<String, Instant> arrivals = new LinkedHashMap<>();
        for (JsonNode a : data.path("arrival_details")) {
            String domestic = a.path("domestic_number").asText("").trim();
            if (!domestic.isEmpty()) {
                arrivals.put(domestic, parseOmsDate(a.path("arrival_time").asText(null)));
            }
        }
        List<String> incidents = new ArrayList<>();
        for (JsonNode x : data.path("exceptions")) {
            String type = x.path("exception_type").asText("").trim();
            String info = x.path("exception_info").asText("").trim();
            String text = type.isEmpty() ? info : info.isEmpty() ? type : type + ": " + info;
            if (!text.isEmpty()) {
                incidents.add(text);
            }
        }
        long cents = 0;
        for (JsonNode f : data.path("fee_details")) {
            String currency = f.path("currency_code").asText("");
            // La documentación del OMS escribe «RMB» en sus ejemplos; el yuan es el mismo.
            if (("CNY".equalsIgnoreCase(currency) || "RMB".equalsIgnoreCase(currency))
                    && !f.path("fee").asText("").isBlank()) {
                try {
                    cents += new BigDecimal(f.path("fee").asText().trim()).movePointRight(2)
                            .setScale(0, RoundingMode.HALF_UP).longValue();
                } catch (NumberFormatException e) {
                    log.warn("Yunfulfillment: tarifa ilegible en el estado de la orden: {}", f.path("fee").asText());
                }
            }
        }
        return new WarehouseOrderStatus(WarehouseStatus.deCodigo(code).orElse(null), code, arrivals,
                parseOmsDate(data.path("date_packed").asText(null)),
                parseOmsDate(data.path("date_outbound").asText(null)), incidents, cents);
    }

    /** Fecha del OMS (hora de China); vacía, nula o «0000-00-00 00:00:00» = todavía no ha pasado. */
    private static Instant parseOmsDate(String text) {
        if (text == null || text.isBlank() || text.startsWith("0000")) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim(), OMS_DATE).atZone(OMS_ZONE).toInstant();
        } catch (DateTimeParseException e) {
            log.warn("Yunfulfillment: fecha ilegible del almacén: {}", text);
            return null;
        }
    }

    /** Interpreta el JSON de {@code <response>}: {@code ask}, {@code order_code}, {@code Error}. */
    static Outcome parseOutcome(JsonNode response) {
        boolean success = "Success".equalsIgnoreCase(response.path("ask").asText(""));
        JsonNode error = response.path("Error");
        return new Outcome(success, response.path("order_code").asText(null), response.path("message").asText(null),
                error.path("errCode").asText(null), error.path("errMessage").asText(null));
    }

    /** El sobre SOAP, con todo lo que va dentro como texto XML escapado. */
    static String buildEnvelope(String service, String paramsJson, String token, String key) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " xmlns:ns1=\"http://www.example.org/Ec/\"><SOAP-ENV:Body><ns1:callService>" + "<paramsJson>"
                + escapeXml(paramsJson) + "</paramsJson><appToken>" + escapeXml(token) + "</appToken><appKey>"
                + escapeXml(key) + "</appKey><service>" + escapeXml(service) + "</service>"
                + "</ns1:callService></SOAP-ENV:Body></SOAP-ENV:Envelope>";
    }

    /**
     * Saca el JSON del elemento {@code <response>} de la respuesta SOAP. El parser XML ya deshace el
     * escapado, así que el texto que queda es JSON puro. Sin DOCTYPE ni entidades externas: la respuesta
     * viene de fuera.
     */
    static JsonNode extractResponse(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            NodeList nodes = doc.getElementsByTagName("response");
            if (nodes.getLength() == 0) {
                throw new YunFulfillmentException(FulfillmentMessage.WAREHOUSE_REPLY_INCOMPLETE.of(LocaleHolder.get()),
                        true, null);
            }
            return JSON.readTree(nodes.item(0).getTextContent());
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new YunFulfillmentException(
                    FulfillmentMessage.WAREHOUSE_REPLY_UNREADABLE.of(LocaleHolder.get(), e.getMessage()), true, e);
        }
    }

    /** El {@code faultstring} de un SOAP Fault, o null si el cuerpo no es uno (o no se puede leer). */
    static String extractFault(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            NodeList nodes = doc.getElementsByTagName("faultstring");
            return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().trim();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            return null;
        }
    }

    private JsonNode call(String service, Map<String, Object> params) {
        if (!hasCredentials()) {
            throw new YunFulfillmentException("Yunfulfillment sin configurar (URL, appToken o appKey vacíos)", false,
                    null);
        }
        String paramsJson;
        try {
            paramsJson = JSON.writeValueAsString(params);
        } catch (JsonProcessingException e) {
            throw new YunFulfillmentException(
                    FulfillmentMessage.WAREHOUSE_REQUEST_NOT_BUILT.of(LocaleHolder.get(), e.getMessage()), false, e);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(stripTrailingSlash(baseUrl) + SERVICE_PATH))
                .timeout(READ_TIMEOUT).header("Content-Type", "text/xml; charset=utf-8").POST(HttpRequest.BodyPublishers
                        .ofString(buildEnvelope(service, paramsJson, appToken, appKey), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new YunFulfillmentException(FulfillmentMessage.WAREHOUSE_CALL_STOPPED.of(LocaleHolder.get(), service),
                    true, e);
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw new YunFulfillmentException(FulfillmentMessage.WAREHOUSE_UNREACHABLE.of(LocaleHolder.get(), service),
                    false, e);
        } catch (IOException e) {
            // Tras enviar la petición el almacén pudo procesarla aunque la respuesta no llegara.
            throw new YunFulfillmentException(FulfillmentMessage.WAREHOUSE_CONNECTION_CUT.of(LocaleHolder.get(),
                    service, e.getClass().getSimpleName()), true, e);
        }
        if (response.statusCode() / 100 != 2) {
            String fault = extractFault(response.body());
            throw new YunFulfillmentException(
                    FulfillmentMessage.WAREHOUSE_HTTP_ERROR.of(LocaleHolder.get(), response.statusCode(), service)
                            + (fault == null ? "" : ": " + fault),
                    true, null);
        }
        return extractResponse(response.body());
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'",
                "&apos;");
    }

    private static List<String> splitCsv(String csv) {
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
