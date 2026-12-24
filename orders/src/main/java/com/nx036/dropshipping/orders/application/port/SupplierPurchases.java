package com.nx036.dropshipping.orders.application.port;

import com.nx036.dropshipping.orders.domain.model.Order;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Lo que un pedido necesita de la compra al proveedor: planificarla al cobrarse, retirarla al cancelarse y saber por dónde va.
 *
 * <p>Se llama dentro de la transacción del pedido: si la compra falla, el pedido tampoco cambia.
 */
public interface SupplierPurchases {

    /** Deja apuntadas las compras de un pedido cobrado; no repite las que ya existan. */
    void planPurchases(Order order);

    /** Retira lo que aún no se ha comprado y devuelve cuántas compras eran. */
    int cancelUnbought(UUID orderId, String reason);

    /** Cancela una compra concreta. */
    void cancelPurchase(UUID purchaseId, String reason);

    /** El pedido al que pertenece una compra. */
    UUID orderIdOf(UUID purchaseId);

    /** ¿Se ha comprado ya algo de este pedido? */
    boolean anyBought(UUID orderId);

    /** De estos pedidos, los que ya tienen algo comprado; en una sola consulta. */
    Set<UUID> ordersAlreadyBought(Collection<UUID> orderIds);

    /** Etapa del tramo hasta el almacén que ve el comprador, con el nombre que usa la API. */
    Optional<String> buyerStageOf(UUID orderId);
}
