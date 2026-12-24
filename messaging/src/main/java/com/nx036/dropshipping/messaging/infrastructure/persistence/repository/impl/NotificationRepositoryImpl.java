package com.nx036.dropshipping.messaging.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NoticeCreated;
import com.nx036.dropshipping.messaging.application.notifications.NoticeTarget;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.NotificationEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.mapper.NotificationEntityMapper;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.NotificationJpaRepositoryAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link NotificationRepository} domain
 * port on top of Spring Data JPA. Owns the persistence-only concern of resolving
 * the {@code user} relation from the flattened {@code userId} on insert, and
 * re-applying the mutable {@code readAt} (and the rest of the fields) onto the
 * managed entity on update. {@code findByUserId} preserves the legacy ordering
 * (newest first).
 */
@Repository
@RequiredArgsConstructor
public class NotificationRepositoryImpl implements NotificationRepository {

    /** Lo que guarda el buzón de cada usuario (decisión del titular, 22-dic-2026). */
    static final int MAX_PER_USER = 300;

    private final NotificationEntityMapper notificationEntityMapper;
    private final NotificationJpaRepositoryAdapter notificationJpaRepositoryAdapter;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher events;

    @Override
    public PlatformNotification save(PlatformNotification model) {
        // Sin id es un aviso NUEVO; con id es una actualización —marcar leído, archivar—. La
        // distinción importa: publicar el hecho en los dos casos mandaría un aviso al teléfono cada
        // vez que alguien abre el que ya tenía.
        boolean esAlta = model.getId() == null;
        NotificationEntity entity = resolveEntity(model);
        applyModel(entity, model);
        NotificationEntity saved = notificationJpaRepositoryAdapter.save(entity);
        PlatformNotification stored = notificationEntityMapper.toDomain(saved);
        if (esAlta) {
            notificationJpaRepositoryAdapter.deleteOldOnes(stored.getUserId(), MAX_PER_USER);
            Object order = stored.getPayload() != null ? stored.getPayload().get("orderId") : null;
            NoticeTarget destination = NoticeTarget.de(stored.getPayload());
            events.publishEvent(new NoticeCreated(stored.getUserId(), stored.getId(), stored.getTitle(),
                    stored.getBody(), stored.getEventType(), order != null ? String.valueOf(order) : null,
                    destination.target().name(), destination.productSlug()));
        }
        return stored;
    }

    @Override
    public PlatformNotification update(PlatformNotification model) {
        return this.save(model);
    }

    @Override
    public List<PlatformNotification> findByUserId(UUID userId) {
        return notificationEntityMapper
                .toDomainList(notificationJpaRepositoryAdapter.findByUser_IdOrderByCreatedAtDesc(userId));
    }

    @Override
    public long countUnreadByUserId(UUID userId) {
        return notificationJpaRepositoryAdapter
                .countByUser_IdAndReadAtIsNullAndArchivedAtIsNullAndDeletedAtIsNull(userId);
    }

    @Override
    public PlatformNotification getById(UUID id) {
        return notificationJpaRepositoryAdapter.findById(id).map(notificationEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        notificationJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return notificationJpaRepositoryAdapter.existsById(id);
    }

    /** Loads the managed entity for an existing id, or starts a fresh one for inserts. */
    private NotificationEntity resolveEntity(PlatformNotification model) {
        if (model.getId() != null) {
            return notificationJpaRepositoryAdapter.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(MessagingErrorCode.NOTIFICATION_NOT_FOUND));
        }
        return new NotificationEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving the owning user. */
    private void applyModel(NotificationEntity entity, PlatformNotification model) {
        // Campos escalares vía MapStruct; la relación gestionada (user) se resuelve abajo porque
        // requiere un lookup de repositorio, y channel/payload solo se aplican cuando no son nulos.
        notificationEntityMapper.updateEntity(entity, model);

        if (entity.getUser() == null) {
            entity.setUser(userRepository.findById(model.getUserId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND)));
        }
        if (model.getChannel() != null) {
            entity.setChannel(model.getChannel());
        }
        if (model.getPayload() != null) {
            entity.setPayload(model.getPayload());
        }
    }
}
