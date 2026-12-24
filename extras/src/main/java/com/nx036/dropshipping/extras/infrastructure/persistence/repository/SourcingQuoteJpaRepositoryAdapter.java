package com.nx036.dropshipping.extras.infrastructure.persistence.repository;

import com.nx036.dropshipping.extras.infrastructure.persistence.entity.SourcingQuoteEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code SourcingQuoteRepository} domain port. */
public interface SourcingQuoteJpaRepositoryAdapter extends JpaRepository<SourcingQuoteEntity, UUID> {

    List<SourcingQuoteEntity> findByRequest_IdOrderByPriceUsdCentsAsc(UUID requestId);
}
