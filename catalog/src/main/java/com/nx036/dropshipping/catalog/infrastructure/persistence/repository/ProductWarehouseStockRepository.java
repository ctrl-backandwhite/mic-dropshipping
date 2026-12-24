package com.nx036.dropshipping.catalog.infrastructure.persistence.repository;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductWarehouseStockEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProductWarehouseStockRepository extends JpaRepository<ProductWarehouseStockEntity, UUID> {
    List<ProductWarehouseStockEntity> findByProduct_Id(UUID productId);
}
