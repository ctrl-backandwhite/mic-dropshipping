package com.nx036.dropshipping.catalog.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.catalog.domain.model.Warehouse;
import com.nx036.dropshipping.catalog.domain.repository.WarehouseRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.WarehouseEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.WarehouseEntityMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.WarehouseJpaRepositoryAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link WarehouseRepository} domain port
 * on top of Spring Data JPA. {@code findActive} preserves the legacy storefront
 * contract (active warehouses ordered by country).
 */
@Repository
@RequiredArgsConstructor
public class WarehouseRepositoryImpl implements WarehouseRepository {

    private final WarehouseEntityMapper warehouseEntityMapper;
    private final WarehouseJpaRepositoryAdapter warehouseJpaRepositoryAdapter;

    @Override
    public Warehouse save(Warehouse model) {
        WarehouseEntity entity = warehouseJpaRepositoryAdapter.save(warehouseEntityMapper.toEntity(model));
        return warehouseEntityMapper.toDomain(entity);
    }

    /**
     * Actualiza un almacén ya existente. Sin este método se caía al {@code default} de
     * {@link com.nx036.dropshipping.common.domain.repository.BaseRepository}, que devuelve {@code null}
     * SIN escribir nada: editar un almacén desde el admin no guardaba y el caso de uso devolvía null.
     * La entidad ya lleva id, así que {@code save} de JPA hace merge.
     */
    @Override
    public Warehouse update(Warehouse model) {
        return save(model);
    }

    @Override
    public List<Warehouse> findActive() {
        return warehouseEntityMapper.toDomainList(warehouseJpaRepositoryAdapter.findByActiveTrueOrderByCountryAsc());
    }

    @Override
    public List<Warehouse> findAll() {
        return warehouseEntityMapper.toDomainList(warehouseJpaRepositoryAdapter.findAll());
    }

    @Override
    public Warehouse getById(UUID id) {
        return warehouseJpaRepositoryAdapter.findById(id).map(warehouseEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        warehouseJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return warehouseJpaRepositoryAdapter.existsById(id);
    }
}
