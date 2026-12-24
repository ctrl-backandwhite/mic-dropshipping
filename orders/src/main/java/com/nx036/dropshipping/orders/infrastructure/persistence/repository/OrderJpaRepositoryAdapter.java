package com.nx036.dropshipping.orders.infrastructure.persistence.repository;

import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code OrderRepository} domain port. */
public interface OrderJpaRepositoryAdapter extends JpaRepository<CustomerOrderEntity, UUID> {

    /** El pedido con {@code SELECT ... FOR UPDATE}: serializa cobrarlo y cancelarlo a la vez. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM CustomerOrderEntity o WHERE o.id = :id")
    Optional<CustomerOrderEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT o.id FROM CustomerOrderEntity o WHERE o.status IN :statuses")
    List<UUID> findIdsByStatusIn(@Param("statuses") Collection<OrderStatus> statuses);

    @Query("SELECT o.id FROM CustomerOrderEntity o WHERE o.userId = :userId AND o.status IN :statuses")
    List<UUID> findIdsByUserIdAndStatusIn(@Param("userId") UUID userId,
            @Param("statuses") Collection<OrderStatus> statuses);

    /** Los más antiguos primero: la caducidad avanza por orden de edad y un lote acotado no se queda con los nuevos. */
    @Query("SELECT o.id FROM CustomerOrderEntity o WHERE o.status IN :statuses AND o.createdAt < :limite "
            + "ORDER BY o.createdAt ASC")
    List<UUID> findIdsByStatusInAndCreatedAtBefore(@Param("statuses") Collection<OrderStatus> statuses,
            @Param("limite") Instant limite, Pageable pageable);

    /**
     * De esos pedidos, los que alguna vez movieron dinero: un pago SUCCEEDED/REFUNDED o un movimiento del
     * monedero que no fallara. El cobro con saldo en el checkout no deja fila en {@code payment}, solo el
     * movimiento del monedero: sin mirarlo, un pedido pagado con saldo y cancelado después parecería «nunca
     * cobrado» y desaparecería del historial de quien pagó.
     */
    @Query("""
            SELECT o.id FROM CustomerOrderEntity o WHERE o.id IN :ids AND (
              EXISTS (SELECT 1 FROM PaymentEntity p WHERE p.orderId = o.id AND p.status IN :pagados)
              OR EXISTS (SELECT 1 FROM WalletTransactionEntity w WHERE w.orderId = o.id AND w.status <> 'FAILED'))
            """)
    List<UUID> findIdsWithMoneyMoved(@Param("ids") Collection<UUID> ids,
            @Param("pagados") Collection<PaymentStatus> paidOnes);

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
