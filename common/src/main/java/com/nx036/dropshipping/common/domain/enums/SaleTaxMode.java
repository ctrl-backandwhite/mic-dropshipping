package com.nx036.dropshipping.common.domain.enums;

/** Qué pasa con el IVA de una venta según el país. */
public enum SaleTaxMode {

    /** Va dentro de los precios que se enseñan: nadie lo vuelve a sumar. */
    INCLUDED,

    /** No se cobra aquí: el comprador lo paga al recibir. Se avisa y se estima, fuera del total. */
    ON_DELIVERY,

    /** País sin tipo configurado o al que no se envía. */
    NONE
}
