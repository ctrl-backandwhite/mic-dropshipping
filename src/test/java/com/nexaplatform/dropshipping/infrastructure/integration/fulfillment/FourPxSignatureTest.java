package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentFailure.Kind;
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
    private static final String SECRETO = "79df01f8-0000-0000-0000-000000000000";
    private static final String TIMESTAMP = "1762680000000";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void la_cadena_firmada_lleva_los_cinco_comunes_en_orden_alfabetico_y_el_secreto_al_final() {
        String cadena = FourPxClient.signatureContent(APP_KEY, "json", "ds.xms.order.create", TIMESTAMP, "1.1.0",
                "{\"a\":1}", SECRETO);

        assertThat(cadena).isEqualTo("app_key" + APP_KEY + "formatjson" + "methodds.xms.order.create" + "timestamp"
                + TIMESTAMP + "v1.1.0" + "{\"a\":1}" + SECRETO);
    }

    @Test
    void vector_1_cuerpo_simple() {
        String firma = FourPxClient.md5Hex(FourPxClient.signatureContent(APP_KEY, "json",
                "ds.xms.logistics_product.getlist", TIMESTAMP, "1.0.0", "{\"transport_mode\":\"5\"}", SECRETO));

        assertThat(firma).isEqualTo("80a567e277bbe926327e7213780d750e");
    }

    /**
     * El que de verdad importa: todos los envíos reales llevan chino obligatorio en
     * {@code declare_product_name_cn}, así que una implementación que firme sobre bytes latinos en vez de
     * UTF-8 falla en producción y pasa el resto de los vectores.
     */
    @Test
    void vector_2_cuerpo_con_chino_y_acento_se_firma_en_utf8() {
        String cuerpo = "{\"ref_no\":\"NX036-1-1\",\"declare_product_name_cn\":\"猫碗\",\"city\":\"Alcalá\"}";
        String cadena = FourPxClient.signatureContent(APP_KEY, "json", "ds.xms.order.create", TIMESTAMP, "1.1.0",
                cuerpo, SECRETO);

        assertThat(cadena.length()).isNotEqualTo(cadena.getBytes(StandardCharsets.UTF_8).length);
        assertThat(FourPxClient.md5Hex(cadena)).isEqualTo("587be46f18da2d529fc266a47236f14f");
    }

    @Test
    void vector_3_cuerpo_vacio() {
        String firma = FourPxClient
                .md5Hex(FourPxClient.signatureContent("K", "json", "tr.order.tracking.get", "0", "1.0.0", "", "S"));

        assertThat(firma).isEqualTo("1d7926befc717bbcaf8dbc6cf7af7d8c");
    }

    @Test
    void un_cuerpo_nulo_firma_igual_que_el_vacio() {
        assertThat(FourPxClient.signatureContent("K", "json", "m", "0", "1.0.0", null, "S"))
                .isEqualTo(FourPxClient.signatureContent("K", "json", "m", "0", "1.0.0", "", "S"));
    }

    @Test
    void la_firma_es_hexadecimal_minuscula_de_32_caracteres() {
        assertThat(FourPxClient.md5Hex("cualquier cosa")).hasSize(32).matches("[0-9a-f]{32}");
    }

    @Test
    void sin_credenciales_el_cliente_lo_dice() {
        FourPxClient cliente = new FourPxClient();
        assertThat(cliente.hasCredentials()).isFalse();

        set(cliente, "appKey", APP_KEY);
        assertThat(cliente.hasCredentials()).as("con solo la AppKey no se puede firmar").isFalse();

        set(cliente, "appSecret", "   ");
        assertThat(cliente.hasCredentials()).as("un secreto en blanco no es un secreto").isFalse();

        set(cliente, "appSecret", SECRETO);
        assertThat(cliente.hasCredentials()).isTrue();
    }

    @Test
    void la_query_omite_los_comunes_vacios_y_codifica_el_resto() {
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
    void un_sobre_correcto_con_lista_trae_datos() {
        FourPxResponse r = sobre("""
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
    void no_existe_no_es_un_error_sino_un_exito_con_la_lista_vacia() {
        FourPxResponse r = sobre("""
                {"data":[],"msg":"System processing succeeded","result":"1"}""");

        assertThat(r.ok()).as("4PX dice que la operación fue bien").isTrue();
        assertThat(r.hasData()).as("pero no hay pedido: es así como dice «no existe»").isFalse();
    }

    @Test
    void un_objeto_sin_campos_tambien_cuenta_como_sin_datos() {
        assertThat(sobre("{\"result\":\"1\",\"data\":{}}").hasData()).isFalse();
        assertThat(sobre("{\"result\":\"1\",\"data\":{\"a\":1}}").hasData()).isTrue();
    }

    @Test
    void un_data_ausente_o_nulo_queda_como_nodo_ausente_y_no_como_null() {
        assertThat(sobre("{\"result\":\"1\"}").data().isMissingNode()).isTrue();
        assertThat(sobre("{\"result\":\"1\",\"data\":null}").data().isMissingNode()).isTrue();
        assertThat(sobre("{\"result\":\"1\",\"data\":\"  \"}").data().isMissingNode()).isTrue();
        assertThat(sobre("{\"result\":\"1\"}").hasData()).isFalse();
    }

    /** Varios ejemplos de su documentación devuelven {@code data} como cadena con JSON dentro. */
    @Test
    void un_data_que_es_una_cadena_con_json_dentro_se_parsea() {
        FourPxResponse r = sobre("""
                {"result":"1","data":"[{\\"4px_tracking_no\\":\\"500112999268\\"}]"}""");

        assertThat(r.data().isArray()).isTrue();
        assertThat(r.data().get(0).path("4px_tracking_no").asText()).isEqualTo("500112999268");
        assertThat(r.hasData()).isTrue();
    }

    @Test
    void un_data_que_es_texto_y_no_json_se_conserva_tal_cual() {
        FourPxResponse r = sobre("{\"result\":\"1\",\"data\":\"OK\"}");

        assertThat(r.data().asText()).isEqualTo("OK");
        assertThat(r.hasData()).isTrue();
    }

    @Test
    void el_detalle_del_error_junta_el_msg_del_sobre_y_todos_los_errores() {
        FourPxResponse r = sobre("""
                {"result":"0","msg":"System processing failed","errors":[
                  {"error_code":"DS000007","error_msg":"Ref_no in processing","reference_code":"NX036-1-1"}]}""");

        assertThat(r.ok()).isFalse();
        assertThat(r.errorCode()).isEqualTo("DS000007");
        assertThat(r.errorDetail()).isEqualTo("System processing failed | DS000007: Ref_no in processing (NX036-1-1)");
    }

    // ── La clasificación ─────────────────────────────────────────────────────────────────────────

    /** Un fallo de firma es NUESTRO: reintentarlo solo llena el log. */
    @Test
    void la_firma_invalida_es_permanente() {
        FourPxResponse r = sobre("""
                {"result":"0","msg":"系统处理失败","errors":[{"error_code":"000012","error_msg":"签名验证错误"}]}""");

        assertThat(FourPxErrorCode.of(r)).isEqualTo(FourPxErrorCode.FIRMA_INVALIDA);
        assertThat(FourPxErrorCode.failure("ds.xms.order.create", r).kind()).isEqualTo(Kind.PERMANENT);
        assertThat(FourPxErrorCode.humanize(r)).contains("firma").contains("AppKey");
    }

    /** {@code DS000007} no es un fallo, es un «ya va»: rendirse aquí deja el envío sin crear. */
    @Test
    void en_proceso_es_transitorio() {
        FourPxResponse r = sobre("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000007\"}]}");

        assertThat(FourPxErrorCode.failure("ds.xms.order.create", r).isPermanent()).isFalse();
    }

    @Test
    void el_limite_de_ritmo_es_transitorio() {
        FourPxResponse r = sobre("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000006\"}]}");

        assertThat(FourPxErrorCode.failure("tr.order.tracking.get", r).kind()).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void los_datos_invalidos_son_permanentes() {
        assertThat(FourPxErrorCode.failure("x", sobre("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000004\"}]}"))
                .isPermanent()).isTrue();
        assertThat(FourPxErrorCode.failure("x", sobre("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS000017\"}]}"))
                .isPermanent()).isTrue();
    }

    /**
     * Sesgo deliberado, el mismo que con YunExpress: lo que no se reconoce se reintenta. Rendirse de más
     * deja un envío sin crear que nadie vuelve a intentar.
     */
    @Test
    void un_codigo_desconocido_se_trata_como_transitorio() {
        FourPxResponse r = sobre("{\"result\":\"0\",\"errors\":[{\"error_code\":\"DS099999\"}]}");

        assertThat(FourPxErrorCode.of(r)).isNull();
        assertThat(FourPxErrorCode.failure("x", r).kind()).isEqualTo(Kind.TRANSIENT);
        assertThat(FourPxErrorCode.humanize(r)).contains("detalle técnico");
    }

    /** Los errores del gateway no siempre vienen en {@code errors[]}: a veces solo están en el msg. */
    @Test
    void un_codigo_que_solo_aparece_en_el_msg_tambien_se_reconoce() {
        FourPxResponse r = sobre("{\"result\":\"0\",\"msg\":\"error 000012 签名验证错误\"}");

        assertThat(FourPxErrorCode.of(r)).isEqualTo(FourPxErrorCode.FIRMA_INVALIDA);
    }

    @Test
    void un_rechazo_sin_motivo_no_revienta_al_humanizarlo() {
        FourPxResponse r = sobre("{\"result\":\"0\"}");

        assertThat(r.errorCode()).isEmpty();
        assertThat(r.errorDetail()).isEmpty();
        assertThat(FourPxErrorCode.humanize(r)).isNotBlank();
    }

    /** El mensaje del fallo lleva la operación, la explicación en español y el literal de 4PX detrás. */
    @Test
    void el_mensaje_del_fallo_dice_la_operacion_y_conserva_el_texto_de_4px() {
        FourPxResponse r = sobre("""
                {"result":"0","msg":"系统处理失败","errors":[{"error_code":"000012","error_msg":"签名验证错误"}]}""");

        assertThat(FourPxErrorCode.failure("ds.xms.label.get", r).getMessage()).startsWith("4PX ds.xms.label.get: ")
                .contains("签名验证错误");
    }

    private static FourPxResponse sobre(String json) {
        try {
            JsonNode nodo = JSON.readTree(json);
            return FourPxResponse.of(nodo, JSON);
        } catch (Exception e) {
            throw new IllegalStateException("json de prueba mal formado: " + json, e);
        }
    }

    private static void set(Object destino, String campo, String valor) {
        try {
            Field f = destino.getClass().getDeclaredField(campo);
            f.setAccessible(true);
            f.set(destino, valor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("no se pudo inyectar " + campo, e);
        }
    }
}
