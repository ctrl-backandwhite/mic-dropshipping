package com.nexaplatform.dropshipping.infrastructure.persistence.repository.impl;

import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.notifications.AvisoCreado;
import com.nexaplatform.dropshipping.application.notifications.AvisoDestino;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.NotificationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.NotificationEntityMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.NotificationJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
    static final int MAXIMO_POR_USUARIO = 300;

    private final NotificationEntityMapper notificationEntityMapper;
    private final NotificationJpaRepositoryAdapter notificationJpaRepositoryAdapter;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventos;

    @Override
    public PlatformNotification save(PlatformNotification model) {
        // Sin id es un aviso NUEVO; con id es una actualización —marcar leído, archivar—. La
        // distinción importa: publicar el hecho en los dos casos mandaría un aviso al teléfono cada
        // vez que alguien abre el que ya tenía.
        boolean esAlta = model.getId() == null;
        NotificationEntity entity = resolveEntity(model);
        applyModel(entity, model);
        NotificationEntity saved = notificationJpaRepositoryAdapter.save(entity);
        PlatformNotification guardado = notificationEntityMapper.toDomain(saved);
        if (esAlta) {
            notificationJpaRepositoryAdapter.borraLosAntiguos(guardado.getUserId(), MAXIMO_POR_USUARIO);
            Object pedido = guardado.getPayload() != null ? guardado.getPayload().get("orderId") : null;
            AvisoDestino destino = AvisoDestino.de(guardado.getPayload());
            eventos.publishEvent(new AvisoCreado(guardado.getUserId(), guardado.getId(), guardado.getTitle(),
                    guardado.getBody(), guardado.getEventType(), pedido != null ? String.valueOf(pedido) : null,
                    destino.target().name(), destino.productSlug()));
        }
        return guardado;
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
                    .orElseThrow(() -> new NotFoundException("Notification"));
        }
        return new NotificationEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving the owning user. */
    private void applyModel(NotificationEntity entity, PlatformNotification model) {
        // Campos escalares vía MapStruct; la relación gestionada (user) se resuelve abajo porque
        // requiere un lookup de repositorio, y channel/payload solo se aplican cuando no son nulos.
        notificationEntityMapper.updateEntity(entity, model);

        if (entity.getUser() == null) {
            entity.setUser(userRepository.findById(model.getUserId()).orElseThrow(() -> new NotFoundException("User")));
        }
        if (model.getChannel() != null) {
            entity.setChannel(model.getChannel());
        }
        if (model.getPayload() != null) {
            entity.setPayload(model.getPayload());
        }
    }
}
