package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;

/**
 * Los once tramos del seguimiento de 4PX, que es por donde se mapea su trazabilidad.
 *
 * <p><b>Por segmento y no código a código.</b> 4PX publica <b>431</b> códigos de trayectoria (vista 21
 * de su {@code customView/list}), todos con la forma {@code FPX_<segmento>_<código>}. Mapearlos uno a
 * uno sería una tabla de 431 filas que se queda vieja en cuanto añadan el 432; el segmento, que es la
 * letra del medio, dice ya en qué fase del viaje está el paquete, que es lo único que necesita el
 * estado del pedido.
 *
 * <p><b>Pero la incidencia NO la decide el tramo: la decide el código completo.</b> En
 * {@link #ADUANA_DE_EXPORTACION} conviven las dos cosas: catorce códigos que denuncian <b>nuestros</b>
 * datos —marca ajena, partida incompleta, valor anómalo— y <b>cuatro que son tránsito perfectamente
 * normal</b>: {@code FPX_Q_UEPC} (en trámite), {@code FPX_Q_AAEC} (llegada al puerto de salida),
 * {@code FPX_Q_ECC} (<b>despachado</b>) y {@code FPX_Q_DFEC} (salida del puerto). Dar el tramo entero
 * por incidencia levantaría una alarma falsa cada vez que un paquete pasa la aduana sin problemas y, de
 * paso, borraría «despachado en aduana de exportación» del seguimiento del comprador, que es
 * justamente el hito que quiere ver. Quién es quién lo dice {@link FourPxCustomsIssue}.
 *
 * <p>Lo que sí aporta el tramo es el <b>sesgo</b>: {@link #isIncidentByDefault()} marca los dos
 * donde un código que no conocemos vale más tratarlo como problema que como hito, porque un hito
 * guardado le manda un correo a quien compró y nadie quiere enterarse por correo de que la aduana
 * china ha decomisado su pedido.
 */
public enum FourPxTrackSegment {

    /** {@code FPX_L} — primera milla: recogida de la mercancía en origen (13 códigos). */
    PRIMERA_MILLA('L', OrderStatus.FORWARDED, ShipmentPhase.EN_ALMACEN, false, "Recogida en origen",
            "Collected at origin", "Recolha na origem", "始发地揽收", "Enlèvement à l'origine", "Abholung am Ursprungsort",
            "Ritiro all'origine", "Opgehaald op de plaats van herkomst"),

    /** {@code FPX_C} — consolidación y salida del almacén de origen (89 códigos). */
    ALMACEN_DE_ORIGEN('C', OrderStatus.FORWARDED, ShipmentPhase.EN_ALMACEN, false, "En almacén de origen",
            "At origin warehouse", "No armazém de origem", "已到始发仓库", "À l'entrepôt d'origine", "Im Ursprungslager",
            "Nel magazzino di origine", "In het magazijn van herkomst"),

    /** {@code FPX_O} — salida del proveedor del país de origen (7 códigos). */
    SALIDA_DEL_PROVEEDOR('O', OrderStatus.FORWARDED, ShipmentPhase.EN_ALMACEN, false, "Salida del proveedor de origen",
            "Left the origin provider", "Saída do prestador de origem", "已离开始发服务商", "Départ du prestataire d'origine",
            "Beim Dienstleister am Ursprungsort abgegangen", "Uscita dal fornitore di origine",
            "Vertrokken bij de dienstverlener van herkomst"),

    /**
     * {@code FPX_Q} — aduana de EXPORTACIÓN, en China (18 códigos).
     *
     * <p>Tramo MIXTO: catorce de sus códigos son defectos de la declaración y cuatro son tránsito
     * normal. Marcado con sesgo a incidencia para que un código nuevo que no conozcamos lo vea primero
     * un administrador. Ver {@link FourPxCustomsIssue}.
     */
    ADUANA_DE_EXPORTACION('Q', OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO, true,
            "Retenido en la aduana de exportación", "Held at export customs", "Retido na alfândega de exportação",
            "出口海关扣留", "Retenu à la douane d'exportation", "Beim Ausfuhrzoll zurückgehalten",
            "Trattenuto alla dogana di esportazione", "Vastgehouden bij de exportdouane"),

    /** {@code FPX_F} — transporte terrestre China / Hong Kong (2 códigos). */
    TERRESTRE_EN_CHINA('F', OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO, false, "Transporte terrestre en origen",
            "Ground transport at origin", "Transporte terrestre na origem", "始发地陆运", "Transport routier à l'origine",
            "Landtransport am Ursprungsort", "Trasporto terrestre all'origine", "Wegvervoer in het land van herkomst"),

    /** {@code FPX_M} — línea principal, el vuelo (82 códigos). */
    LINEA_PRINCIPAL('M', OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO, false, "En tránsito internacional",
            "In international transit", "Em trânsito internacional", "国际运输中", "En transit international",
            "Im internationalen Transit", "In transito internazionale", "Internationaal onderweg"),

    /** {@code FPX_I} — aduana del país de destino (79 códigos). */
    ADUANA_DE_DESTINO('I', OrderStatus.SHIPPED, ShipmentPhase.EN_ADUANA, false, "En aduana de destino",
            "At destination customs", "Na alfândega de destino", "目的地清关中", "À la douane de destination",
            "Beim Zoll am Zielort", "Alla dogana di destinazione", "Bij de douane op de bestemming"),

