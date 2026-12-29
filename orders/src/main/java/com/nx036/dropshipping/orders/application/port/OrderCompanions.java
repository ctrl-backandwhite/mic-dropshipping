package com.nx036.dropshipping.orders.application.port;

import java.util.List;
import java.util.UUID;

/** Con qué otros pedidos del mismo comprador viaja uno en el mismo paquete. */
public interface OrderCompanions {

    /**
     * @param orderNumbers los otros pedidos del paquete; vacío si viaja solo
     * @param silent       el aviso al comprador lo manda otro pedido del paquete, que ya nombra a todos
     */
    record Companions(List<String> orderNumbers, boolean silent) {

        public static final Companions NONE = new Companions(List.of(), false);

        /** El número de pedido con el que se nombra el paquete en un aviso: el suyo y los que lo acompañan. */
        public String nameWith(String orderNumber) {
            return orderNumbers.isEmpty() ? orderNumber : orderNumber + " + " + String.join(" + ", orderNumbers);
        }
    }

    /** Solo cuando la guía común ya existe: antes de eso, la unión todavía puede deshacerse. */
    Companions of(UUID orderId);

    /** Todos los pedidos viajan solos. */
    OrderCompanions NONE = orderId -> Companions.NONE;
}
