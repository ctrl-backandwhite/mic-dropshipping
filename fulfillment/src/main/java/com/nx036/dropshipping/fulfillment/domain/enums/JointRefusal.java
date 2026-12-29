package com.nx036.dropshipping.fulfillment.domain.enums;

/** Por qué no se puede juntar o separar unos pedidos. */
public enum JointRefusal {
    /** El interruptor está apagado. */
    DISABLED,
    /** Alguno cambió, ya no caben juntos u otra petición se adelantó. */
    NOT_POSSIBLE,
    /** La guía común ya existe. */
    ALREADY_ISSUED,
    ORDER_NOT_FOUND
}
