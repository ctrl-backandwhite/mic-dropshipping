package com.nexaplatform.dropshipping.application.usecase.impl;

import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.mapper.PriceRuleUpdateMapper;
import com.nexaplatform.dropshipping.application.usecase.PriceRuleUseCase;
import com.nexaplatform.dropshipping.domain.model.PriceRule;
import com.nexaplatform.dropshipping.domain.repository.PriceRuleRepository;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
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
 * réplicas ({@link InvalidacionDePreciosEntreReplicas#invalidarEnTodasTrasCommit()}). Antes solo se vaciaba la
 * réplica que atendía la petición: en PRE, con dos réplicas, una regla nueva tardó unos 7 minutos en verse en la
 * otra (16-dic-2026). Tampoco se vaciaba la portada, que lleva precios dentro.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PriceRuleUseCaseImpl implements PriceRuleUseCase {

    private final PriceRuleRepository priceRuleRepository;
    private final PriceRuleUpdateMapper priceRuleUpdateMapper;
    private final InvalidacionDePreciosEntreReplicas invalidacion;

    @Override
    @Transactional
    public PriceRule save(PriceRule model) {
        PriceRule saved = priceRuleRepository.save(model);
        invalidacion.invalidarEnTodasTrasCommit();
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
            throw new NotFoundException("Price rule not found: " + id);
        }
        return model;
    }

    @Override
    @Transactional
    public PriceRule update(PriceRule model, UUID id) {
        PriceRule existing = requireById(id);
        priceRuleUpdateMapper.updateFromModel(model, existing);
        PriceRule saved = priceRuleRepository.update(existing);
        invalidacion.invalidarEnTodasTrasCommit();
        log.info("::> [PRICING] Price rule updated id={}", id);
        return saved;
    }

    @Override
    @Transactional
    public PriceRule toggle(UUID id) {
        PriceRule existing = requireById(id);
        existing.setActive(!existing.isActive());
        PriceRule saved = priceRuleRepository.update(existing);
        invalidacion.invalidarEnTodasTrasCommit();
        log.info("::> [PRICING] Price rule {} -> active={}", id, saved.isActive());
        return saved;
    }

    @Override
    @Transactional
    public PriceRule setActive(UUID id, boolean active) {
        PriceRule existing = requireById(id);
        existing.setActive(active);
        PriceRule saved = priceRuleRepository.update(existing);
        invalidacion.invalidarEnTodasTrasCommit();
        log.info("::> [PRICING] Price rule {} -> active={}", id, saved.isActive());
        return saved;
    }

    @Override
    @Transactional
    public void delete(UUID id) {
        requireById(id);
        priceRuleRepository.delete(id);
        invalidacion.invalidarEnTodasTrasCommit();
        log.info("::> [PRICING] Price rule deleted id={}", id);
    }
}
