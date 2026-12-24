package com.nx036.dropshipping.customs.infrastructure.persistence.repository;

import com.nx036.dropshipping.customs.infrastructure.persistence.entity.WarehouseServiceSettingEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/** Importe global (fila única, id = 1) de los servicios de almacén. */
public interface WarehouseServiceSettingRepository extends JpaRepository<WarehouseServiceSettingEntity, Short> {
}
