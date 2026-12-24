package com.nx036.dropshipping.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.domain.model.SupportTicket;
import com.nx036.dropshipping.domain.repository.SupportTicketRepository;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.infrastructure.persistence.entity.SupportTicketEntity;
import com.nx036.dropshipping.infrastructure.persistence.mapper.SupportTicketEntityMapper;
import com.nx036.dropshipping.infrastructure.persistence.repository.SupportTicketJpaRepositoryAdapter;
import com.nx036.dropshipping.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.port.TicketOrders;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link SupportTicketRepository} domain
 * port on top of Spring Data JPA. Owns the persistence-only concerns the domain
 * model abstracts away: resolving the {@code user} and optional {@code order}
 * relations from the flattened {@code userId} / {@code orderId}, and re-applying
 * the mutable fields onto the managed entity on update. {@code findAll} preserves
 * the legacy admin-list ordering (newest first).
 */
@Repository
@RequiredArgsConstructor
public class SupportTicketRepositoryImpl implements SupportTicketRepository {

    private final SupportTicketEntityMapper supportTicketEntityMapper;
    private final SupportTicketJpaRepositoryAdapter supportTicketJpaRepositoryAdapter;
    private final UserRepository userRepository;
    private final TicketOrders ticketOrders;

    @Override
    public SupportTicket save(SupportTicket model) {
        SupportTicketEntity entity = resolveEntity(model);
        applyModel(entity, model);
        SupportTicketEntity saved = supportTicketJpaRepositoryAdapter.save(entity);
        return supportTicketEntityMapper.toDomain(saved);
    }

    @Override
    public SupportTicket update(SupportTicket model) {
        return this.save(model);
    }

    @Override
    public List<SupportTicket> findAll() {
        return supportTicketEntityMapper.toDomainList(supportTicketJpaRepositoryAdapter.findAll());
    }

    @Override
    public List<SupportTicket> findByUserId(UUID userId) {
        return supportTicketEntityMapper
                .toDomainList(supportTicketJpaRepositoryAdapter.findByUser_IdOrderByCreatedAtDesc(userId));
    }

    @Override
    public List<SupportTicket> findByStatus(String status) {
        return supportTicketEntityMapper
                .toDomainList(supportTicketJpaRepositoryAdapter.findByStatusOrderByCreatedAtDesc(status));
    }

    @Override
    public SupportTicket getById(UUID id) {
        return supportTicketJpaRepositoryAdapter.findById(id).map(supportTicketEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        supportTicketJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return supportTicketJpaRepositoryAdapter.existsById(id);
    }

    /** Loads the managed entity for an existing id, or starts a fresh one for inserts. */
    private SupportTicketEntity resolveEntity(SupportTicket model) {
        if (model.getId() != null) {
            return supportTicketJpaRepositoryAdapter.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(MessagingErrorCode.TICKET_NOT_FOUND));
        }
        return new SupportTicketEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving user and optional order. */
    private void applyModel(SupportTicketEntity entity, SupportTicket model) {
        // Campos escalares vía MapStruct; las relaciones gestionadas (user, order) y el status/priority
        // condicionales se resuelven abajo porque requieren lookups de repositorio / preservar el previo.
        supportTicketEntityMapper.updateEntity(entity, model);

        if (entity.getUser() == null) {
            entity.setUser(userRepository.findById(model.getUserId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND)));
        }
        // Mirror the legacy "best-effort" order lookup: a missing order id silently clears it.
        entity.setOrderId(
                model.getOrderId() != null && ticketOrders.exists(model.getOrderId()) ? model.getOrderId() : null);
        if (model.getStatus() != null) {
            entity.setStatus(model.getStatus());
        }
        if (model.getPriority() != null) {
            entity.setPriority(model.getPriority());
        }
    }
}
