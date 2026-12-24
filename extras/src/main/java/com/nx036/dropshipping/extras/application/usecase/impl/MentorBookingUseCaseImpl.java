package com.nx036.dropshipping.extras.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.application.usecase.MentorBookingUseCase;
import com.nx036.dropshipping.extras.domain.enums.ExtrasErrorCode;
import com.nx036.dropshipping.extras.domain.model.MentorBooking;
import com.nx036.dropshipping.extras.domain.repository.MentorBookingRepository;
import com.nx036.dropshipping.extras.domain.repository.MentorProfileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Mentor-booking use case. Operates on the {@link MentorBooking} model and
 * delegates persistence to the domain port. Holds the logic that used to live in
 * {@code AcademyController}: validating the mentor, stamping the learner/ownership
 * and the initial {@code REQUESTED} status, and listing the current user's
 * bookings. Bookings are scoped to the authenticated learner.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MentorBookingUseCaseImpl implements MentorBookingUseCase {

    private final MentorBookingRepository mentorBookingRepository;
    private final MentorProfileRepository mentorProfileRepository;

    @Override
    @Transactional
    public MentorBooking book(UUID learnerId, MentorBooking model) {
        if (!mentorProfileRepository.existsById(model.getMentorId())) {
            throw new NotFoundException(ExtrasErrorCode.MENTOR_NOT_FOUND);
        }
        MentorBooking toSave = model.withLearnerId(learnerId).withStatus("REQUESTED");
        return mentorBookingRepository.save(toSave);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MentorBooking> findByLearner(UUID learnerId) {
        return mentorBookingRepository.findByLearnerId(learnerId);
    }
}
