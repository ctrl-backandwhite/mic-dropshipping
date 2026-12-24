package com.nx036.dropshipping.shipping.domain.model;

import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;

/**
 * Cómo viaja una clase de bultos de un pedido DIVIDIDO: por qué línea de qué transportista y a qué precio.
 *
 * <p>Solo existen en pedidos que mezclan mercancía general y con batería y se enviaron por dos líneas del mismo
 * transportista. El pedido sin plan dividido no tiene ninguno y viaja entero por su
 * {@code shippingChannelCode}, que en un pedido dividido es el canal del grupo GENERAL.
 *
 * @param amountCents lo que cuesta el porte de ESE grupo en céntimos USD, antes de subvención y derechos
 */
public record OrderShippingGroup(ParcelClass itemClass, String carrier, String channelCode, String channelName,
        int amountCents) {
}
