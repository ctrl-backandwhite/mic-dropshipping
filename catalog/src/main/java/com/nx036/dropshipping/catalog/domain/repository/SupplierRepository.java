package com.nx036.dropshipping.catalog.domain.repository;

import com.nx036.dropshipping.catalog.domain.model.Supplier;
import com.nx036.dropshipping.common.domain.repository.BaseRepository;

import java.util.UUID;

/**
 * Domain repository port for {@link Supplier}. Implemented by an infrastructure
 * adapter bridging to Spring Data JPA. Distinct from the legacy Spring Data
 * interface in {@code infrastructure.persistence.repository}.
 */
public interface SupplierRepository extends BaseRepository<Supplier, Supplier, UUID> {
}
