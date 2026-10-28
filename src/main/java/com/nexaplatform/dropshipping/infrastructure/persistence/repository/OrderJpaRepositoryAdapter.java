package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CustomerOrderEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code OrderRepository} domain port. */
public interface OrderJpaRepositoryAdapter extends JpaRepository<CustomerOrderEntity, UUID> {

    Optional<CustomerOrderEntity> findByOrderNumber(String orderNumber);

    Optional<CustomerOrderEntity> findByTrackingNumber(String trackingNumber);

    List<CustomerOrderEntity> findByPartnerAppId(UUID partnerAppId);

    /**
     * Bandeja de incidencias de envío EN SERVIDOR: pedidos con el envío abandonado
     * ({@code fulfillmentFailedAt} puesto) y todavía sin guía ({@code trackingNumber} nulo), el más
     * reciente primero. Sustituye al {@code findAll()} que cargaba la tabla ENTERA de pedidos para
     * filtrarla en memoria: a volumen eso traía todos los pedidos para quedarse con un puñado.
     */
    Page<CustomerOrderEntity> findByFulfillmentFailedAtIsNotNullAndTrackingNumberIsNullOrderByFulfillmentFailedAtDesc(
            Pageable pageable);
}
