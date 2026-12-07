package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

/**
 * Los códigos de trayectoria de 4PX que <b>no son un paso del viaje, sino un problema</b>: dieciséis,
 * catorce en la aduana de exportación china ({@code FPX_Q_*}) y dos en el cierre del envío
 * ({@code FPX_Y_*}).
 *
 * <p><b>Por qué están separados del seguimiento.</b> Cada hito que se guarda de un pedido le manda un
 * correo a quien compró. Un «海关查验侵权» convertido en hito le cuenta al comprador, en el idioma del
 * transportista, que la aduana china ha retenido su pedido por infracción de marca — cuando lo que hay
 * ahí es un producto del catálogo con una marca que no le corresponde, y lo que hace falta es que un
 * administrador lo retire. Son dos destinatarios distintos y dos acciones distintas.
 *
 * <p><b>Y por qué se decide por código y no por tramo.</b> El tramo {@code FPX_Q} es mixto: junto a
 * estos catorce viven cuatro hitos de tránsito normal, recogidos en {@link TramiteNormal}, entre ellos
 * el <b>despacho de aduana</b>. Dar el tramo entero por incidencia levantaría una alarma cada vez que
 * un paquete sale de China sin problemas.
 *
 * <p>{@link #culpaNuestra()} separa lo que se arregla en el catálogo de lo que no: una partida
 * arancelaria incompleta la corrige el administrador y el envío se puede volver a intentar; un decomiso
 * no se arregla, se reembolsa.
 */
public enum FourPxCustomsIssue {

    /**
     * {@code 海关查验侵权} — inspección de aduana por infracción de marca.
     *
     * <p>El que conecta con el problema de marca ajena del catálogo: una sandalia con el damero de Louis
     * Vuitton no se queda en una foto descartada, se queda en la aduana de Shenzhen. Y es también lo que
     * se evita no declarando como marca el nombre chino de la fábrica.
     */
    MARCA_AJENA("FPX_Q_IP", true,
            "La aduana china ha retenido el paquete por infracción de marca. Revisa el producto: o lleva "
                    + "una marca ajena, o se ha declarado una marca que no es la suya."),

    /** {@code 海关编码不完整} — la partida arancelaria declarada está incompleta. */
    PARTIDA_INCOMPLETA("FPX_Q_IH", true,
            "La aduana china dice que la partida arancelaria está incompleta. Corrige el código HS del "
                    + "producto y relanza el envío."),

    /** {@code 海关编码超长} — la partida arancelaria tiene más dígitos de los que admiten. */
    PARTIDA_DEMASIADO_LARGA("FPX_Q_HL", true,
            "La partida arancelaria declarada tiene más dígitos de los que admite la aduana china. "
                    + "Recórtala en el producto y relanza el envío."),

    /** {@code 申报品名错误} — el nombre declarado es erróneo. */
    NOMBRE_DECLARADO_ERRONEO("FPX_Q_NW", true,
            "La aduana china considera erróneo el nombre declarado de la mercancía. Corrige la "
                    + "descripción aduanera del producto."),

    /** {@code 实物与品名不符} — lo que lleva el paquete no coincide con el nombre declarado. */
    MERCANCIA_NO_COINCIDE_CON_NOMBRE("FPX_Q_MN", true,
            "Lo que lleva el paquete no coincide con el nombre declarado. Suele significar que la ficha "
                    + "del producto describe otra cosa que lo que manda el proveedor."),

    /** {@code 货实不符} — la mercancía no coincide con la descripción. */
    MERCANCIA_NO_COINCIDE_CON_DESCRIPCION("FPX_Q_PD", true,
            "La mercancía no coincide con la descripción declarada. Hay que revisar la ficha del producto "
                    + "contra lo que envía el proveedor."),

    /** {@code 申报价值异常} — el valor declarado les parece anómalo. */
    VALOR_ANOMALO("FPX_Q_VE", true,
            "La aduana china considera anómalo el valor declarado. Comprueba el precio del producto: "
                    + "declarar muy por debajo del valor real es infradeclaración."),

    /** {@code 申报价值超限} — el valor declarado pasa del límite del canal. */
    VALOR_FUERA_DE_LIMITE("FPX_Q_DE", true,
            "El valor declarado supera el límite del canal. El pedido tiene que repartirse en más bultos "
                    + "o salir por otro canal."),

    /**
     * {@code 出口海关查验（具体原因未明）} — inspección sin motivo declarado.
     *
     * <p>No dice de quién es la culpa, así que se trata como incidencia y no como hito: el paquete está
     * parado y alguien tiene que seguirlo.
     */
    INSPECCION_SIN_MOTIVO("FPX_Q_ECI", false,
            "La aduana china ha abierto una inspección sin declarar el motivo. El paquete está parado; "
                    + "conviene seguirlo con el transportista."),

    /** {@code 出口限制} — el artículo tiene restricción de exportación. */
    RESTRINGIDO_PARA_EXPORTAR("FPX_Q_ER", true,
            "El artículo tiene restricción de exportación en China. No puede salir por este canal: hay "
                    + "que retirarlo del catálogo o buscarle otra vía."),

    /** {@code 出口清关延误} — retraso en el despacho de exportación. */
    DESPACHO_RETRASADO("FPX_Q_ECCD", false,
            "El despacho de exportación va con retraso. No es un fallo de la declaración, pero el plazo "
                    + "prometido al comprador ya no se va a cumplir."),

