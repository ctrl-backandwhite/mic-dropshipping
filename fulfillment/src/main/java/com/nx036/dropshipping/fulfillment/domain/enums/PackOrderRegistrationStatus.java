package com.nx036.dropshipping.fulfillment.domain.enums;

/**
 * En qué punto está el registro, por API, del pedido de consolidación/reempaquetado en Yunfulfillment.
 *
 * <p>Se guarda por NOMBRE: renombrar una constante rompe las filas ya escritas.
 */
public enum PackOrderRegistrationStatus {

    /**
     * Detectado como listo por el cron y a la espera de que un admin pulse «Enviar». NO hay nada en
     * Yunfulfillment: el cron nunca envía.
     */
    PENDING,

    /** La llamada al almacén está en vuelo. Reserva el pedido: nadie más la repite mientras tanto. */
    SUBMITTING,

    /** Creada en el almacén como borrador ({@code verify=0}): existe, pero no ha pasado a revisión. */
    DRAFT,

    /** Creada y enviada a revisión ({@code verify=1}): el almacén ya tiene las instrucciones. */
    REGISTERED,

    /** El almacén rechazó la orden o hubo un fallo conocido. NO se reintenta solo: botón «Reintentar». */
    FAILED,

    /**
     * No se sabe si el almacén creó la orden (se cortó la conexión tras enviarla). Antes de volver a
     * crear se consulta su lista: crear a ciegas arriesga una orden duplicada.
     */
    UNCERTAIN,

    /**
     * Descartado por el admin. Si la orden existía en el almacén, se anuló allí. El cron no lo vuelve a
     * detectar mientras no se borre el registro.
     */
    CANCELLED;

    /**
     * ¿El almacén YA tiene (o puede tener) una orden para este pedido?
     *
     * <p>Mientras sea cierto el fichero .xls manual no debe incluirlo: subirlo sería registrar el mismo
     * YT dos veces.
     */
    public boolean blocksManualExport() {
        return this == SUBMITTING || this == DRAFT || this == REGISTERED || this == UNCERTAIN;
    }
}
