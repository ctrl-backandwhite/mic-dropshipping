package com.nx036.dropshipping.fulfillment.domain.repository;

import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipment;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Las uniones de pedidos en un solo paquete y lo que hace falta saber de su mercancía. */
public interface JointShipmentRepository {

    /**
     * Cómo va la compra de un pedido: cuántos paquetes entran al almacén, si todos van ya de camino y desde cuándo
     * (nulo si aún falta alguno).
     */
    record Goods(int parcels, boolean allOnTheMove, Instant onTheMoveSince) {
    }

    /**
     * Guarda una decisión nueva.
     *
     * @throws org.springframework.dao.DataIntegrityViolationException si alguno de los pedidos ya tiene otra vigente
     */
    JointShipment create(JointShipment joint);

    /** Actualiza el estado; una unión deshecha libera a sus pedidos. */
    void update(JointShipment joint);

    /** La decisión vigente del pedido, si la hay. */
    Optional<JointShipment> activeOf(UUID orderId);

    /**
     * Lo mismo, leído otra vez de la base: tras esperar un cerrojo, la copia que ya tenía la transacción puede estar
     * anticuada.
     */
    Optional<JointShipment> rereadActiveOf(UUID orderId);

    /** Las decisiones vigentes de varios pedidos, sin repetir. */
    List<JointShipment> activeOf(Collection<UUID> orderIds);

    List<JointShipment> withStatus(JointShipmentStatus status);

    /** Los pedidos de esos mismos compradores que aún podrían compartir paquete, por comprador y antigüedad. */
    List<UUID> candidatesOfTheBuyersOf(Collection<UUID> orderIds, String carrier);

    Goods goodsOf(UUID orderId);
}
