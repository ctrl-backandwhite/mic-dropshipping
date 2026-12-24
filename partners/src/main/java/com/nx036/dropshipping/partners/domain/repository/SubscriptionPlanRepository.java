package com.nx036.dropshipping.partners.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.partners.domain.model.SubscriptionPlan;

import java.util.UUID;

/**
 * Domain repository port for {@link SubscriptionPlan}. Implemented by an
 * infrastructure adapter that bridges to Spring Data JPA. Distinct from the
 * legacy Spring Data interface in {@code infrastructure.persistence.repository}.
 */
public interface SubscriptionPlanRepository extends BaseRepository<SubscriptionPlan, SubscriptionPlan, UUID> {
}
