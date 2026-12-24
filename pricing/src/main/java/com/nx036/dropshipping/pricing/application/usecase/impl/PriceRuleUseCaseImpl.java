package com.nx036.dropshipping.pricing.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.pricing.application.mapper.PriceRuleUpdateMapper;
import com.nx036.dropshipping.pricing.application.usecase.PriceRuleUseCase;
import com.nx036.dropshipping.pricing.domain.enums.PricingErrorCode;
import com.nx036.dropshipping.pricing.domain.model.PriceRule;
import com.nx036.dropshipping.pricing.domain.repository.PriceRuleRepository;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pricing-rule use case. Operates on the {@link PriceRule} model and delegates persistence to the domain port.
 *
 * <p>Cada cambio de regla vacía, tras el commit, las cachés con precio y las reglas de margen de TODAS las
 * réplicas ({@link CrossReplicaPriceInvalidation#invalidateEverywhereAfterCommit()}). Antes solo se vaciaba la
 * réplica que atendía la petición: en PRE, con dos réplicas, una regla nueva tardó unos 7 minutos en verse en la
 * otra (16-dic-2026). Tampoco se vaciaba la portada, que lleva precios dentro.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PriceRuleUseCaseImpl implements PriceRuleUseCase {

    private final PriceRuleRepository priceRuleRepository;
    private final PriceRuleUpdateMapper priceRuleUpdateMapper;
    private final CrossReplicaPriceInvalidation invalidation;

    @Override
    @Transactional
    public PriceRule save(PriceRule model) {
        PriceRule saved = priceRuleRepository.save(model);
        invalidation.invalidateEverywhereAfterCommit();
        log.info("::> [PRICING] Price rule created id={}", saved.getId());
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PriceRule> findAll() {
        return priceRuleRepository.findAll();
    }

    @Override
    @Transactional(readOnly = true)
    public PriceRule getById(UUID id) {
        return requireById(id);
    }

    /**
     * Carga la regla o lanza 404. Sin anotar a propósito: es la que usan las mutaciones de esta misma clase.
     * Llamar al método público desde dentro se salta el proxy de Spring, así que su {@code @Transactional} no
     * llegaría a aplicarse (java:S6809); la anotación queda solo en el punto de entrada.
     */
    private PriceRule requireById(UUID id) {
        PriceRule model = priceRuleRepository.getById(id);
        if (Objects.isNull(model)) {
            throw new NotFoundException(PricingErrorCode.PRICE_RULE_NOT_FOUND).because(String.valueOf(id));
        }
        return model;
    }

    @Override
    @Transactional
    public PriceRule update(PriceRule model, UUID id) {
        PriceRule existing = requireById(id);
        priceRuleUpdateMapper.updateFromModel(model, existing);
        PriceRule saved = priceRuleRepository.update(existing);
        invalidation.invalidateEverywhereAfterCommit();
        log.info("::> [PRICING] Price rule updated id={}", id);
        return saved;
    }

    @Override
    @Transactional
    public PriceRule toggle(UUID id) {
        PriceRule existing = requireById(id);
        existing.setActive(!existing.isActive());
        PriceRule saved = priceRuleRepository.update(existing);
        invalidation.invalidateEverywhereAfterCommit();
        log.info("::> [PRICING] Price rule {} -> active={}", id, saved.isActive());
        return saved;
    }

    @Override
    @Transactional
    public PriceRule setActive(UUID id, boolean active) {
        PriceRule existing = requireById(id);
        existing.setActive(active);
        PriceRule saved = priceRuleRepository.update(existing);
        invalidation.invalidateEverywhereAfterCommit();
        log.info("::> [PRICING] Price rule {} -> active={}", id, saved.isActive());
        return saved;
    }

    @Override
    @Transactional
    public void delete(UUID id) {
        requireById(id);
        priceRuleRepository.delete(id);
        invalidation.invalidateEverywhereAfterCommit();
        log.info("::> [PRICING] Price rule deleted id={}", id);
    }
}
