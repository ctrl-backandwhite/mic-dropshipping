package com.nx036.dropshipping.catalog.domain.repository;

import com.nx036.dropshipping.catalog.domain.model.Warehouse;
import com.nx036.dropshipping.common.domain.repository.BaseRepository;

import java.util.List;
import java.util.UUID;

/**
 * Domain repository port for {@link Warehouse}. Implemented by an infrastructure
 * adapter bridging to Spring Data JPA. Distinct from the legacy Spring Data
 * interface in {@code infrastructure.persistence.repository}.
 */
public interface WarehouseRepository extends BaseRepository<Warehouse, Warehouse, UUID> {

    /** Lists the active warehouses ordered by country. */
    List<Warehouse> findActive();
}
