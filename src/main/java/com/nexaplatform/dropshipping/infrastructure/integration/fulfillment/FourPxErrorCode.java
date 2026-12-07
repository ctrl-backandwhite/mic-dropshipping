package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentFailure.Kind;

/**
 * Rechazos de 4PX: si merece la pena reintentarlos y cómo se explican en español.
 *
 * <p>Junta en un solo sitio lo que en YunExpress está repartido entre
 * {@code FulfillmentFailure.PermanentCode} —qué se reintenta— y {@link CarrierErrorMessage} —qué se le
 * cuenta al admin—, porque son la misma decisión tomada dos veces sobre el mismo código.
 *
 * <p><b>4PX tiene DOS familias de códigos y solo documenta una.</b> Los de seis dígitos
 * ({@code 000012}) son del <i>gateway</i>: firma, parámetros comunes, aplicación. Los {@code DS0000xx}
 * son de negocio y son los que aparecen en la ficha de cada interfaz. Hay que clasificar las dos.
 *
 * <p><b>Y su {@code language} no traduce los errores del gateway:</b> con {@code language=en} el
 * {@code msg} de éxito llega en inglés pero el del error de firma llegó en chino. Por eso la
 * explicación se escribe aquí y no se reenvía la suya.
 *
 * <p>El sesgo por defecto es el mismo que con YunExpress: <b>lo que no se reconoce es transitorio</b>.
 * Rendirse de más deja un envío sin crear que nadie vuelve a intentar, y eso cuesta más que un reintento
 * de sobra.
 */
public enum FourPxErrorCode {

    /** {@code 签名验证错误} del gateway. Es un fallo NUESTRO, no suyo: reintentar no lo arregla. */
    FIRMA_INVALIDA("000012", Kind.PERMANENT,
            "4PX ha rechazado la firma de la petición. Es un fallo de configuración nuestro: revisa la "
                    + "AppKey, el App Secret y que el cuerpo que se firma sea exactamente el que se envía."),

    /** {@code 处理中}: el pedido ya se está procesando. NO es un fallo, es un «ya va». */
    EN_PROCESO("DS000007", Kind.TRANSIENT,
            "4PX ya está procesando ese pedido. No es un error: se reintentará, y antes de crear de nuevo "
                    + "hay que consultarlo para no duplicar la guía."),

    /** {@code 操作太频繁}: límite de ritmo de la API. */
    DEMASIADAS_LLAMADAS("DS000006", Kind.TRANSIENT,
            "4PX está limitando el ritmo de llamadas. Se resuelve solo esperando; si se repite, hay que "
                    + "bajar la cadencia del sondeo de seguimiento."),

    /**
     * {@code 未查询到相关物流轨迹}: el envío aún no tiene trayectoria. MEDIDO contra producción el 24-nov-2026:
     * llega como {@code result="AT014002"}, sin {@code errors} y con {@code data:null}. No es un fallo: es
     * «todavía no hay hitos», y el seguimiento lo trata como sondeo sin datos.
     */
    SIN_TRAYECTORIA("AT014002", Kind.TRANSIENT,
            "4PX todavía no tiene hitos de seguimiento para esa guía. No es un error: se volverá a preguntar."),

    /** Parámetros de la petición inválidos. */
    PARAMETROS_INVALIDOS("DS000004", Kind.PERMANENT,
            "4PX ha rechazado los datos del envío por inválidos. Revisa dirección, declaración aduanera, "
                    + "monedas y medidas del paquete."),

    /** Datos anómalos: el hermano del anterior, con otro código. */
    DATOS_ANOMALOS("DS000028", Kind.PERMANENT,
            "4PX ha rechazado los datos del envío por inválidos. Revisa dirección, declaración aduanera, "
                    + "monedas y medidas del paquete."),

    /** Falta el número de pedido en la petición. */
    NUMERO_VACIO("DS000005", Kind.PERMANENT,
            "La petición a 4PX ha ido sin número de pedido. Es un fallo nuestro al construir la llamada."),

    /** El pedido no existe en su sistema. */
    PEDIDO_NO_ENCONTRADO("DS000017", Kind.PERMANENT,
            "4PX no encuentra ese pedido. Conviene comprobar que se mandó el número de 4PX o el nuestro, "
                    + "no el del proveedor final."),

