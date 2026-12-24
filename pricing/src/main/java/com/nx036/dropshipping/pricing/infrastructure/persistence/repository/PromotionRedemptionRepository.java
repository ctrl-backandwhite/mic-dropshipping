package com.nx036.dropshipping.pricing.infrastructure.persistence.repository;

import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionRedemptionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/** Canjes de cupones. */
public interface PromotionRedemptionRepository extends JpaRepository<PromotionRedemptionEntity, UUID> {

    /** Cuántas veces ha canjeado ESTA persona ESTE cupón: es el tope por usuario. */
    long countByPromotionIdAndUserId(UUID promotionId, UUID userId);

    boolean existsByPromotionIdAndOrderId(UUID promotionId, UUID orderId);

    /** Los canjes que dejó un pedido (uno por cupón aplicado). */
    List<PromotionRedemptionEntity> findByOrderId(UUID orderId);
}
