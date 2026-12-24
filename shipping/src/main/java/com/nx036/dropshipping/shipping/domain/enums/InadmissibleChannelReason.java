package com.nx036.dropshipping.shipping.domain.enums;

/**
 * Por qué un pedido, o uno de sus bultos, no puede salir por el canal con el que se cobró.
 *
 * <p>Lo lee el panel (para pintar el aviso) y el registro de incidencias (para que quien lo mire sepa
 * qué corregir sin abrir el código). El nombre de la constante es el contrato con el front.
 */
public enum InadmissibleChannelReason {

    /** El pedido no anota qué transportista lo lleva: es un pedido anterior a la columna, o uno roto. */
    SIN_TRANSPORTISTA,

    /** El pedido no anota por qué canal se cobró el envío. */
    SIN_CANAL,

    /** El transportista que va a emitir la guía no es el que cobró el porte. */
    TRANSPORTISTA_DISTINTO,

    /** Alguna línea apunta a un producto que ya no está en el catálogo: no se puede comprobar qué lleva. */
    PRODUCTO_NO_LOCALIZABLE,

    /** El contrato del canal no admite esta mercancía: partida, batería, producto sin partida o canal sin regla. */
    MERCANCIA_NO_ADMITIDA,

    /** El valor declarado del bulto supera (o no alcanza) lo que el transportista acepta en ese país. */
    VALOR_FUERA_DEL_TOPE
}
