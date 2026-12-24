package com.nx036.dropshipping.extras.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.extras.domain.model.IntelligenceAlert;

import java.util.List;
import java.util.UUID;

/**
 * Domain repository port for {@link IntelligenceAlert}. Implemented by an
 * infrastructure adapter bridging to Spring Data JPA. Distinct from the legacy
 * Spring Data interface in {@code infrastructure.persistence.repository}.
 */
public interface IntelligenceAlertRepository extends BaseRepository<IntelligenceAlert, IntelligenceAlert, UUID> {

    /** Lists the active alerts owned by the given user. */
    List<IntelligenceAlert> findActiveByUser(UUID userId);
}
