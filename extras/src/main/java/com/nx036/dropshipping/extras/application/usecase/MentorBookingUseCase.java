package com.nx036.dropshipping.extras.application.usecase;

import com.nx036.dropshipping.common.application.BaseUseCase;
import com.nx036.dropshipping.extras.domain.model.MentorBooking;

import java.util.List;
import java.util.UUID;

/** Use-case port for mentor bookings; operates on the {@link MentorBooking} domain model. */
public interface MentorBookingUseCase extends BaseUseCase<MentorBooking, MentorBooking, UUID> {

    /** Books a session for a learner against the mentor referenced by the model. */
    MentorBooking book(UUID learnerId, MentorBooking model);

    /** Lists the bookings made by a learner. */
    List<MentorBooking> findByLearner(UUID learnerId);
}
