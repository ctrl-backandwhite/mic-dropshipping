package com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Respuesta del router de 4PX, ya desenvuelta: {@code result}, {@code msg}, {@code errors[]} y
 * {@code data}.
 *
 * <p>Existe como tipo en vez de devolver el {@code JsonNode} crudo porque el contrato de 4PX tiene dos
 * trampas que, sueltas, se olvidan:
 *
 * <ul>
 *   <li><b>El código HTTP es siempre 200</b>, incluso cuando la firma es inválida. El estado real vive en
 *       {@code result}, así que quien mire el código HTTP no se entera de nada.</li>
 *   <li><b>«No existe» NO es un error: es un éxito con la lista vacía.</b> Consultar un pedido inventado
 *       con {@code ds.xms.order.get} devuelve {@code result:"1"} y {@code data:[]} — medido contra su
 *       servidor el 9-nov-2026, y NO el {@code DS000017} que documentan. Quien compruebe
 *       {@code result} y dé por hecho que hay datos trata un pedido inexistente como correcto. Para eso
 *       está {@link #hasData()}, que es la pregunta que de verdad hay que hacer.</li>
 * </ul>
 *
 * <p>Lo segundo, además, es lo que da la idempotencia: antes de reintentar un {@code order.create} se
 * consulta por {@code ref_no}, y sin datos significa «no existe, créalo».
 */
public record FourPxResponse(boolean ok, String result, String msg, List<FourPxResponse.Error> errors, JsonNode data) {

    /** Un error del sobre. {@code referenceCode} es el número de pedido al que se refiere, si lo hay. */
    public record Error(String code, String msg, String referenceCode) {
    }

    /**
     * Desenvuelve el sobre.
     *
     * <p>{@code data} llega normalizado: en varios ejemplos de su documentación viene como <b>cadena con
     * JSON dentro</b> en vez de como objeto, así que si es texto y se puede parsear, se parsea. Un
     * {@code data} ausente queda como nodo ausente y nunca como {@code null}, para que quien lo recorra no
     * tenga que comprobarlo.
     */
    public static FourPxResponse of(JsonNode envelope, ObjectMapper json) {
        String result = envelope.path("result").asText("");
        boolean ok = "1".equals(result);
        String msg = envelope.path("msg").asText("");
        List<Error> errores = new ArrayList<>();
        for (JsonNode node : envelope.path("errors")) {
            errores.add(new Error(node.path("error_code").asText(""), node.path("error_msg").asText(""),
                    node.path("reference_code").asText("")));
        }
        return new FourPxResponse(ok, result, msg, List.copyOf(errores), normalizeData(envelope.get("data"), json));
    }

    private static JsonNode normalizeData(JsonNode data, ObjectMapper json) {
        if (data == null || data.isNull()) {
            return MissingNode.getInstance();
        }
        if (!data.isTextual()) {
            return data;
        }
        String text = data.asText();
        if (text.isBlank()) {
            return MissingNode.getInstance();
        }
        try {
            return json.readTree(text);
        } catch (IOException e) {
            return data;
        }
    }

    /**
     * ¿Trae datos de verdad?
     *
     * <p>Una lista vacía, un objeto sin campos o un texto en blanco cuentan como <b>sin datos</b>, porque
     * es así como 4PX dice «no existe» sin dar error.
     */
    public boolean hasData() {
        if (data == null || data.isMissingNode() || data.isNull()) {
            return false;
        }
        if (data.isArray() || data.isObject()) {
            return !data.isEmpty();
        }
        return !data.asText("").isBlank();
    }

    /**
     * Código del primer error; si no hay {@code errors[]}, el propio {@code result} cuando es un código y
     * no un simple «0». Medido el 24-nov: «sin trayectoria» llega como {@code result="AT014002"} y SIN
     * {@code errors}, así que mirar solo la lista dejaba ese código sin identificar.
     */
    public String errorCode() {
        if (!errors.isEmpty()) {
            return errors.getFirst().code();
        }
        return result != null && result.length() > 1 ? result : "";
    }

    /**
     * Todo lo que 4PX dijo del fallo, en una línea, para el log y para el detalle técnico del aviso al
     * admin. Incluye el {@code msg} del sobre porque los errores del <i>gateway</i> —la firma, por
     * ejemplo— lo traen ahí y a veces en chino.
     */
    public String errorDetail() {
        StringBuilder sb = new StringBuilder();
        if (result != null && result.length() > 1) {
            sb.append(result).append(": ");
        }
        if (msg != null && !msg.isBlank()) {
            sb.append(msg);
        }
        for (Error error : errors) {
            if (!sb.isEmpty()) {
                sb.append(" | ");
            }
            sb.append(error.code()).append(": ").append(error.msg());
            if (error.referenceCode() != null && !error.referenceCode().isBlank()) {
                sb.append(" (").append(error.referenceCode()).append(')');
            }
        }
        return sb.toString();
    }
}
