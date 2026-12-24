package com.nx036.dropshipping.shipping.domain.enums;

/**
 * Por qué una cotización de envío no ofrece ningún canal.
 *
 * <p>Existe para que el comprador lea la causa y no solo «sin envío»: un producto sin partida
 * arancelaria lo arregla el equipo de catálogo, mientras que «ninguna línea admite esta mercancía» lo
 * arregla quitando un producto de la cesta. El front traduce el nombre de la constante a sus ocho
 * idiomas; el nombre es el contrato, así que no se renombra una constante ya publicada.
 */
public enum NoShippingReason {

    /** Algún producto de la cesta no tiene partida arancelaria: sin ella no se puede declarar en aduana. */
    PRODUCTO_SIN_PARTIDA,

    /** Ningún canal contratado admite, a la vez, esta mercancía, su batería y este destino. */
    SIN_CANAL_ADMISIBLE
}
