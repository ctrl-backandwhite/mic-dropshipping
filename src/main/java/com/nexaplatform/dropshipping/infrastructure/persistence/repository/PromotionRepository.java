package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Acceso a las promociones. */
public interface PromotionRepository extends JpaRepository<PromotionEntity, UUID> {

    /**
     * Promociones vivas en un instante dado.
     *
     * <p>Se filtra en SQL y no en memoria porque el escaparate lo pregunta en cada listado: traer todo
     * el histórico de rebajas para descartarlo después crecería con cada temporada que pase.
     *
     * <p>Con orden fijo (prioridad y id) para que, en un empate, el resultado no dependa de cómo devuelva las filas
     * la base.
     */
    @Query("""
            select p from PromotionEntity p
             where p.active = true
               and (p.startsAt is null or p.startsAt <= :now)
               and (p.endsAt is null or p.endsAt > :now)
               and (p.maxUses is null or p.usedCount < p.maxUses)
             order by p.priority desc, p.id
            """)
    List<PromotionEntity> findLive(@Param("now") Instant now);

    /**
     * Cuántas promociones activas empiezan o acaban en {@code (desde, hasta]}. Si alguna lo hace, lo que estaba
     * vivo ha cambiado sin que nadie editara nada y los precios cacheados ya no valen.
     */
    @Query("""
            select count(p) from PromotionEntity p
             where p.active = true
               and ((p.startsAt > :desde and p.startsAt <= :hasta)
                 or (p.endsAt > :desde and p.endsAt <= :hasta))
            """)
    long countConCambioDeVigencia(@Param("desde") Instant desde, @Param("hasta") Instant hasta);

    /** Resuelve un cupón por su código, sin distinguir mayúsculas. */
    @Query("select p from PromotionEntity p where upper(p.code) = upper(:code)")
    Optional<PromotionEntity> findByCodeIgnoreCase(@Param("code") String code);

    /** Gasta un uso si queda alguno. Cero filas: el cupón se agotó mientras tanto. */
    @Modifying(flushAutomatically = true)
    @Query("""
            update PromotionEntity p set p.usedCount = p.usedCount + 1, p.updatedAt = :ahora
             where p.id = :id and (p.maxUses is null or p.usedCount < p.maxUses)
            """)
    int reservaUso(@Param("id") UUID id, @Param("ahora") Instant ahora);

    /** Devuelve un uso, sin bajar de cero. */
    @Modifying(flushAutomatically = true)
    @Query("""
            update PromotionEntity p set p.usedCount = p.usedCount - 1, p.updatedAt = :ahora
             where p.id = :id and p.usedCount > 0
            """)
    int devuelveUso(@Param("id") UUID id, @Param("ahora") Instant ahora);

    List<PromotionEntity> findAllByOrderByCreatedAtDesc();
}
