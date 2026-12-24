package com.nx036.dropshipping.pricing.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.pricing.domain.model.PriceRule;

import java.util.UUID;

/**
 * Domain repository port for {@link PriceRule}. Implemented by an infrastructure
 * adapter bridging to Spring Data JPA. Distinct from the legacy Spring Data
 * interface in {@code infrastructure.persistence.repository}.
 */
public interface PriceRuleRepository extends BaseRepository<PriceRule, PriceRule, UUID> {
}
