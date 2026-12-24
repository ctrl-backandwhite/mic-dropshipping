package com.nx036.dropshipping.extras.infrastructure.persistence.repository;

import com.nx036.dropshipping.extras.infrastructure.persistence.entity.IntelligenceAlertEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code IntelligenceAlertRepository} domain port. */
public interface IntelligenceAlertJpaRepositoryAdapter extends JpaRepository<IntelligenceAlertEntity, UUID> {

    List<IntelligenceAlertEntity> findByUser_IdAndActiveTrue(UUID userId);
}
