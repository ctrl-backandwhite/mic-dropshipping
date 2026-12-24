package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;

import java.util.List;

/**
 * El plan de envío DIVIDIDO de un pedido: qué canal lleva cada clase de bultos.
 *
 * <p>Nace de una opción {@link ShippingOption#isMixed() mixta} al cotizar y se guarda en el pedido como sus
 * {@link OrderShippingGroup grupos}; la aduana y la emisión de guías lo leen de ahí. Un pedido que viaja junto no
 * tiene plan ({@code null} en quien lo lleva): no hay nada que dividir.
 *
 * @param carrier        el transportista común a las dos líneas (el régimen fiscal es suyo)
 * @param generalChannel   línea de los bultos sin batería
 * @param batteryChannel   línea de los bultos con batería
 */
public record ShippingPlan(String carrier, String generalChannel, String batteryChannel) {

    /** El plan de una opción mixta; {@code null} si la opción es una línea normal (envío junto). */
    public static ShippingPlan de(ShippingOption option) {
        if (option == null || !option.isMixed()) {
            return null;
        }
        return new ShippingPlan(option.carrier(), option.components().get(0).code(), option.components().get(1).code());
    }

    /** El plan guardado en un pedido; {@code null} si no tiene los dos grupos (envío junto, o pedido anterior). */
    public static ShippingPlan de(List<OrderShippingGroup> groups) {
        if (groups == null || groups.size() != 2) {
            return null;
        }
        OrderShippingGroup general = ofClass(groups, ParcelClass.GENERAL);
        OrderShippingGroup battery = ofClass(groups, ParcelClass.BATERIA);
        if (general == null || battery == null) {
            return null;
        }
        return new ShippingPlan(general.carrier(), general.channelCode(), battery.channelCode());
    }

    private static OrderShippingGroup ofClass(List<OrderShippingGroup> groups, ParcelClass itemClass) {
        return groups.stream().filter(g -> g.itemClass() == itemClass).findFirst().orElse(null);
    }

    /** El canal de una clase de bultos. */
    public String channelOf(ParcelClass itemClass) {
        return itemClass == ParcelClass.BATERIA ? batteryChannel : generalChannel;
    }
}
