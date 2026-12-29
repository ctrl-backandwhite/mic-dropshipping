package com.nx036.dropshipping.fulfillment.domain.enums;

/** Por qué un pedido va a salir en más de un paquete. */
public enum SplitReason {

    /** El comprador eligió el envío dividido: batería por una línea y el resto por otra. */
    BUYER_CHOICE,
    /** Pasa del peso máximo por bulto. */
    WEIGHT,
    /** Pasa del valor que se puede declarar en un bulto. */
    VALUE,
    /** Pasa de las unidades que admite un bulto. */
    UNITS
}
