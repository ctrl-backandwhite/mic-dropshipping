package com.nx036.dropshipping.shipping.domain.enums;

/**
 * La clase de un bulto según lo que lleva: mercancía general o mercancía con batería.
 *
 * <p>Decide por qué línea del transportista puede viajar. Las líneas de carga general (普货) no admiten batería;
 * las 带电 admiten de todo pero cuestan más por kilo. Un pedido que mezcla las dos clases puede repartirse por
 * clase, cada bulto por la línea más barata que admite SU mercancía ({@code order_shipping_group}).
 *
 * <p>Se guarda por NOMBRE en {@code order_shipping_group.clase}: no cambiar los nombres ni el orden relativo
 * que usa el reparto (general primero, batería después).
 */
public enum ParcelClass {

    /** Bultos sin ninguna unidad con batería. */
    GENERAL,

    /** Bultos con al menos una unidad con batería. */
    BATERIA
}
