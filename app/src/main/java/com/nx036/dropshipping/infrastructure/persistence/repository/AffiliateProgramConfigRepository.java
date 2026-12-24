package com.nx036.dropshipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.infrastructure.persistence.entity.AffiliateProgramConfigEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AffiliateProgramConfigRepository extends JpaRepository<AffiliateProgramConfigEntity, UUID> {

    Optional<AffiliateProgramConfigEntity> findFirstByOrderByCreatedAtAsc();
}
