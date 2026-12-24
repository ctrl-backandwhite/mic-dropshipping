package com.nx036.dropshipping.catalog.domain.repository;

import com.nx036.dropshipping.catalog.domain.model.WarehouseStock;
import com.nx036.dropshipping.common.domain.repository.BaseRepository;

import java.util.List;
import java.util.UUID;

/**
 * Domain repository port for per-warehouse product stock rows
 * ({@link WarehouseStock}). Implemented by an infrastructure adapter bridging to
 * Spring Data JPA. Distinct from the legacy Spring Data interface in
 * {@code infrastructure.persistence.repository}.
 */
public interface ProductWarehouseStockRepository extends BaseRepository<WarehouseStock, WarehouseStock, UUID> {

    /** Lists the per-warehouse stock rows of a product. */
    List<WarehouseStock> findByProductId(UUID productId);
}
