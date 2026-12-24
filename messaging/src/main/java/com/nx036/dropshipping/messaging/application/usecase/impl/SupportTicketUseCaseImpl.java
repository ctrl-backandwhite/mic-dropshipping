package com.nx036.dropshipping.messaging.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.LocalizedNotice;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.messaging.application.usecase.SupportTicketUseCase;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import com.nx036.dropshipping.messaging.domain.enums.OpsMessage;
import com.nx036.dropshipping.messaging.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.model.SupportTicket;
import com.nx036.dropshipping.messaging.domain.model.SupportTicketReply;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.domain.repository.SupportTicketRepository;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.SupportTicketReplyEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.SupportTicketReplyJpaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Support-ticket use case (DROP-11). Operates on the {@link SupportTicket} model
 * and delegates persistence to the domain port. Holds the logic that used to live
 * in {@code PlatformExtrasService}: opening a ticket (defaulting priority/status),
 * the owner-scoped and admin listings and the admin resolution.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupportTicketUseCaseImpl implements SupportTicketUseCase {

    private final SupportTicketRepository supportTicketRepository;
    private final SupportTicketReplyJpaRepository replyRepository;
    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    @Override
    @Transactional
    public SupportTicket open(UUID userId, SupportTicket model) {
        model.setUserId(userId);
        if (model.getPriority() == null) {
            model.setPriority("NORMAL");
        }
        model.setStatus("OPEN");
        SupportTicket saved = supportTicketRepository.save(model);
        log.info("::> [SUPPORT] Ticket opened id={}", saved.getId());
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SupportTicket> myTickets(UUID userId) {
        return supportTicketRepository.findByUserId(userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SupportTicket> adminList(String status) {
        return (status == null || status.isBlank())
                ? supportTicketRepository.findAll()
                : supportTicketRepository.findByStatus(status);
    }

    @Override
    @Transactional
    public SupportTicket resolve(UUID id, String resolution) {
        SupportTicket existing = supportTicketRepository.getById(id);
        if (Objects.isNull(existing)) {
            throw new NotFoundException(MessagingErrorCode.TICKET_NOT_FOUND);
        }
        existing.setStatus("RESOLVED");
        existing.setResolution(resolution);
        SupportTicket saved = supportTicketRepository.update(existing);
        log.info("::> [SUPPORT] Ticket resolved id={}", id);
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SupportTicketReply> listReplies(UUID ticketId, UUID requesterId, boolean isAdmin) {
        SupportTicket ticket = requireAccess(ticketId, requesterId, isAdmin);
        UUID owner = ticket.getUserId();
        return replyRepository.findByTicketIdOrderByCreatedAtAsc(ticketId).stream()
                .map(r -> new SupportTicketReply(r.getId(), ticketId, !r.getAuthorId().equals(owner), r.getBody(),
                        r.getCreatedAt()))
                .toList();
    }

    @Override
    @Transactional
    public SupportTicketReply addReply(UUID ticketId, UUID authorId, boolean isAdmin, String body) {
        String text = body == null ? "" : body.trim();
        if (text.isBlank()) {
            throw new BusinessException(MessagingErrorCode.MESSAGE_EMPTY);
        }
        SupportTicket ticket = requireAccess(ticketId, authorId, isAdmin);
        boolean fromSupport = !authorId.equals(ticket.getUserId());
        SupportTicketReplyEntity saved = replyRepository.save(SupportTicketReplyEntity.builder().ticketId(ticketId)
                .authorId(authorId).body(text).createdAt(Instant.now()).build());
        // Si el cliente responde a un ticket resuelto, lo reabrimos.
        if (!fromSupport && "RESOLVED".equalsIgnoreCase(ticket.getStatus())) {
            ticket.setStatus("OPEN");
            supportTicketRepository.update(ticket);
        }
        notifyReply(ticket, fromSupport, text);
        log.info("::> [SUPPORT] Reply on ticket={} fromSupport={}", ticketId, fromSupport);
        return new SupportTicketReply(saved.getId(), ticketId, fromSupport, saved.getBody(), saved.getCreatedAt());
    }

    /** El dueño del ticket o cualquier admin pueden ver/escribir; el resto recibe 404 (no se filtra). */
    private SupportTicket requireAccess(UUID ticketId, UUID requesterId, boolean isAdmin) {
        SupportTicket ticket = supportTicketRepository.getById(ticketId);
        if (Objects.isNull(ticket)) {
            throw new NotFoundException(MessagingErrorCode.TICKET_NOT_FOUND);
        }
        if (!isAdmin && !ticket.getUserId().equals(requesterId)) {
            throw new NotFoundException(MessagingErrorCode.TICKET_NOT_FOUND);
        }
        return ticket;
    }

    /** Notifica a la otra parte: soporte→cliente dueño; cliente→todos los admins. */
    private void notifyReply(SupportTicket ticket, boolean fromSupport, String text) {
        String snippet = text.length() > 120 ? text.substring(0, 120) + "…" : text;
        if (fromSupport) {
            // El aviso va en el idioma del dueño del ticket (es quien lo lee), no en el del agente que responde.
            User owner = userRepository.getById(ticket.getUserId());
            String lang = Languages.shortened(owner == null ? null : owner.getLanguage());
            Map<String, String> data = Map.of("subject", ticket.getSubject() == null ? "" : ticket.getSubject());
            // El título se traduce; el cuerpo es lo que ha escrito el agente.
            notificationRepository
                    .save(PlatformNotification.builder().userId(ticket.getUserId())
                            .title(ServiceNoticeLabel.SUPPORT_REPLY_TITLE.of(lang, data)).body(snippet)
                            .eventType("SUPPORT_REPLY").channel("IN_APP")
                            .payload(LocalizedNotice.withTexts(
                                    l -> new NoticeText(ServiceNoticeLabel.SUPPORT_REPLY_TITLE.of(l, data), snippet)))
                            .build());
        } else {
            List<User> admins = userRepository.findAll().stream().filter(u -> u.getRole() == UserRole.ADMIN).toList();
            for (User admin : admins) {
                notificationRepository.save(PlatformNotification.builder().userId(admin.getId())
                        .title(OpsMessage.SUPPORT_MESSAGE_TITLE.of(Languages.shortened(admin.getLanguage()),
                                ticket.getSubject()))
                        .body(snippet).eventType("SUPPORT_MESSAGE").channel("IN_APP").build());
            }
        }
    }
}
