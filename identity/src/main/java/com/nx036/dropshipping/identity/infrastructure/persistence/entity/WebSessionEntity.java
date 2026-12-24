package com.nx036.dropshipping.identity.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Sesión de la web (tabla {@code web_session}). Los dos testigos van ya cifrados y la clave es el SHA-256 del
 * identificador que lleva la cookie: con la fila en la mano no se puede reconstruir ni la cookie ni el acceso.
 */
@Entity
@Table(name = "web_session")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WebSessionEntity {

    @Id
    @Column(name = "id_hash", length = 64)
    private String idHash;

    @Column(name = "user_id", nullable = false, updatable = false, columnDefinition = "uuid")
    private UUID userId;

    /** Fila de {@code user_session}: cerrar el dispositivo desde el perfil cierra también esta sesión. */
    @Column(name = "device_session_id", nullable = false, updatable = false, columnDefinition = "uuid")
    private UUID deviceSessionId;

    @Column(name = "access_token", nullable = false)
    private String accessToken;

    @Column(name = "refresh_token", nullable = false)
    private String refreshToken;

    @Column(name = "access_issued_at", nullable = false)
    private Instant accessIssuedAt;

    @Column(name = "access_expires_at", nullable = false)
    private Instant accessExpiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_used_at", nullable = false)
    private Instant lastUsedAt;

    /** Límite total: ni usándola a diario pasa de aquí. */
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "closed_at")
    private Instant closedAt;
}
