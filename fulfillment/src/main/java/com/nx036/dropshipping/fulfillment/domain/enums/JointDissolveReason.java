package com.nx036.dropshipping.fulfillment.domain.enums;

/** Por qué se deshizo una unión de pedidos antes de emitir su guía. Se guarda por nombre. */
public enum JointDissolveReason {

    /** Uno de los pedidos se canceló, se reembolsó o ya salió por su cuenta. */
    ORDER_GONE,
    /** Pasó el plazo y la mercancía de alguno seguía sin ir camino del almacén. */
    DEADLINE,
    /** Al ir a emitir, ya no cabían en un solo bulto admisible (peso, valor, línea o datos de aduana). */
    DOES_NOT_FIT,
    /** Un administrador la deshizo. */
    BY_ADMIN
}
