package com.nx036.dropshipping.extras.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.domain.enums.ExtrasErrorCode;
import com.nx036.dropshipping.extras.domain.model.MentorProfile;
import com.nx036.dropshipping.extras.domain.repository.MentorProfileRepository;
import com.nx036.dropshipping.extras.infrastructure.persistence.entity.MentorProfileEntity;
import com.nx036.dropshipping.extras.infrastructure.persistence.mapper.MentorProfileEntityMapper;
import com.nx036.dropshipping.extras.infrastructure.persistence.repository.MentorProfileJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link MentorProfileRepository} domain
 * port on top of Spring Data JPA. Owns the persistence-only concern of resolving
 * the {@code user} relation from the flattened {@code userId} on a managed entity.
 * {@code findActive} preserves the legacy storefront contract (active mentors
 * ordered by creation date, descending).
 */
@Repository
@RequiredArgsConstructor
public class MentorProfileRepositoryImpl implements MentorProfileRepository {

    private final MentorProfileEntityMapper mentorProfileEntityMapper;
    private final MentorProfileJpaRepositoryAdapter mentorProfileJpaRepositoryAdapter;
    private final UserRepository userRepository;

    @Override
    public MentorProfile save(MentorProfile model) {
        MentorProfileEntity entity = resolveEntity(model);
        applyModel(entity, model);
        MentorProfileEntity saved = mentorProfileJpaRepositoryAdapter.save(entity);
        return mentorProfileEntityMapper.toDomain(saved);
    }

    @Override
    public List<MentorProfile> findActive() {
        return mentorProfileEntityMapper
                .toDomainList(mentorProfileJpaRepositoryAdapter.findByActiveTrueOrderByCreatedAtDesc());
    }

    @Override
    public MentorProfile update(MentorProfile model) {
        return this.save(model);
    }

    @Override
    public MentorProfile getById(UUID id) {
        return mentorProfileJpaRepositoryAdapter.findById(id).map(mentorProfileEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        mentorProfileJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return mentorProfileJpaRepositoryAdapter.existsById(id);
    }

    /** Loads the managed entity for an existing id, or starts a fresh one for inserts. */
    private MentorProfileEntity resolveEntity(MentorProfile model) {
        if (model.getId() != null) {
            return mentorProfileJpaRepositoryAdapter.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(ExtrasErrorCode.MENTOR_NOT_FOUND));
        }
        return new MentorProfileEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving the user relation. */
    private void applyModel(MentorProfileEntity entity, MentorProfile model) {
        // Campos escalares vía MapStruct; la relación user se resuelve abajo (condicional, requiere lookup).
        mentorProfileEntityMapper.updateEntity(entity, model);
        if (model.getUserId() != null) {
            entity.setUser(userRepository.findById(model.getUserId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND)));
        }
    }
}
