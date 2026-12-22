package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.AffiliateCommissionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AffiliateCommissionRepository extends JpaRepository<AffiliateCommissionEntity, UUID> {

    Optional<AffiliateCommissionEntity> findByConversionId(UUID conversionId);

    List<AffiliateCommissionEntity> findByAffiliateIdOrderByCreatedAtDesc(UUID affiliateId);

    List<AffiliateCommissionEntity> findByStatus(String status);

    /** Aprobadas que todavía no van en ninguna solicitud de pago. */
    List<AffiliateCommissionEntity> findByAffiliateIdAndStatusAndPayoutIdIsNull(UUID affiliateId, String status);

    List<AffiliateCommissionEntity> findByPayoutIdAndStatus(UUID payoutId, String status);

    @Query("""
            select c from AffiliateCommissionEntity c
             where c.status = 'PENDING'
               and exists (select 1 from AffiliateConversionEntity v, CustomerOrderEntity o
                            where v.id = c.conversionId and o.id = v.orderId and o.deliveredAt < :limite)
            """)
    List<AffiliateCommissionEntity> pendientesEntregadasAntesDe(@Param("limite") Instant limite);
}
