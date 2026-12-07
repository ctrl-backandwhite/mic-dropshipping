package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WarehouseServiceSettingEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/** Importe global (fila única, id = 1) de los servicios de almacén. */
public interface WarehouseServiceSettingRepository extends JpaRepository<WarehouseServiceSettingEntity, Short> {
}
