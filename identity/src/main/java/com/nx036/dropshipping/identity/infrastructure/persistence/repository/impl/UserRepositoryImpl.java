package com.nx036.dropshipping.identity.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.mapper.UserEntityMapper;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link UserRepository} domain port on
 * top of Spring Data JPA. Bridges to the legacy Spring Data interface of the
 * same simple name (referenced by its fully-qualified name to avoid the clash).
 * For existing ids it loads the managed entity first and copies the mutable
 * fields onto it, so JPA auditing and untouched columns are preserved (mirrors
 * {@code CategoryRepositoryImpl}). {@code findAll} preserves the admin-list
 * ordering (newest first).
 */
@Repository
public class UserRepositoryImpl implements UserRepository {

    private final UserEntityMapper userEntityMapper;
    private final com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository userJpaRepository;

    /**
     * The legacy Spring Data {@code UserRepository} is injected {@code @Lazy} on
     * purpose: Spring Data detects this adapter ({@code UserRepositoryImpl}) as the
     * custom-implementation fragment of the same-named JPA repository, so eager
     * constructor injection forms a {@code userRepository ↔ userRepositoryImpl}
     * cycle whose resolution is bean-ordering dependent. A lazy proxy breaks it
     * deterministically without changing runtime behaviour.
     */
    public UserRepositoryImpl(UserEntityMapper userEntityMapper,
            @Lazy com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository userJpaRepository) {
        this.userEntityMapper = userEntityMapper;
        this.userJpaRepository = userJpaRepository;
    }

    @Override
    public User save(User model) {
        UserEntity entity = resolveEntity(model);
        applyModel(entity, model);
        UserEntity saved = userJpaRepository.save(entity);
        return userEntityMapper.toDomain(saved);
    }

    @Override
    public User update(User model) {
        return this.save(model);
    }

    @Override
    public List<User> findAll() {
        return userJpaRepository.findAll().stream()
                .sorted(Comparator.comparing(UserEntity::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(userEntityMapper::toDomain).toList();
    }

    @Override
    public User getById(UUID id) {
        return userJpaRepository.findById(id).map(userEntityMapper::toDomain).orElse(null);
    }

    @Override
    public Optional<User> findByEmail(String email) {
        return userJpaRepository.findByEmail(email).map(userEntityMapper::toDomain);
    }

    @Override
    public boolean existsByEmail(String email) {
        return userJpaRepository.existsByEmail(email);
    }

    @Override
    public boolean existsById(UUID id) {
        return userJpaRepository.existsById(id);
    }

    @Override
    public void delete(UUID id) {
        userJpaRepository.deleteById(id);
    }

    /** Loads the managed entity for an existing id, or starts a fresh one for inserts. */
    @Override
    public boolean reserveActivationAttempt(UUID id, int maxPerCode, int maxAlDia) {
        Instant now = Instant.now();
        return userJpaRepository.reserveActivationAttempt(id, maxPerCode, maxAlDia, now,
                now.minus(1, ChronoUnit.DAYS)) == 1;
    }

    @Override
    public boolean reserveDeletionAttempt(UUID id, int maxPerCode, int maxAlDia) {
        Instant now = Instant.now();
        return userJpaRepository.reserveDeletionAttempt(id, maxPerCode, maxAlDia, now,
                now.minus(1, ChronoUnit.DAYS)) == 1;
    }

    @Override
    public void resetDeletionAttempts(UUID id) {
        userJpaRepository.resetDeletionAttempts(id);
    }

    private UserEntity resolveEntity(User model) {
        if (model.getId() != null) {
            return userJpaRepository.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
        }
        return new UserEntity();
    }

    /** Copies the mutable model fields onto the managed entity (audit untouched). */
    private void applyModel(UserEntity entity, User model) {
        // Campos escalares seguros vía MapStruct; auditoría y marketingOptOut quedan intactos.
        userEntityMapper.updateEntity(entity, model);

        // Campos sensibles con manejo especial: se aplican manualmente para no perder su semántica
        // (credenciales y rol no deben quedar a merced del auto-mapeo).
        entity.setPasswordHash(model.getPasswordHash());
        entity.setRole(model.getRole());
    }
}
