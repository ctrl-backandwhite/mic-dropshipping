package com.nx036.dropshipping.messaging.infrastructure.persistence.repository;

import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.NotificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code NotificationRepository} domain port. */
public interface NotificationJpaRepositoryAdapter extends JpaRepository<NotificationEntity, UUID> {

    List<NotificationEntity> findByUser_IdOrderByCreatedAtDesc(UUID userId);

    /** No-leídas de la bandeja de entrada: excluye archivadas y las que están en la papelera. */
    long countByUser_IdAndReadAtIsNullAndArchivedAtIsNullAndDeletedAtIsNull(UUID userId);

    /**
     * Borra los avisos de un usuario que pasen de los {@code maximo} últimos, estén en la carpeta que estén. Las
     * solicitudes de contacto sin resolver no cuentan ni se borran: son trabajo pendiente del personal.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = """
            DELETE FROM notification WHERE id IN (
                SELECT id FROM notification
                 WHERE user_id = :userId
                   AND NOT (event_type = 'CONTACT_REQUEST' AND status <> 'RESOLVED')
                 ORDER BY created_at DESC, id DESC
                OFFSET :maximo)
            """, nativeQuery = true)
    int deleteOldOnes(@Param("userId") UUID userId, @Param("maximo") int maximo);
}
