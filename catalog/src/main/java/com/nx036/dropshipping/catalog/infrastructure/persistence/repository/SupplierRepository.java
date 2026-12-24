package com.nx036.dropshipping.catalog.infrastructure.persistence.repository;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SupplierRepository extends JpaRepository<SupplierEntity, UUID> {
    Optional<SupplierEntity> findBySourceAndExternalId(String source, String externalId);

    Optional<SupplierEntity> findFirstByNameIgnoreCase(String name);

    /**
     * Los proveedores cuyo nombre CHINO es ese: para cambiar la marca que llega de 1688 —que es el nombre de
     * la fábrica— por el latino ya guardado, y para no duplicar un proveedor que ya se romanizó.
     */
    List<SupplierEntity> findByNameZh(String nameZh);
}
