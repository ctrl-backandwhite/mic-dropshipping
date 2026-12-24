package com.nx036.dropshipping.partners.infrastructure.persistence.repository;

import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code AffiliateRepository} domain port. */
public interface AffiliateJpaRepositoryAdapter extends JpaRepository<AffiliateEntity, UUID> {

    Optional<AffiliateEntity> findByUser_Id(UUID userId);

    /**
     * Eagerly fetch the user so admin row mapping works outside the service transaction.
     * DROP-643: admin/operator accounts are never affiliates — excluded defensively.
     */
    @Query("select a from AffiliateEntity a join fetch a.user u "
            + "where u.role <> com.nx036.dropshipping.identity.domain.enums.UserRole.ADMIN "
            + "and u.role <> com.nx036.dropshipping.identity.domain.enums.UserRole.OPERATOR "
            + "order by a.earningsUsdCents desc")
    List<AffiliateEntity> findAllWithUser();

    /** La fila bloqueada hasta el final de la transacción, con lo último confirmado. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select x from AffiliateEntity x where x.id = :id")
    Optional<AffiliateEntity> bloquea(@Param("id") UUID id);
}
