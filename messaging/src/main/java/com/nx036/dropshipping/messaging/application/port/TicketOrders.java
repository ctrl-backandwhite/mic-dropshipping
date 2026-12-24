package com.nx036.dropshipping.messaging.application.port;

import java.util.UUID;

/** Lo único que el soporte necesita saber de un pedido: si es de quien abre el ticket. Lo responde el módulo de pedidos. */
public interface TicketOrders {

    boolean belongsTo(UUID orderId, UUID userId);
}
