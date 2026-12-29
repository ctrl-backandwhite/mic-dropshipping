package com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository;

import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.JointShipmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Uniones de pedidos y la búsqueda de los que podrían juntarse. */
public interface JointShipmentJpaRepository extends JpaRepository<JointShipmentEntity, UUID> {

    List<JointShipmentEntity> findByStatus(JointShipmentStatus status);

    /**
     * Los pedidos que aún podrían compartir paquete, de los compradores de {@code orderIds}: pagados, sin guía, sin
     * envío abandonado, de ese transportista y sin decisión vigente. El resto de condiciones (dirección, peso, valor,
     * línea) necesita las líneas del pedido y se mira después.
     */
    @Query(value = """
            SELECT o.id
              FROM customer_order o
             WHERE o.user_id IN (SELECT b.user_id FROM customer_order b WHERE b.id IN (:orderIds))
               AND o.status IN ('PAID', 'FORWARDED')
               AND o.tracking_number IS NULL
               AND o.fulfillment_failed_at IS NULL
               AND upper(trim(o.shipping_carrier)) = :carrier
               AND NOT EXISTS (SELECT 1 FROM joint_shipment_order m WHERE m.order_id = o.id AND m.active)
               AND NOT EXISTS (SELECT 1 FROM order_shipment s WHERE s.order_id = o.id)
             ORDER BY o.user_id, o.created_at, o.id
            """, nativeQuery = true)
    List<UUID> candidatesOfTheBuyersOf(@Param("orderIds") Collection<UUID> orderIds, @Param("carrier") String carrier);
}
