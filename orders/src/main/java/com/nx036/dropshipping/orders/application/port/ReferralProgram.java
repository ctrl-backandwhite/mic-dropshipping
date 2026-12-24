package com.nx036.dropshipping.orders.application.port;

import java.util.UUID;

/**
 * Lo que un pedido necesita del programa de afiliados: el descuento de quien llega recomendado y la comisión de la venta.
 */
public interface ReferralProgram {

    /** Descuento en céntimos por venir recomendado; cero si no le corresponde. */
    long referralDiscountCents(UUID userId, long subtotalCents);

    /** Apunta la comisión de un pedido recién hecho. */
    void onOrderPlaced(UUID orderId, UUID userId, long subtotalCents, String currency);

    /** Anula la comisión de un pedido cancelado o reembolsado. */
    void rejectForOrder(UUID orderId);
}
