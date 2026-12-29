package com.nx036.dropshipping.fulfillment.application.port;

import com.nx036.dropshipping.fulfillment.domain.enums.SplitReason;
import com.nx036.dropshipping.orders.domain.model.Order;

import java.util.Optional;

/** Cómo saldría un pedido con su transportista, sin emitir ninguna guía. */
public interface ParcelPlanner {

    /**
     * En cuántos bultos saldría, cuánto pesa lo que se factura, qué valor declara el bulto que más declara y cuánto
     * cuesta (tarifa guardada más arancel, en céntimos de dólar).
     */
    record ParcelPlan(int parcels, int weightGrams, int billableGrams, int largestValueCents, int costCents) {
    }

    /** El plan del pedido, o vacío si hoy no podría salir: canal, mercancía, datos de aduana o tarifa. */
    Optional<ParcelPlan> planOf(Order order);

    /** Por qué el pedido va a salir en más de un paquete; vacío si va en uno. */
    Optional<SplitReason> splitReasonOf(Order order);

    /** Lo que cobra el almacén por preparar en un bulto los paquetes que llegan, en céntimos de dólar. */
    int warehouseCents(int incomingParcels);

    /** El nombre del transportista que planifica, tal como se guarda en el pedido. */
    String name();
}