    /** Ese envío ya no se puede cancelar: salió del almacén. */
    NO_CANCELABLE("DS000014", Kind.PERMANENT,
            "4PX no permite cancelar ese envío: ya ha salido de su almacén. Hay que gestionarlo como "
                    + "devolución, no como cancelación."),

    /** Cancelar sin motivo: su API lo exige. */
    FALTA_MOTIVO("DS000016", Kind.PERMANENT,
            "4PX exige un motivo para cancelar. Es un fallo nuestro al construir la llamada."),

    /**
     * {@code Start time of create consignment can not be empty}: la consulta llegó sin número y sin
     * rango de fechas.
     *
     * <p>No está en su documentación, y es el que delata un <b>nombre de campo equivocado</b>: su
     * servidor ignora el campo que no conoce, se queda sin número que buscar y pide entonces el rango.
     * Medido el 9-nov-2026 mandando {@code ref_no} donde {@code ds.xms.order.get} espera
     * {@code request_no}. PERMANENTE: reintentarlo no va a cambiar la petición, y tratarlo como
     * transitorio deja la idempotencia del alta fallando para siempre en silencio.
     */
    FALTA_NUMERO_O_RANGO("DS000021", Kind.PERMANENT,
            "4PX ha rechazado la consulta porque llegó sin número de pedido y sin rango de fechas. Es un "
                    + "fallo nuestro al construir la llamada: revisa que el número viaje en request_no."),

    /** Una consulta por rango no puede abarcar más de siete días. */
    RANGO_DEMASIADO_AMPLIO("DS000023", Kind.PERMANENT,
            "La consulta a 4PX abarca más de siete días, que es su límite. Hay que partir el rango."),

    /** El producto no admite interceptación. */
    NO_INTERCEPTABLE("DS000031", Kind.PERMANENT, "Ese canal de 4PX no permite interceptar envíos."),

    /** Solo se puede interceptar mientras está en preaviso. */
    FUERA_DE_PREAVISO("DS000032", Kind.PERMANENT,
            "El envío ya no está en preaviso, así que 4PX no lo puede interceptar.");

    private final String code;
    private final Kind kind;
    private final String message;

    FourPxErrorCode(String code, Kind kind, String message) {
        this.code = code;
        this.kind = kind;
        this.message = message;
    }

    public String code() {
        return code;
    }

    public Kind kind() {
        return kind;
    }

    public String message() {
        return message;
    }

    /** ¿El mensaje de un fallo ya clasificado lleva este código? Lo usan quienes solo tienen la excepción. */
    public boolean aparecenEn(String mensaje) {
        return mensaje != null && mensaje.contains(code);
    }

    /**
     * El código catalogado que corresponde a esta respuesta, o {@code null} si no reconocemos ninguno.
     *
     * <p>Busca primero por igualdad con el código del primer error, que es el caso normal, y después por
     * contenido en el detalle completo, porque los errores del gateway no siempre vienen en
     * {@code errors[]} y a veces solo están en el {@code msg}.
     */
    public static FourPxErrorCode of(FourPxResponse response) {
        String codigo = response.errorCode();
        for (FourPxErrorCode value : values()) {
            if (value.code.equals(codigo)) {
                return value;
            }
        }
        String detalle = response.errorDetail();
        for (FourPxErrorCode value : values()) {
            if (detalle.contains(value.code)) {
                return value;
            }
        }
        return null;
    }

    /**
     * Convierte el rechazo en el fallo clasificado que entiende el resto de la plataforma.
     *
     * <p>El mensaje lleva delante la operación y la explicación en español, y detrás el texto literal de
     * 4PX: lo primero es lo que se le enseña al admin y lo segundo es lo que hace falta si hay que abrir
     * una incidencia con ellos.
     */
    public static FulfillmentFailure failure(String method, FourPxResponse response) {
        FourPxErrorCode conocido = of(response);
        Kind kind = conocido == null ? Kind.TRANSIENT : conocido.kind;
        return new FulfillmentFailure(kind,
                "4PX " + method + ": " + humanize(response) + " [" + response.errorDetail() + "]");
    }

    /**
     * Explicación en español del rechazo. Si el código no está catalogado se devuelve un texto genérico:
     * el motivo exacto sigue en el detalle técnico, así que no se pierde información.
     */
    public static String humanize(FourPxResponse response) {
        FourPxErrorCode conocido = of(response);
        if (conocido != null) {
            return conocido.message;
        }
        return "4PX ha rechazado la operación. Consulta el detalle técnico para ver el motivo exacto.";
    }
}
