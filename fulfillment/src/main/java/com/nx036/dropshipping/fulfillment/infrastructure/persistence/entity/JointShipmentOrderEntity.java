package com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.util.UUID;

/**
 * Un pedido dentro de una unión. El índice único sobre {@code order_id} con {@code active} es lo que impide que dos
 * clics simultáneos metan el mismo pedido en dos paquetes.
 */
@Entity
@Table(name = "joint_shipment_order")
@IdClass(JointShipmentOrderEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class JointShipmentOrderEntity {

    @Id
    @Column(name = "joint_shipment_id", columnDefinition = "uuid")
    private UUID jointShipmentId;

    @Id
    @Column(name = "order_id", columnDefinition = "uuid")
    private UUID orderId;

    @Column(nullable = false)
    private int position;

    /** Falso cuando la unión se deshizo: el pedido vuelve a poder juntarse o salir solo. */
    @Column(nullable = false)
    private boolean active;

    /** Clave compuesta. */
    public record Key(UUID jointShipmentId, UUID orderId) implements Serializable {
    }
}
