package com.nx036.dropshipping.extras.application.usecase;

import com.nx036.dropshipping.common.application.BaseUseCase;
import com.nx036.dropshipping.extras.domain.model.AcademyEnrollment;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Use-case port for academy enrollments; operates on the {@link AcademyEnrollment} domain model. */
public interface AcademyEnrollmentUseCase extends BaseUseCase<AcademyEnrollment, AcademyEnrollment, UUID> {

    /** Enrolls a user in a course, returning the existing enrollment if one already exists. */
    AcademyEnrollment enroll(UUID userId, UUID courseId);

    /** Lists the enrollments owned by a user. */
    List<AcademyEnrollment> findByUser(UUID userId);

    /** Updates the progress of an enrollment, completing it when it reaches 100%. */
    AcademyEnrollment updateProgress(UUID userId, UUID id, Map<String, Number> body);
}
