package com.nx036.dropshipping.identity.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.identity.domain.model.User;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain repository port for the {@link User} aggregate root. Implemented by an
 * infrastructure adapter bridging to Spring Data JPA. Distinct from the legacy
 * Spring Data interface of the same simple name in
 * {@code infrastructure.persistence.repository} (different package). Re-declares
 * the finders the auth/admin use cases need on top of the base CRUD contract.
 */
public interface UserRepository extends BaseRepository<User, User, UUID> {

    /** Look up a user by its (normalized) email. */
    Optional<User> findByEmail(String email);

    /** Look up a user by its pending activation code. */

    /** Whether a user with the given email already exists. */
    boolean existsByEmail(String email);

    /**
     * Reserva un intento de activación de forma atómica; {@code false} si ya no quedan para el código vigente o para la
     * ventana de 24 h de la cuenta.
     */
    boolean reserveActivationAttempt(UUID id, int maxPerCode, int maxAlDia);

    /** Reserva un intento del código de baja; {@code false} si no quedan. */
    boolean reserveDeletionAttempt(UUID id, int maxPerCode, int maxAlDia);

    void resetDeletionAttempts(UUID id);

    /** All users, newest first, used by the admin listing. */
    @Override
    List<User> findAll();
}
