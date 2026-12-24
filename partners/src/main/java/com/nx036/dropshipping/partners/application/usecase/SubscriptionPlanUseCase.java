package com.nx036.dropshipping.partners.application.usecase;

import com.nx036.dropshipping.common.application.BaseUseCase;
import com.nx036.dropshipping.partners.domain.model.SubscriptionPlan;

import java.util.UUID;

/**
 * Use-case port for subscription plans. Operates purely on the
 * {@link SubscriptionPlan} domain model.
 */
public interface SubscriptionPlanUseCase extends BaseUseCase<SubscriptionPlan, SubscriptionPlan, UUID> {
}
