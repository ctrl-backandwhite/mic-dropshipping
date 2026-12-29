package com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository;

import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.JointShipmentOrderEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Los pedidos de cada unión. */
public interface JointShipmentOrderJpaRepository
        extends
            JpaRepository<JointShipmentOrderEntity, JointShipmentOrderEntity.Key> {

    Optional<JointShipmentOrderEntity> findByOrderIdAndActiveTrue(UUID orderId);

    List<JointShipmentOrderEntity> findByOrderIdInAndActiveTrue(Collection<UUID> orderIds);

    List<JointShipmentOrderEntity> findByJointShipmentIdOrderByPositionAsc(UUID jointShipmentId);
}
