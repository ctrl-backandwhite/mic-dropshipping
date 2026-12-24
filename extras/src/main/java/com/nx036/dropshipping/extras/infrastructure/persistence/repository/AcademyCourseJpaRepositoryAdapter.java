package com.nx036.dropshipping.extras.infrastructure.persistence.repository;

import com.nx036.dropshipping.extras.infrastructure.persistence.entity.AcademyCourseEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code AcademyCourseRepository} domain port. */
public interface AcademyCourseJpaRepositoryAdapter extends JpaRepository<AcademyCourseEntity, UUID> {

    List<AcademyCourseEntity> findByPublishedTrueOrderByCreatedAtDesc();

    Optional<AcademyCourseEntity> findBySlug(String slug);
}