    /** {@code 出口海关退关} — la aduana de exportación devuelve el envío. */
    DEVUELTO_POR_LA_ADUANA("FPX_Q_ECR", false,
            "La aduana china ha devuelto el envío. El paquete no sale: hay que decidir entre reenviarlo "
                    + "por otro canal o reembolsar."),

    /** {@code 买家未缴关税弃货} — abandonado porque el comprador no pagó el arancel. */
    ABANDONADO_POR_ARANCEL_IMPAGADO("FPX_Q_AC", false,
            "El paquete se ha abandonado porque no se pagó el arancel en destino. Si el pedido se vendió "
                    + "con impuestos incluidos, esto es un fallo del despacho y no del comprador."),

    /** {@code 出口报关异常-特指海关罚没} — decomiso en aduana. */
    DECOMISADO("FPX_Q_HEC", false,
            "La aduana china ha decomisado la mercancía. No se recupera: hay que reembolsar el pedido."),

    /** {@code 包裹异常，手工关闭} — el envío se ha cerrado a mano por una anomalía. */
    CERRADO_A_MANO("FPX_Y_OVER", false,
            "4PX ha cerrado el envío a mano por una anomalía del paquete. No va a avanzar más: hay que "
                    + "reclamarlo o reembolsar."),

    /** {@code 海外服务商销毁货物} — el proveedor de destino ha destruido la mercancía. */
    DESTRUIDO_EN_DESTINO("FPX_Y_DS", false,
            "El proveedor de destino ha destruido la mercancía. El pedido no se puede entregar: hay que "
                    + "reembolsarlo.");

    /**
     * Los cuatro códigos del tramo de aduana de exportación que <b>sí son tránsito normal</b>.
     *
     * <p>Están aquí con nombre propio porque es lo que impide que el tramo entero se trate como
     * problema. {@code ECC} es además un hito que el comprador quiere ver: su paquete ha pasado la
     * aduana china.
     */
    private enum TramiteNormal {

        /** {@code 中国海关出口报关中} — en trámite de exportación. */
        EN_TRAMITE("FPX_Q_UEPC"),

        /** {@code 到达出口口岸中心} — llegada al centro del puerto de salida. */
        LLEGADA_AL_PUERTO("FPX_Q_AAEC"),

        /** {@code 出口海关放行} — DESPACHADO por la aduana de exportación. */
        DESPACHADO("FPX_Q_ECC"),

        /** {@code 离开出口口岸中心} — salida del centro del puerto. */
        SALIDA_DEL_PUERTO("FPX_Q_DFEC");

        private final String code;

        TramiteNormal(String code) {
            this.code = code;
        }

        static boolean matches(String codigo) {
            for (TramiteNormal value : values()) {
                if (value.code.equals(codigo)) {
                    return true;
                }
            }
            return false;
        }
    }

    private final String code;
    private final boolean culpaNuestra;
    private final String causa;

    FourPxCustomsIssue(String code, boolean culpaNuestra, String causa) {
        this.code = code;
        this.culpaNuestra = culpaNuestra;
        this.causa = causa;
    }

    public String code() {
        return code;
    }

    /**
     * ¿Se arregla en nuestro catálogo?
     *
     * <p>Separa «corrige el producto y relanza» de «esto ya no se recupera». No es un matiz informativo:
     * decide si tiene sentido volver a intentar el envío.
     */
    public boolean culpaNuestra() {
        return culpaNuestra;
    }

    /** Qué ha pasado y qué hay que hacer, en español, para el aviso al administrador. */
    public String causa() {
        return causa;
    }

    /** El problema catalogado con ese código de trayectoria, o {@code null} si no es ninguno. */
    public static FourPxCustomsIssue of(String businessLinkCode) {
        if (businessLinkCode == null) {
            return null;
        }
        String codigo = businessLinkCode.trim().toUpperCase();
        for (FourPxCustomsIssue value : values()) {
            if (value.code.equals(codigo)) {
                return value;
            }
        }
        return null;
    }

    /**
     * ¿Este código hay que tratarlo como incidencia del panel en vez de como hito del seguimiento?
     *
     * <p>Tres preguntas en orden: si está catalogado como problema, sí; si es uno de los cuatro trámites
     * normales, no; y si no lo conocemos, manda el sesgo del tramo
     * ({@link FourPxTrackSegment#esIncidenciaPorDefecto()}), que solo está a cierto en los dos tramos de
     * excepción. Un código con otra forma —su propia ficha de ejemplo devuelve {@code "AA"}— no es
     * incidencia: es un código que no sabemos leer, y eso lo resuelve quien construye el seguimiento.
     */
    public static boolean esIncidencia(String businessLinkCode) {
        if (of(businessLinkCode) != null) {
            return true;
        }
        String codigo = businessLinkCode == null ? "" : businessLinkCode.trim().toUpperCase();
        if (TramiteNormal.matches(codigo)) {
            return false;
        }
        FourPxTrackSegment segmento = FourPxTrackSegment.from(codigo);
        return segmento != null && segmento.esIncidenciaPorDefecto();
    }

    /**
     * Qué hay que contarle al administrador de este código. Para los dieciséis catalogados, su causa;
     * para un código desconocido de un tramo de excepción, un texto que dice exactamente eso en vez de
     * inventarse un motivo.
     */
    public static String explica(String businessLinkCode) {
        FourPxCustomsIssue conocido = of(businessLinkCode);
        if (conocido != null) {
            return conocido.causa;
        }
        return "4PX ha reportado una excepción en aduana con un código que no tenemos catalogado (" + businessLinkCode
                + "). Hay que mirar el envío con el transportista.";
    }
}
