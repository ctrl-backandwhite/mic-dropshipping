package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {
    Optional<UserEntity> findByEmail(String email);

    boolean existsByEmail(String email);

    List<UserEntity> findByRoleOrderByCreatedAtDesc(UserRole role);

    /** Audiencia de marketing: usuarios activos que no han optado por salir de campañas. */
    List<UserEntity> findByActiveTrueAndMarketingOptOutFalse();

    /**
     * Todas las cuentas activas, sin filtrar por el rechazo a la publicidad.
     *
     * <p>Es la audiencia de las comunicaciones de SERVICIO —un cambio en los términos o en la política de
     * privacidad—, que no son marketing y por eso alcanzan también a quien desactivó las campañas: quien
     * rechazó la publicidad no ha renunciado a enterarse de que cambian las condiciones que le vinculan.
     * Para cualquier envío comercial hay que usar el método de arriba, no este.
     */
    List<UserEntity> findByActiveTrueAndDeletedAtIsNull();

    /**
     * Reserva un intento de activación de forma ATÓMICA: sube los dos contadores solo si quedan intentos para el código
     * vigente ({@code maxPorCodigo}) y para la ventana de 24 h ({@code maxAlDia}, que no se reinicia al pedir otro
     * código). Devuelve 1 si lo reserva y 0 si no. Se reserva ANTES de comparar el código: así varias peticiones a la
     * vez no pueden probar más códigos de los permitidos.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE users SET activation_attempts = activation_attempts + 1,
                activation_attempts_day = CASE WHEN activation_attempts_since IS NULL
                    OR activation_attempts_since < :haceUnDia THEN 1 ELSE activation_attempts_day + 1 END,
                activation_attempts_since = CASE WHEN activation_attempts_since IS NULL
                    OR activation_attempts_since < :haceUnDia THEN :ahora ELSE activation_attempts_since END
            WHERE id = :id AND activation_attempts < :maxPorCodigo
                AND (activation_attempts_since IS NULL OR activation_attempts_since < :haceUnDia
                    OR activation_attempts_day < :maxAlDia)
            """, nativeQuery = true)
    int reservaIntentoDeActivacion(@Param("id") UUID id, @Param("maxPorCodigo") int maxPorCodigo,
            @Param("maxAlDia") int maxAlDia, @Param("ahora") Instant ahora, @Param("haceUnDia") Instant haceUnDia);

    /**
     * Reserva un intento del código de baja de forma ATÓMICA, con los mismos dos topes que la activación: por código y
     * por ventana de 24 h, que pedir otro código no reinicia. Devuelve 1 si lo reserva y 0 si no.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE users SET deletion_attempts = deletion_attempts + 1,
                deletion_attempts_day = CASE WHEN deletion_attempts_since IS NULL
                    OR deletion_attempts_since < :haceUnDia THEN 1 ELSE deletion_attempts_day + 1 END,
                deletion_attempts_since = CASE WHEN deletion_attempts_since IS NULL
                    OR deletion_attempts_since < :haceUnDia THEN :ahora ELSE deletion_attempts_since END
            WHERE id = :id AND deletion_attempts < :maxPorCodigo
                AND (deletion_attempts_since IS NULL OR deletion_attempts_since < :haceUnDia
                    OR deletion_attempts_day < :maxAlDia)
            """, nativeQuery = true)
    int reservaIntentoDeBorrado(@Param("id") UUID id, @Param("maxPorCodigo") int maxPorCodigo,
            @Param("maxAlDia") int maxAlDia, @Param("ahora") Instant ahora, @Param("haceUnDia") Instant haceUnDia);

    /** El código nuevo estrena sus intentos (no los de la ventana de 24 h). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE users SET deletion_attempts = 0 WHERE id = :id", nativeQuery = true)
    void reiniciaIntentosDeBorrado(@Param("id") UUID id);
}
