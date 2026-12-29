package com.nx036.dropshipping.fulfillment.domain.enums;

/** En qué punto está la decisión de mandar varios pedidos en un solo paquete. Se guarda por nombre. */
public enum JointShipmentStatus {

    /** Un administrador los juntó y aún no hay guía. */
    JOINED,
    /** Un administrador decidió que cada uno salga por su cuenta: no se vuelve a proponer ni se retiene. */
    SEPARATE,
    /** La guía común ya existe. */
    ISSUED,
    /** La unión se deshizo antes de emitir la guía: cada pedido sigue por su cuenta. */
    DISSOLVED
}
