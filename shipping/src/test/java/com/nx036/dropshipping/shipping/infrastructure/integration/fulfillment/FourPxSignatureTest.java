package com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure.Kind;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La firma de 4PX, el desenvuelto de su sobre y la clasificación de sus rechazos. Sin red.
 *
 * <p>Los vectores de firma existen porque <b>la cadena que se firma no está en ninguno de los dos
 * documentos de 4PX</b>: sale de su SDK Java oficial y está confirmada contra su servidor. Si alguien
 * «ordena» los parámetros, mete separadores o cambia la codificación, estos tests son lo único que
 * avisa — su API contesta a una firma mal construida con un error genérico que no menciona la firma.
 *
 * <p>Los vectores están publicados en {@code docs/cainiao/API-4PX.md} §2. Los valores son ficticios.
 */
class FourPxSignatureTest {

    private static final String APP_KEY = "eb190f3b-0000-0000-0000-000000000000";
    private static final String SECRET = "79df01f8-0000-0000-0000-000000000000";
    private static final String TIMESTAMP = "1762680000000";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void the_signed_string_has_the_five_common_params_sorted_and_the_secret_last() {
        String chain = FourPxClient.signatureContent(APP_KEY, "json", "ds.xms.order.create", TIMESTAMP, "1.1.0",
                "{\"a\":1}", SECRET);

        assertThat(chain).isEqualTo("app_key" + APP_KEY + "formatjson" + "methodds.xms.order.create" + "timestamp"
                + TIMESTAMP + "v1.1.0" + "{\"a\":1}" + SECRET);
    }

    @Test
    void vector_1_simple_body() {
        String signature = FourPxClient.md5Hex(FourPxClient.signatureContent(APP_KEY, "json",
                "ds.xms.logistics_product.getlist", TIMESTAMP, "1.0.0", "{\"transport_mode\":\"5\"}", SECRET));

        assertThat(signature).isEqualTo("80a567e277bbe926327e7213780d750e");
    }

    /**
     * El que de verdad importa: todos los envíos reales llevan chino obligatorio en
     * {@code declare_product_name_cn}, así que una implementación que firme sobre bytes latinos en vez de
     * UTF-8 falla en producción y pasa el resto de los vectores.
     */
    @Test
    void vector_2_body_with_chinese_and_accent_is_signed_as_utf8() {
        String body = "{\"ref_no\":\"NX036-1-1\",\"declare_product_name_cn\":\"猫碗\",\"city\":\"Alcalá\"}";
        String chain = FourPxClient.signatureContent(APP_KEY, "json", "ds.xms.order.create", TIMESTAMP, "1.1.0", body,
                SECRET);

        assertThat(chain.length()).isNotEqualTo(chain.getBytes(StandardCharsets.UTF_8).length);
        assertThat(FourPxClient.md5Hex(chain)).isEqualTo("587be46f18da2d529fc266a47236f14f");
    }

    @Test
    void vector_3_empty_body() {
        String signature = FourPxClient
                .md5Hex(FourPxClient.signatureContent("K", "json", "tr.order.tracking.get", "0", "1.0.0", "", "S"));

        assertThat(signature).isEqualTo("1d7926befc717bbcaf8dbc6cf7af7d8c");
    }

    @Test
    void a_null_body_signs_the_same_as_the_empty_one() {
        assertThat(FourPxClient.signatureContent("K", "json", "m", "0", "1.0.0", null, "S"))
                .isEqualTo(FourPxClient.signatureContent("K", "json", "m", "0", "1.0.0", "", "S"));
    }

    @Test
    void the_signature_is_32_char_lowercase_hex() {
        assertThat(FourPxClient.md5Hex("cualquier cosa")).hasSize(32).matches("[0-9a-f]{32}");
    }

    @Test
    void without_credentials_the_client_says_so() {
        FourPxClient client = new FourPxClient();
        assertThat(client.hasCredentials()).isFalse();

        set(client, "appKey", APP_KEY);
        assertThat(client.hasCredentials()).as("con solo la AppKey no se puede firmar").isFalse();

        set(client, "appSecret", "   ");
        assertThat(client.hasCredentials()).as("un secreto en blanco no es un secreto").isFalse();

        set(client, "appSecret", SECRET);
        assertThat(client.hasCredentials()).isTrue();
    }

