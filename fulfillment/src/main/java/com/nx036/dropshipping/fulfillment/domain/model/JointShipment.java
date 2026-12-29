package com.nx036.dropshipping.fulfillment.domain.model;

import com.nx036.dropshipping.fulfillment.domain.enums.JointDissolveReason;
import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
import lombok.Builder;
import lombok.With;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * La decisión sobre varios pedidos del mismo comprador y dirección: que viajen en un solo paquete o que no.
 *
 * <p>{@code orderIds} lleva primero el pedido principal ({@code hostOrderId}), del que cuelga la guía. Los costes van en
 * céntimos de dólar y son los estimados al decidir.
 */
@With
@Builder
public record JointShipment(UUID id, UUID hostOrderId, List<UUID> orderIds, JointShipmentStatus status,
        String channelCode, Instant deadlineAt, int weightGrams, int declaredValueCents, int separateCostCents,
        int jointCostCents, JointDissolveReason dissolveReason) {

    /** Lo que se ahorra la tienda; nunca se devuelve ni se cobra al comprador. */
    public int savingsCents() {
        return Math.max(0, separateCostCents - jointCostCents);
    }
}
