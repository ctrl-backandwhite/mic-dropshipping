package com.nx036.dropshipping.pricing.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.pricing.domain.model.PriceRule;
import com.nx036.dropshipping.pricing.domain.repository.PriceRuleRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PriceRuleEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.mapper.PriceRuleEntityMapper;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PriceRuleJpaRepositoryAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link PriceRuleRepository} domain port
 * on top of Spring Data JPA. {@code findAll} returns ALL rules (active and inactive) ordered by
 * position so the admin list can show — and reactivate — deactivated rules.
 */
@Repository
@RequiredArgsConstructor
public class PriceRuleRepositoryImpl implements PriceRuleRepository {

    private final PriceRuleEntityMapper priceRuleEntityMapper;
    private final PriceRuleJpaRepositoryAdapter priceRuleJpaRepositoryAdapter;

    @Override
    public PriceRule save(PriceRule model) {
        PriceRuleEntity entity = priceRuleJpaRepositoryAdapter.save(priceRuleEntityMapper.toEntity(model));
        return priceRuleEntityMapper.toDomain(entity);
    }

    /**
     * Alta en lote. Sin este método se caía al {@code default} del puerto, que devuelve 0 sin escribir:
     * el sembrado de reglas de precio creía haberlas insertado y no insertaba ninguna.
     */
    @Override
    public int saveAll(List<PriceRule> models) {
        models.forEach(this::save);
        return models.size();
    }

    @Override
    public List<PriceRule> findAll() {
        return priceRuleEntityMapper.toDomainList(priceRuleJpaRepositoryAdapter.findAllByOrderByPositionAsc());
    }

    @Override
    public PriceRule update(PriceRule model) {
        return this.save(model);
    }

    @Override
    public PriceRule getById(UUID id) {
        return priceRuleJpaRepositoryAdapter.findById(id).map(priceRuleEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        priceRuleJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return priceRuleJpaRepositoryAdapter.existsById(id);
    }
}
