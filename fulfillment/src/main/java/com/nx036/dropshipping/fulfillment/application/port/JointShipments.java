package com.nx036.dropshipping.fulfillment.application.port;

import com.nx036.dropshipping.orders.domain.model.Order;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Lo que emitir, seguir y registrar un envío necesita saber de los pedidos que comparten paquete. */
public interface JointShipments {

    /** Qué hacer con un pedido al que le toca la guía. */
    enum Kind {
        /** Sale solo, como siempre. */
        ALONE,
        /** Todavía no: espera a otro pedido, o su guía la emite el principal. */
        WAIT,
        /** Emite ahora la guía común con el pedido compuesto. */
        TOGETHER
    }

    /** {@code order} es el pedido compuesto que se manda al transportista; nulo si no sale junto a otros. */
    record Turn(Kind kind, Order order) {

        public static final Turn ALONE = new Turn(Kind.ALONE, null);
        public static final Turn WAIT = new Turn(Kind.WAIT, null);
    }

    /**
     * Decide qué hacer con el pedido, con sus filas bloqueadas hasta el final de la transacción: nadie puede juntarlo,
     * separarlo ni cancelarlo mientras se emite su guía.
     */
    Turn turnOf(Order order);

    /** La guía común del pedido principal ya existe. */
    void issued(UUID hostOrderId);

    /** El pedido del que cuelga la guía de este, si la comparte y no es él mismo. */
    Optional<UUID> hostOf(UUID orderId);

    /** Los pedidos que comparten paquete con este, él incluido y el principal primero; solo él si viaja solo. */
    List<UUID> sharingParcelWith(UUID orderId);

    /** Deshace las uniones que ya no pueden salir: un pedido cancelado o el plazo vencido. */
    void sweep();

    /** Nadie comparte paquete: cada pedido sale solo. */
    JointShipments NONE = new JointShipments() {

        @Override
        public Turn turnOf(Order order) {
            return Turn.ALONE;
        }

        @Override
        public void issued(UUID hostOrderId) {
            // Sin uniones no hay nada que cerrar.
        }

        @Override
        public Optional<UUID> hostOf(UUID orderId) {
            return Optional.empty();
        }

        @Override
        public List<UUID> sharingParcelWith(UUID orderId) {
            return List.of(orderId);
        }

        @Override
        public void sweep() {
            // Sin uniones no hay nada que revisar.
        }
    };
}