    @Test
    void the_query_omits_empty_common_params_and_encodes_the_rest() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("method", "ds.xms.order.get");
        params.put("language", "");
        params.put("sign", "a b");

        assertThat(FourPxClient.encodeQuery(params)).isEqualTo("?method=ds.xms.order.get&sign=a+b");
        assertThat(FourPxClient.encodeQuery(Map.of())).isEmpty();
        assertThat(FourPxClient.encodeQuery(null)).isEmpty();
    }

    // ── El sobre ─────────────────────────────────────────────────────────────────────────────────

    @Test
    void a_correct_envelope_with_a_list_has_data() {
        FourPxResponse r = envelope("""
                {"result":"1","msg":"System processing succeeded","data":[{"logistics_product_code":"QC"}]}""");

        assertThat(r.ok()).isTrue();
        assertThat(r.hasData()).isTrue();
        assertThat(r.data().get(0).path("logistics_product_code").asText()).isEqualTo("QC");
        assertThat(r.errors()).isEmpty();
        assertThat(r.errorCode()).isEmpty();
    }

    /**
     * La trampa medida contra su servidor el 9-nov-2026: consultar un pedido que no existe NO devuelve el
     * {@code DS000017} que documentan, sino un éxito con la lista vacía. Código que mire {@code result} y
     * dé por hecho que hay datos trata un pedido inexistente como correcto — y eso, en el camino de crear
     * la guía, duplica envíos o los pierde.
     */
    @Test
    void not_found_is_not_an_error_but_a_success_with_an_empty_list() {
        FourPxResponse r = envelope("""
                {"data":[],"msg":"System processing succeeded","result":"1"}""");

        assertThat(r.ok()).as("4PX dice que la operación fue bien").isTrue();
        assertThat(r.hasData()).as("pero no hay pedido: es así como dice «no existe»").isFalse();
    }

    @Test
    void an_object_without_fields_also_counts_as_no_data() {
        assertThat(envelope("{\"result\":\"1\",\"data\":{}}").hasData()).isFalse();
        assertThat(envelope("{\"result\":\"1\",\"data\":{\"a\":1}}").hasData()).isTrue();
    }

    @Test
    void missing_or_null_data_stays_a_missing_node_not_null() {
        assertThat(envelope("{\"result\":\"1\"}").data().isMissingNode()).isTrue();
        assertThat(envelope("{\"result\":\"1\",\"data\":null}").data().isMissingNode()).isTrue();
        assertThat(envelope("{\"result\":\"1\",\"data\":\"  \"}").data().isMissingNode()).isTrue();
        assertThat(envelope("{\"result\":\"1\"}").hasData()).isFalse();
    }

    /** Varios ejemplos de su documentación devuelven {@code data} como cadena con JSON dentro. */
    @Test
    void data_that_is_a_string_with_json_inside_is_parsed() {
        FourPxResponse r = envelope("""
                {"result":"1","data":"[{\\"4px_tracking_no\\":\\"500112999268\\"}]"}""");

        assertThat(r.data().isArray()).isTrue();
        assertThat(r.data().get(0).path("4px_tracking_no").asText()).isEqualTo("500112999268");
        assertThat(r.hasData()).isTrue();
    }

    @Test
    void data_that_is_text_and_not_json_is_kept_as_is() {
        FourPxResponse r = envelope("{\"result\":\"1\",\"data\":\"OK\"}");

        assertThat(r.data().asText()).isEqualTo("OK");
        assertThat(r.hasData()).isTrue();
    }

    @Test
    void the_error_detail_joins_the_envelope_msg_and_all_the_errors() {
        FourPxResponse r = envelope("""
                {"result":"0","msg":"System processing failed","errors":[
                  {"error_code":"DS000007","error_msg":"Ref_no in processing","reference_code":"NX036-1-1"}]}""");

        assertThat(r.ok()).isFalse();
        assertThat(r.errorCode()).isEqualTo("DS000007");
        assertThat(r.errorDetail()).isEqualTo("System processing failed | DS000007: Ref_no in processing (NX036-1-1)");
    }

    // ── La clasificación ─────────────────────────────────────────────────────────────────────────

    /** Un fallo de firma es NUESTRO: reintentarlo solo llena el log. */
    @Test
    void the_invalid_signature_is_permanent() {
        FourPxResponse r = envelope("""
                {"result":"0","msg":"系统处理失败","errors":[{"error_code":"000012","error_msg":"签名验证错误"}]}""");

        assertThat(FourPxErrorCode.of(r)).isEqualTo(FourPxErrorCode.INVALID_SIGNATURE);
        assertThat(FourPxErrorCode.failure("ds.xms.order.create", r).kind()).isEqualTo(Kind.PERMANENT);
        assertThat(FourPxErrorCode.humanize(r)).contains("firma").contains("AppKey");
    }

    /** {@code DS000007} no es un fallo, es un «ya va»: rendirse aquí deja el envío sin crear. */
    @Test
    void in_process_is_transient() {
        FourPxResponse r = envelope("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000007\"}]}");

        assertThat(FourPxErrorCode.failure("ds.xms.order.create", r).isPermanent()).isFalse();
    }

    @Test
    void the_rate_limit_is_transient() {
        FourPxResponse r = envelope("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000006\"}]}");

        assertThat(FourPxErrorCode.failure("tr.order.tracking.get", r).kind()).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void invalid_data_is_permanent() {
        assertThat(FourPxErrorCode
                .failure("x", envelope("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000004\"}]}")).isPermanent())
                .isTrue();
        assertThat(FourPxErrorCode
                .failure("x", envelope("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000017\"}]}")).isPermanent())
                .isTrue();
    }

    /**
     * Sesgo deliberado, el mismo que con YunExpress: lo que no se reconoce se reintenta. Rendirse de más
     * deja un envío sin crear que nadie vuelve a intentar.
     */
    @Test
    void an_unknown_code_is_treated_as_transient() {
        FourPxResponse r = envelope("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS099999\"}]}");

        assertThat(FourPxErrorCode.of(r)).isNull();
        assertThat(FourPxErrorCode.failure("x", r).kind()).isEqualTo(Kind.TRANSIENT);
        assertThat(FourPxErrorCode.humanize(r)).contains("detalle técnico");
    }

    /** Los errores del gateway no siempre vienen en {@code errors[]}: a veces solo están en el msg. */
    @Test
    void a_code_that_only_appears_in_the_msg_is_also_recognized() {
        FourPxResponse r = envelope("{\"result\":\"0\",\"msg\":\"error 000012 签名验证错误\"}");

        assertThat(FourPxErrorCode.of(r)).isEqualTo(FourPxErrorCode.INVALID_SIGNATURE);
    }

    @Test
    void a_rejection_without_reason_does_not_crash_when_humanized() {
        FourPxResponse r = envelope("{\"result\":\"0\"}");

        assertThat(r.errorCode()).isEmpty();
        assertThat(r.errorDetail()).isEmpty();
        assertThat(FourPxErrorCode.humanize(r)).isNotBlank();
    }

    /** El mensaje del fallo lleva la operación, la explicación en español y el literal de 4PX detrás. */
    @Test
    void the_failure_message_names_the_operation_and_keeps_the_4px_text() {
        FourPxResponse r = envelope("""
                {"result":"0","msg":"系统处理失败","errors":[{"error_code":"000012","error_msg":"签名验证错误"}]}""");

        assertThat(FourPxErrorCode.failure("ds.xms.label.get", r).getMessage()).startsWith("4PX ds.xms.label.get: ")
                .contains("签名验证错误");
    }

    private static FourPxResponse envelope(String json) {
        try {
            JsonNode node = JSON.readTree(json);
            return FourPxResponse.of(node, JSON);
        } catch (Exception e) {
            throw new IllegalStateException("json de prueba mal formado: " + json, e);
        }
    }

    private static void set(Object destination, String campo, String valor) {
        try {
            Field f = destination.getClass().getDeclaredField(campo);
            f.setAccessible(true);
            f.set(destination, valor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("no se pudo inyectar " + campo, e);
        }
    }
}
