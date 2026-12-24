package com.nx036.dropshipping.extras.api.controller;

import com.nx036.dropshipping.extras.api.AcademyApi;
import com.nx036.dropshipping.extras.api.dto.in.BookingDtoIn;
import com.nx036.dropshipping.extras.api.dto.out.BookingDtoOut;
import com.nx036.dropshipping.extras.api.dto.out.CourseDtoOut;
import com.nx036.dropshipping.extras.api.dto.out.EnrollmentDtoOut;
import com.nx036.dropshipping.extras.api.dto.out.MentorDtoOut;
import com.nx036.dropshipping.extras.api.mapper.AcademyCourseDtoMapper;
import com.nx036.dropshipping.extras.api.mapper.AcademyEnrollmentDtoMapper;
import com.nx036.dropshipping.extras.api.mapper.MentorBookingDtoMapper;
import com.nx036.dropshipping.extras.api.mapper.MentorProfileDtoMapper;
import com.nx036.dropshipping.extras.application.usecase.AcademyCourseUseCase;
import com.nx036.dropshipping.extras.application.usecase.AcademyEnrollmentUseCase;
import com.nx036.dropshipping.extras.application.usecase.MentorBookingUseCase;
import com.nx036.dropshipping.extras.application.usecase.MentorProfileUseCase;
import com.nx036.dropshipping.partners.api.mapper.AffiliateDtoMapper;
import com.nx036.dropshipping.partners.application.usecase.AffiliateUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Academy, Mentors and Affiliates controller. Pure implementation of
 * {@link AcademyApi}: no routing/documentation annotations here (they live on the
 * interface), no business logic — injects the per-aggregate DtoMappers + use
 * cases and, for each endpoint, maps DtoIn -> domain -> use case -> DtoOut. The
 * me/* endpoints resolve the authenticated user id from the {@link Authentication}.
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AcademyController implements AcademyApi {

    private final AcademyCourseDtoMapper courseMapper;
    private final AcademyCourseUseCase courseUseCase;
    private final AcademyEnrollmentDtoMapper enrollmentMapper;
    private final AcademyEnrollmentUseCase enrollmentUseCase;
    private final MentorProfileDtoMapper mentorMapper;
    private final MentorProfileUseCase mentorUseCase;
    private final MentorBookingDtoMapper bookingMapper;
    private final MentorBookingUseCase bookingUseCase;
    private final AffiliateDtoMapper affiliateMapper;
    private final AffiliateUseCase affiliateUseCase;

    @Override
    public List<CourseDtoOut> courses(String locale, String level) {
        return courseMapper.toDtoOutList(courseUseCase.listPublished(locale, level));
    }

    @Override
    public CourseDtoOut course(String slug) {
        return courseMapper.toDtoOut(courseUseCase.getBySlug(slug));
    }

    @Override
    public EnrollmentDtoOut enroll(Authentication auth, UUID courseId) {
        UUID userId = UUID.fromString(auth.getName());
        return enrollmentMapper.toDtoOut(enrollmentUseCase.enroll(userId, courseId));
    }

    @Override
    public List<EnrollmentDtoOut> myEnrollments(Authentication auth) {
        UUID userId = UUID.fromString(auth.getName());
        return enrollmentMapper.toDtoOutList(enrollmentUseCase.findByUser(userId));
    }

    @Override
    public EnrollmentDtoOut updateProgress(Authentication auth, UUID id, Map<String, Number> body) {
        return enrollmentMapper.toDtoOut(enrollmentUseCase.updateProgress(UUID.fromString(auth.getName()), id, body));
    }

    @Override
    public List<MentorDtoOut> mentors() {
        return mentorMapper.toDtoOutList(mentorUseCase.listActive());
    }

    @Override
    public MentorDtoOut mentorDetail(UUID id) {
        return mentorMapper.toDtoOut(mentorUseCase.getById(id));
    }

    @Override
    public BookingDtoOut book(Authentication auth, BookingDtoIn req) {
        UUID userId = UUID.fromString(auth.getName());
        return bookingMapper.toDtoOut(bookingUseCase.book(userId, bookingMapper.toDomain(req)));
    }

    @Override
    public List<BookingDtoOut> myBookings(Authentication auth) {
        UUID userId = UUID.fromString(auth.getName());
        return bookingMapper.toDtoOutList(bookingUseCase.findByLearner(userId));
    }

}
