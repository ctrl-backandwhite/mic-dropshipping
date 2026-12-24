package com.nx036.dropshipping.partners.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.partners.application.mapper.SubscriptionPlanUpdateMapper;
import com.nx036.dropshipping.partners.application.usecase.SubscriptionPlanUseCase;
import com.nx036.dropshipping.partners.domain.enums.PartnerErrorCode;
import com.nx036.dropshipping.partners.domain.model.SubscriptionPlan;
import com.nx036.dropshipping.partners.domain.repository.SubscriptionPlanRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Subscription plan use-case implementation. Works on the domain model and
 * delegates persistence to the {@link SubscriptionPlanRepository} port.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionPlanUseCaseImpl implements SubscriptionPlanUseCase {

    private final SubscriptionPlanRepository subscriptionPlanRepository;
    private final SubscriptionPlanUpdateMapper subscriptionPlanUpdateMapper;

    @Override
    @Transactional
    public SubscriptionPlan save(SubscriptionPlan model) {
        log.debug("::> [BILLING] Creating plan code={}", model.getCode());
        return subscriptionPlanRepository.save(model);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubscriptionPlan> findAll() {
        return subscriptionPlanRepository.findAll();
    }

    @Override
    @Transactional(readOnly = true)
    public SubscriptionPlan getById(UUID id) {
        return requireById(id);
    }

    /**
     * Carga el plan o lanza 404. Sin anotar a propósito: es la que usan {@code update} y {@code delete}.
     * Llamar al método público desde dentro se salta el proxy de Spring y su {@code @Transactional} no
     * llegaría a aplicarse (java:S6809); la anotación queda solo en el punto de entrada.
     */
    private SubscriptionPlan requireById(UUID id) {
        SubscriptionPlan model = subscriptionPlanRepository.getById(id);
        if (Objects.isNull(model)) {
            throw new NotFoundException(PartnerErrorCode.PLAN_NOT_FOUND).because(String.valueOf(id));
        }
        return model;
    }

    @Override
    @Transactional
    public SubscriptionPlan update(SubscriptionPlan model, UUID id) {
        SubscriptionPlan existing = requireById(id);
        subscriptionPlanUpdateMapper.updateFromModel(model, existing);
        log.debug("::> [BILLING] Updating plan id={}", id);
        return subscriptionPlanRepository.update(existing);
    }

    @Override
    @Transactional
    public void delete(UUID id) {
        requireById(id);
        log.debug("::> [BILLING] Deleting plan id={}", id);
        subscriptionPlanRepository.delete(id);
    }
}
