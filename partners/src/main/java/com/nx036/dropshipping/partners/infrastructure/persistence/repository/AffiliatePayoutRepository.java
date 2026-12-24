package com.nx036.dropshipping.partners.infrastructure.persistence.repository;

import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliatePayoutEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AffiliatePayoutRepository extends JpaRepository<AffiliatePayoutEntity, UUID> {

    List<AffiliatePayoutEntity> findByAffiliateIdOrderByCreatedAtDesc(UUID affiliateId);

    List<AffiliatePayoutEntity> findByStatusOrderByCreatedAtDesc(String status);

    boolean existsByAffiliateIdAndStatus(UUID affiliateId, String status);

    /** La fila bloqueada hasta el final de la transacción, con lo último confirmado. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select x from AffiliatePayoutEntity x where x.id = :id")
    Optional<AffiliatePayoutEntity> bloquea(@Param("id") UUID id);
}
