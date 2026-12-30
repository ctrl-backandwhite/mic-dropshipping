package com.nx036.dropshipping.fulfillment.domain.enums;

/** Por qué un pedido va a salir en más de un paquete. */
public enum SplitReason {

    /** Lleva batería y mercancía general, y cada una sale por su línea. Lo decide el reparto, no el comprador. */
    BATTERY,
    /** Pasa del peso máximo por bulto. */
    WEIGHT,
    /** Pasa del valor que se puede declarar en un bulto. */
    VALUE,
    /** Pasa de las unidades que admite un bulto. */
    UNITS
}
