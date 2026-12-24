package com.nx036.dropshipping.orders.application.port;

import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.orders.domain.model.Order;

import java.util.Optional;

/**
 * Lo que cobrar un pedido necesita saber del transportista que lo llevará.
 */
public interface OrderCarriers {

    /** ¿El comprador paga los impuestos al recibirlo, en vez de haberlos pagado ya en la tienda? */
    boolean paysTaxesOnDelivery(Order order);

    /** Régimen fiscal del transportista en ese país; vacío si no se sabe quién es. */
    Optional<TaxMode> taxModeOf(String carrier, String country);
}
