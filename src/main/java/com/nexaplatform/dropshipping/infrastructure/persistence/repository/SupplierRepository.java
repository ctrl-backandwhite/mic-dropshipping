package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SupplierRepository extends JpaRepository<SupplierEntity, UUID> {
    Optional<SupplierEntity> findBySourceAndExternalId(String source, String externalId);

    Optional<SupplierEntity> findFirstByNameIgnoreCase(String name);

    /**
     * El proveedor cuyo nombre CHINO es ese, para poder cambiar la marca que llega de 1688 —que es
     * el nombre de la fábrica, en chino— por el latino que ya tenemos guardado.
     */
    Optional<SupplierEntity> findFirstByNameZh(String nameZh);
}
