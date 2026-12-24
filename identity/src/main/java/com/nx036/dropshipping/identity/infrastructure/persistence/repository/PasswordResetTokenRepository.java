package com.nx036.dropshipping.identity.infrastructure.persistence.repository;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.PasswordResetTokenEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetTokenEntity, UUID> {
    Optional<PasswordResetTokenEntity> findByTokenHash(String tokenHash);

    /**
     * La solicitud más reciente del usuario que sigue sin consumir y lleva código (las anteriores a la v204 no),
     * BLOQUEADA hasta el final de la transacción ({@code SELECT … FOR UPDATE}). Sin el bloqueo, varias
     * confirmaciones simultáneas leían el mismo contador de intentos y lo subían a la vez: se probaban decenas de
     * códigos con una solicitud que solo admite cinco.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PasswordResetTokenEntity> findFirstByUser_IdAndConsumedAtIsNullAndCodeHashIsNotNullOrderByCreatedAtDesc(
            UUID userId);

    /**
     * Intentos fallidos con código de TODAS las solicitudes del usuario creadas desde {@code since}. Es el tope
     * por cuenta: pedir otro código no devuelve intentos.
     */
    @Query("SELECT COALESCE(SUM(t.codeAttempts), 0) FROM PasswordResetTokenEntity t "
            + "WHERE t.user.id = :userId AND t.createdAt > :since")
    long sumCodeAttemptsSince(@Param("userId") UUID userId, @Param("since") Instant since);

    /** Consume (invalida) todos los tokens de reset AÚN vigentes de un usuario. Se llama al emitir uno nuevo. */
    @Modifying
    @Query("UPDATE PasswordResetTokenEntity t SET t.consumedAt = :now "
            + "WHERE t.user.id = :userId AND t.consumedAt IS NULL")
    void consumeAllActiveForUser(@Param("userId") UUID userId, @Param("now") Instant now);
}
