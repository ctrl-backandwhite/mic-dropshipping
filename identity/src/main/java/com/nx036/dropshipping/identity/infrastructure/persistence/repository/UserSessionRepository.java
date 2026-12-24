package com.nx036.dropshipping.identity.infrastructure.persistence.repository;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserSessionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Acceso a las sesiones/dispositivos conectados de los usuarios. */
public interface UserSessionRepository extends JpaRepository<UserSessionEntity, UUID> {

    List<UserSessionEntity> findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(UUID userId);

    boolean existsByIdAndRevokedAtIsNull(UUID id);

    Optional<UserSessionEntity> findByDeviceToken(String deviceToken);
}
