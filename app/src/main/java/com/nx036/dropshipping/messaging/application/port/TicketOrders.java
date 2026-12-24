package com.nx036.dropshipping.messaging.application.port;

import java.util.UUID;

/** Lo único que el soporte necesita saber de un pedido: si existe. Lo responde el módulo de pedidos. */
public interface TicketOrders {

    boolean exists(UUID orderId);
}
