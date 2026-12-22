package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WebSessionEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Sesiones de la web. Las escrituras sueltas son UPDATE directos: van en el camino de cada petición. */
public interface WebSessionRepository extends JpaRepository<WebSessionEntity, String> {

    /** La fila, bloqueada: de varias peticiones que encuentran el acceso caducado, renueva solo una. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from WebSessionEntity s where s.idHash = :hash")
    Optional<WebSessionEntity> bloquea(@Param("hash") String hash);

    @Modifying
    @Transactional
    @Query("update WebSessionEntity s set s.lastUsedAt = :ahora where s.idHash = :hash and s.closedAt is null")
    int anotaUso(@Param("hash") String hash, @Param("ahora") Instant ahora);

    @Modifying
    @Transactional
    @Query("update WebSessionEntity s set s.closedAt = :ahora where s.idHash = :hash and s.closedAt is null")
    int cierra(@Param("hash") String hash, @Param("ahora") Instant ahora);

    @Modifying
    @Transactional
    @Query("update WebSessionEntity s set s.closedAt = :ahora where s.userId = :userId and s.closedAt is null")
    int cierraLasDelUsuario(@Param("userId") UUID userId, @Param("ahora") Instant ahora);

    @Modifying
    @Transactional
    @Query("update WebSessionEntity s set s.closedAt = :ahora where s.deviceSessionId = :dispositivo and s.closedAt is null")
    int cierraLasDelDispositivo(@Param("dispositivo") UUID dispositivo, @Param("ahora") Instant ahora);

    @Modifying
    @Transactional
    @Query("delete from WebSessionEntity s where s.expiresAt < :ahora or s.closedAt is not null or s.lastUsedAt < :sinUsoDesde")
    int borraLasMuertas(@Param("ahora") Instant ahora, @Param("sinUsoDesde") Instant sinUsoDesde);
}
