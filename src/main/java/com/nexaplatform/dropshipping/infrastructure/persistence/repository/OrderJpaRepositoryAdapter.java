package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CustomerOrderEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code OrderRepository} domain port. */
public interface OrderJpaRepositoryAdapter extends JpaRepository<CustomerOrderEntity, UUID> {

    @Query("SELECT o.id FROM CustomerOrderEntity o WHERE o.status IN :statuses")
    List<UUID> findIdsByStatusIn(@Param("statuses") Collection<OrderStatus> statuses);

    Optional<CustomerOrderEntity> findByOrderNumber(String orderNumber);

    Optional<CustomerOrderEntity> findByTrackingNumber(String trackingNumber);

    List<CustomerOrderEntity> findByPartnerAppId(UUID partnerAppId);

    /** Los pedidos de un usuario, por el índice {@code idx_customer_order_user_id}. */
    List<CustomerOrderEntity> findByUserId(UUID userId);

    /**
     * Bandeja de incidencias de envío EN SERVIDOR: pedidos con el envío abandonado
     * ({@code fulfillmentFailedAt} puesto) y todavía sin guía ({@code trackingNumber} nulo), el más
     * reciente primero. Sustituye al {@code findAll()} que cargaba la tabla ENTERA de pedidos para
     * filtrarla en memoria: a volumen eso traía todos los pedidos para quedarse con un puñado.
     */
    Page<CustomerOrderEntity> findByFulfillmentFailedAtIsNotNullAndTrackingNumberIsNullOrderByFulfillmentFailedAtDesc(
            Pageable pageable);
}