    /** {@code FPX_D} — reparto en destino (135 códigos, el segmento más poblado). */
    REPARTO_EN_DESTINO('D', OrderStatus.SHIPPED, ShipmentPhase.EN_REPARTO, false, "En reparto", "Out for delivery",
            "Em distribuição", "派送中", "En cours de livraison", "In Zustellung", "In consegna", "Wordt bezorgd"),

    /** {@code FPX_S} — entregado: {@code FPX_S_OK} y {@code FPX_S_OKCC} (autorecogida). */
    ENTREGADO('S', OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO, false, "Entregado al destinatario",
            "Delivered to the recipient", "Entregue ao destinatário", "已送达收件人", "Livré au destinataire",
            "Dem Empfänger zugestellt", "Consegnato al destinatario", "Bezorgd bij de ontvanger"),

    /** {@code FPX_R} — devolución en curso (2 códigos). */
    DEVOLUCION('R', OrderStatus.SHIPPED, ShipmentPhase.DEVUELTO, false, "Devolución en curso", "Return in progress",
            "Devolução em curso", "退回中", "Retour en cours", "Rücksendung läuft", "Restituzione in corso",
            "Retour onderweg"),

    /**
     * {@code FPX_Y} — envío cerrado a mano o destruido por el proveedor (2 códigos).
     *
     * <p>Sus DOS códigos son incidencia: el paquete ya no va a llegar, y eso no se le cuenta al
     * comprador como un paso más del viaje — alguien tiene que decidir si se reenvía o se reembolsa.
     */
    CERRADO_O_DESTRUIDO('Y', OrderStatus.SHIPPED, ShipmentPhase.INCIDENCIA, true, "Envío cerrado o destruido en origen",
            "Shipment closed or destroyed at origin", "Envio encerrado ou destruído na origem", "货件已在始发地关闭或销毁",
            "Expédition close ou détruite à l'origine", "Sendung am Ursprungsort geschlossen oder vernichtet",
            "Spedizione chiusa o distrutta all'origine", "Zending gesloten of vernietigd op de plaats van herkomst");

    /** Prefijo que llevan todos sus códigos de trayectoria. */
    private static final String PREFIX = "FPX_";

    private final char letter;
    private final OrderStatus status;
    private final ShipmentPhase phase;
    private final boolean incidentByDefault;
    private final LocalizedText description;

    FourPxTrackSegment(char letter, OrderStatus status, ShipmentPhase phase, boolean incidentByDefault,
            String... translations) {
        this.letter = letter;
        this.status = status;
        this.phase = phase;
        this.incidentByDefault = incidentByDefault;
        this.description = new LocalizedText(translations);
    }

    public char letter() {
        return letter;
    }

    /** A qué estado del pedido corresponde este tramo. */
    public OrderStatus status() {
        return status;
    }

    /**
     * La fase del envío que declara este tramo. Es por tramo y no por código porque los 431 códigos no
     * están medidos: de {@code D} (reparto, 135 códigos) no se distingue «llegó al país» ni «punto de
     * recogida» hasta ver respuestas reales, así que todo el tramo cuenta como {@code EN_REPARTO}.
     */
    public ShipmentPhase phase() {
        return phase;
    }

    /**
     * ¿Un código de este tramo que no esté catalogado hay que tratarlo como problema?
     *
     * <p><b>No es «este tramo es una incidencia»</b>: eso lo decide el código completo en
     * {@link FourPxCustomsIssue#isIncident(String)}. Esto es el sesgo para lo desconocido, y está a
     * cierto solo en los dos tramos de excepción. El motivo de inclinarlo hacia el problema: un hito
     * guardado le manda un correo al comprador con el texto literal del transportista, así que
     * equivocarse hacia «que lo mire un administrador» cuesta un aviso de más, y equivocarse hacia el
     * otro lado le cuenta a quien compró que su paquete está retenido en la aduana china.
     */
    public boolean isIncidentByDefault() {
        return incidentByDefault;
    }

    /** Descripción del tramo, para cuando 4PX no manda texto del evento. */
    public String description() {
        return description.of(LocaleHolder.get());
    }

    /**
     * El tramo al que pertenece un código de trayectoria, o {@code null} si no tiene su forma.
     *
     * <p>Se lee la letra que va entre el prefijo y el segundo guion bajo: de {@code FPX_S_OKCC} sale la
     * {@code S}. Un código que no empiece por {@code FPX_} no es de esta tabla —su propia ficha de
     * ejemplo devuelve {@code "AA"}, que no coincide con ninguno de los 431, y hasta no ver una
     * respuesta real de producción no se sabe si es un ejemplo rancio o un segundo sistema de códigos—,
     * así que se devuelve {@code null} y quien llama decide qué hacer con él en vez de colarlo en un
     * tramo que no es.
     */
    public static FourPxTrackSegment from(String businessLinkCode) {
        if (businessLinkCode == null) {
            return null;
        }
        String codeText = businessLinkCode.trim().toUpperCase();
        if (!codeText.startsWith(PREFIX) || codeText.length() <= PREFIX.length()) {
            return null;
        }
        char letter = codeText.charAt(PREFIX.length());
        for (FourPxTrackSegment segment : values()) {
            if (segment.letter == letter) {
                return segment;
            }
        }
        return null;
    }
}
