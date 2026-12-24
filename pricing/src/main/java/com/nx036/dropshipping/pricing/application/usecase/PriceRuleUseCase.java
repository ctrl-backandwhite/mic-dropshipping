package com.nx036.dropshipping.pricing.application.usecase;

import com.nx036.dropshipping.common.application.BaseUseCase;
import com.nx036.dropshipping.pricing.domain.model.PriceRule;

import java.util.UUID;

/** Use-case port for pricing rules; operates on the {@link PriceRule} domain model. */
public interface PriceRuleUseCase extends BaseUseCase<PriceRule, PriceRule, UUID> {

    /** Flips the active state of a rule (activate/deactivate) and returns the updated model. */
    PriceRule toggle(UUID id);

    /** Sets the active state of a rule to a specific value (bulk activate/deactivate). */
    PriceRule setActive(UUID id, boolean active);
}
