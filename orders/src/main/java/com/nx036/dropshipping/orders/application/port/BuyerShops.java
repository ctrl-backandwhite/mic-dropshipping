package com.nx036.dropshipping.orders.application.port;

import java.util.Optional;
import java.util.UUID;

/**
 * Tienda conectada de un comprador, para poner su nombre en el pedido.
 */
public interface BuyerShops {

    /** Nombre de la última tienda que conectó, o vacío si no tiene ninguna. */
    Optional<String> latestShopHandle(UUID userId);
}
