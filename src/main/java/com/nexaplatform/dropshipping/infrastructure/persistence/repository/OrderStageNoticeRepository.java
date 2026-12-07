package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderStageNoticeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

/** Registro de los avisos del camino al almacén ya enviados, uno por (pedido, etapa). */
public interface OrderStageNoticeRepository extends JpaRepository<OrderStageNoticeEntity, OrderStageNoticeEntity.Key> {

    /**
     * Reserva el aviso de esta etapa: devuelve 1 si lo reservó ahora y 0 si ya estaba. Es un
     * {@code INSERT … ON CONFLICT DO NOTHING} porque marcar «enviado» o «recibido» puede repetirse o llegar
     * desde dos réplicas a la vez, y el segundo no puede ni fallar ni avisar.
     */
    @Modifying
    @Query(value = "INSERT INTO order_stage_notice (order_id, stage, created_at) VALUES (:orderId, :stage, NOW())"
            + " ON CONFLICT (order_id, stage) DO NOTHING", nativeQuery = true)
    int reserve(@Param("orderId") UUID orderId, @Param("stage") String stage);
}
