package com.nx036.dropshipping.orders.application.port;

import java.util.Map;

/**
 * Aviso a las aplicaciones de los socios de que un pedido ha cambiado.
 */
public interface OrderWebhooks {

    /**
     * Publica el evento a quien esté suscrito.
     *
     * @param eventType tipo de evento ({@code order.created}, {@code order.paid}…)
     * @param eventId   identificador del pedido
     * @param data      cuerpo del aviso
     */
    void publish(String eventType, String eventId, Map<String, Object> data);
}
