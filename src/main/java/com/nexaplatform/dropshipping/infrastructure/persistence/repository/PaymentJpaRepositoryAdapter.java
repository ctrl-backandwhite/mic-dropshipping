package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PaymentEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code PaymentRepository} domain port. */
public interface PaymentJpaRepositoryAdapter extends JpaRepository<PaymentEntity, UUID> {

    /** El pago con {@code SELECT ... FOR UPDATE}: serializa las confirmaciones concurrentes del mismo pago. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PaymentEntity p WHERE p.id = :id")
    Optional<PaymentEntity> findByIdForUpdate(@Param("id") UUID id);

    Optional<PaymentEntity> findByIdempotencyKey(String idempotencyKey);

    Optional<PaymentEntity> findByProviderAndProviderRef(String provider, String providerRef);

    List<PaymentEntity> findByUser_IdOrderByCreatedAtDesc(UUID userId);

    List<PaymentEntity> findByOrderIdOrderByCreatedAtDesc(UUID orderId);

    /** Proyección de la moneda de liquidación (sin cargar el usuario lazy) — para la factura. */
    @Query("SELECT p.settlementCurrency FROM PaymentEntity p WHERE p.orderId = :orderId ORDER BY p.createdAt DESC")
    List<String> findSettlementCurrenciesByOrderId(@Param("orderId") UUID orderId);
}
