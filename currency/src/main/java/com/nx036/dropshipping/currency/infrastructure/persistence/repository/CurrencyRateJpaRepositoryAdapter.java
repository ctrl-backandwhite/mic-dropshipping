package com.nx036.dropshipping.currency.infrastructure.persistence.repository;

import com.nx036.dropshipping.currency.infrastructure.persistence.entity.CurrencyRateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code CurrencyRateRepository} domain port. */
public interface CurrencyRateJpaRepositoryAdapter extends JpaRepository<CurrencyRateEntity, UUID> {

    List<CurrencyRateEntity> findByActiveTrueOrderByCodeAsc();

    Optional<CurrencyRateEntity> findByCodeIgnoreCase(String code);
}
