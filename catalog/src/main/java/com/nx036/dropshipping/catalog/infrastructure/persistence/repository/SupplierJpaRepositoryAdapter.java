package com.nx036.dropshipping.catalog.infrastructure.persistence.repository;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/** Spring Data JPA adapter backing the {@code SupplierRepository} domain port. */
public interface SupplierJpaRepositoryAdapter extends JpaRepository<SupplierEntity, UUID> {
}
