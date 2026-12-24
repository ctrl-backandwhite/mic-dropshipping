package com.nx036.dropshipping.orders.infrastructure.persistence.repository;

import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<CustomerOrderEntity, UUID> {
    Optional<CustomerOrderEntity> findByOrderNumber(String orderNumber);

    List<CustomerOrderEntity> findByPartnerAppId(UUID partnerAppId);

    /** Orden reutilizable del mismo carrito (mismo idem) aún sin pagar, para no duplicar. */
    Optional<CustomerOrderEntity> findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(UUID userId,
            String idempotencyKey, Collection<OrderStatus> statuses);

    /** El pedido que ya creó esa tienda conectada con esa referencia suya, si lo hay. */
    Optional<CustomerOrderEntity> findFirstByShopConnectionIdAndExternalOrderId(UUID shopConnectionId,
            String externalOrderId);

    /** Pone en fila las peticiones con la misma clave hasta el final de la transacción. */
    @Query(value = "SELECT CAST(pg_advisory_xact_lock(hashtextextended(:clave, 0)) AS text)", nativeQuery = true)
    String awaitTurn(@Param("clave") String clave);

    /** Si el pedido es de esa persona. */
    boolean existsByIdAndUserId(UUID id, UUID userId);
}
