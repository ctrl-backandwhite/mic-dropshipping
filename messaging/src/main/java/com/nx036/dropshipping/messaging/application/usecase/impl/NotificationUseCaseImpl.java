package com.nx036.dropshipping.messaging.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.EmailFooter;
import com.nx036.dropshipping.messaging.application.service.LocalizedNotice;
import com.nx036.dropshipping.messaging.application.service.MaskedEmail;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import com.nx036.dropshipping.messaging.domain.enums.NewProductsEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.messaging.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.messaging.domain.enums.ViewedProductsEmailLabel;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.model.UnreadCount;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Notification use case (DROP-11). Operates on the {@link PlatformNotification}
 * model and delegates persistence to the domain port. Holds the logic that used
 * to live in {@code PlatformExtrasService}: listing, counting unread, and the
 * idempotent mark-read / mark-all-read transitions (a notification already read
 * is left untouched).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationUseCaseImpl implements NotificationUseCase {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final EmailQueueService emailQueue;

    private static final String IN_APP = "IN_APP";

    @Override
    @Transactional(readOnly = true)
    public List<PlatformNotification> myNotifications(UUID userId, Folder folder) {
        Folder f = folder != null ? folder : Folder.INBOX;
        return notificationRepository.findByUserId(userId).stream().filter(n -> switch (f) {
            case INBOX -> n.getArchivedAt() == null && n.getDeletedAt() == null;
            case ARCHIVED -> n.getArchivedAt() != null && n.getDeletedAt() == null;
            case TRASH -> n.getDeletedAt() != null;
        }).toList();
    }

    @Override
    @Transactional
    public void archive(UUID id, UUID ownerUserId) {
        PlatformNotification n = getOwned(id, ownerUserId);
        n.setArchivedAt(Instant.now());
        n.setDeletedAt(null);
        notificationRepository.update(n);
    }

    @Override
    @Transactional
    public void unarchive(UUID id, UUID ownerUserId) {
        PlatformNotification n = getOwned(id, ownerUserId);
        n.setArchivedAt(null);
        notificationRepository.update(n);
    }

    @Override
    @Transactional
    public void moveToTrash(UUID id, UUID ownerUserId) {
        PlatformNotification n = getOwned(id, ownerUserId);
        n.setDeletedAt(Instant.now());
        notificationRepository.update(n);
    }

    @Override
    @Transactional
    public void restore(UUID id, UUID ownerUserId) {
        PlatformNotification n = getOwned(id, ownerUserId);
        n.setDeletedAt(null);
        notificationRepository.update(n);
    }

    @Override
    @Transactional
    public void deletePermanently(UUID id, UUID ownerUserId) {
        getOwned(id, ownerUserId); // valida propiedad antes de borrar físicamente
        notificationRepository.delete(id);
    }

    /**
     * Carga una notificación verificando que pertenece a {@code ownerUserId}. Si no existe o es de otro
     * usuario, lanza NotFound (mismo error para ambos casos → no revela la existencia de notificaciones
     * ajenas). Blinda las mutaciones por id contra IDOR entre buzones.
     */
    private PlatformNotification getOwned(UUID id, UUID ownerUserId) {
        PlatformNotification n = notificationRepository.getById(id);
        if (Objects.isNull(n) || ownerUserId == null || !ownerUserId.equals(n.getUserId())) {
            throw new NotFoundException(MessagingErrorCode.NOTIFICATION_NOT_FOUND);
        }
        return n;
    }

    @Override
    @Transactional(readOnly = true)
    public UnreadCount unreadCount(UUID userId) {
        return UnreadCount.builder().count(notificationRepository.countUnreadByUserId(userId)).build();
    }

    @Override
    @Transactional
    public void markRead(UUID id, UUID ownerUserId) {
        PlatformNotification model = notificationRepository.getById(id);
        if (Objects.isNull(model) || ownerUserId == null || !ownerUserId.equals(model.getUserId())) {
            return; // inexistente o de otro usuario → no-op (sin filtrar existencia)
        }
        boolean changed = false;
        if (model.getReadAt() == null) {
            model.setReadAt(Instant.now());
            changed = true;
        }
        // Acuse de recibo del flujo de gestión: al abrirla por primera vez pasa de NEW a RECEIVED.
        if (model.getStatus() == null || "NEW".equals(model.getStatus())) {
            model.setStatus(Status.RECEIVED.name());
            changed = true;
        }
        if (changed) {
            notificationRepository.update(model);
        }
    }

    @Override
    @Transactional
    public void setStatus(UUID id, UUID ownerUserId, Status status) {
        PlatformNotification model = getOwned(id, ownerUserId);
        Status target = status == null ? Status.RECEIVED : status;
        model.setStatus(target.name());
        // Al mover a RECEIVED o más allá, la damos por leída (coherencia con el acuse de recibo).
        if (model.getReadAt() == null) {
            model.setReadAt(Instant.now());
        }
        notificationRepository.update(model);
        // Avisa al solicitante de que su incidencia se está gestionando (IN_PROGRESS/WAITING/RESOLVED).
        notifyRequesterOfStatus(model, target);
    }

    /**
     * Notifica al solicitante de una solicitud de contacto/soporte del cambio de estado de su incidencia:
     * email al remitente (payload.email) y, si es usuario registrado, también una notificación en su buzón.
     * Solo para IN_PROGRESS / WAITING / RESOLVED (NEW/RECEIVED ya se cubren con el acuse de recibo inicial).
     */
    private void notifyRequesterOfStatus(PlatformNotification model, Status status) {
        StatusMail mail = StatusMail.forStatus(status);
        if (mail == null || model.getPayload() == null) {
            return;
        }
        Object emailObj = model.getPayload().get("email");
        String email = emailObj == null ? "" : emailObj.toString().trim();
        if (email.isBlank() || !email.contains("@")) {
            return;
        }
        Object subjObj = model.getPayload().get("subject");
        String subject = subjObj != null && !subjObj.toString().isBlank() ? subjObj.toString() : model.getTitle();
        // El idioma es el del SOLICITANTE: el de su cuenta si la tiene; si no, el que se guardó al recibir su
        // formulario (payload.lang) y, a falta de ambos, el español. Nunca el del admin que cambia el estado.
        Optional<User> account = userRepository.findByEmail(email.toLowerCase());
        String lang = Languages.shortened(account.map(User::getLanguage)
                .orElse(model.getPayload().get("lang") == null ? null : model.getPayload().get("lang").toString()));
        String title = mail.title.of(lang);
        Map<String, String> data = Map.of("subject", subject == null ? "" : subject);
        String body = mail.body.of(lang, data);
        Map<String, Object> vars = new HashMap<>();
        vars.put("title", title);
        vars.put("bodyHtml", "<p>" + escapeHtml(body) + "</p>");
        vars.put("footer", ServiceNoticeLabel.SUPPORT_BRAND.of(lang));
        vars.put("footerNote", ServiceNoticeLabel.SUPPORT_STATUS_FOOTER.of(lang));
        emailQueue.enqueue(email, title, "emails/notification", EmailFooter.inLanguage(vars, lang));
        // Buzón in-app si el solicitante tiene cuenta.
        account.ifPresent(u -> create(u.getId(), title, body, "SUPPORT_STATUS_" + status.name(),
                LocalizedNotice.withTexts(l -> new NoticeText(mail.title.of(l), mail.body.of(l, data)))));
        log.info("::> [SUPPORT] Aviso de estado {} enviado a {}", status, MaskedEmail.de(email));
    }

    private static String escapeHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Contenido (asunto + cuerpo) del email de aviso al solicitante por cada estado gestionable. */
    private enum StatusMail {
        IN_PROGRESS(ServiceNoticeLabel.SUPPORT_IN_PROGRESS_TITLE, ServiceNoticeLabel.SUPPORT_IN_PROGRESS_BODY),
        WAITING(ServiceNoticeLabel.SUPPORT_WAITING_TITLE, ServiceNoticeLabel.SUPPORT_WAITING_BODY),
        RESOLVED(ServiceNoticeLabel.SUPPORT_RESOLVED_TITLE, ServiceNoticeLabel.SUPPORT_RESOLVED_BODY);

        private final ServiceNoticeLabel title;
        private final ServiceNoticeLabel body;

        StatusMail(ServiceNoticeLabel title, ServiceNoticeLabel body) {
            this.title = title;
            this.body = body;
        }

        static StatusMail forStatus(Status s) {
            try {
                return valueOf(s.name());
            } catch (IllegalArgumentException e) {
                return null; // NEW / RECEIVED → sin email de aviso
            }
        }
    }

    @Override
    @Transactional
    public void markAllRead(UUID userId) {
        for (PlatformNotification model : notificationRepository.findByUserId(userId)) {
            if (model.getReadAt() == null) {
                model.setReadAt(Instant.now());
                notificationRepository.update(model);
            }
        }
    }

    @Override
    @Transactional
    public int sendAdminNotification(String target, String title, String body) {
        if (target == null || target.isBlank() || "all".equalsIgnoreCase(target.trim())) {
            // Lo escribe una persona: sale tal cual para todos.
            List<User> allOnes = userRepository.findAll();
            allOnes.forEach(u -> create(u.getId(), title, body, "ADMIN_BROADCAST", null));
            return allOnes.size();
        }
        User user = userRepository.findByEmail(target.trim().toLowerCase())
                .orElseThrow(() -> new BusinessException(MessagingErrorCode.RECIPIENT_NOT_FOUND, target));
        create(user.getId(), title, body, "ADMIN_MESSAGE", null);
        return 1;
    }

    @Override
    @Transactional
    public int broadcast(Function<String, NoticeText> textByLanguage, String eventType) {
        Map<String, NoticeText> byLanguage = new HashMap<>();
        Languages.SOPORTADOS.forEach(language -> byLanguage.put(language, textByLanguage.apply(language)));
        Map<String, Object> payload = LocalizedNotice.withTexts(byLanguage::get);
        List<User> allOnes = userRepository.findAll();
        for (User u : allOnes) {
            NoticeText t = byLanguage.get(Languages.shortened(u.getLanguage()));
            create(u.getId(), t.title(), t.body(), eventType, payload);
        }
        return allOnes.size();
    }

    @Override
    @Transactional
    public void orderPaid(UUID userId, UUID orderId, String orderNumber, String lang) {
        if (userId == null || orderId == null || orderNumber == null || orderNumber.isBlank()) {
            return;
        }
        storeOrderNotice(userId, orderId, orderNumber, OrderEmailLabel.PAID_TITLE.of(lang),
                OrderEmailLabel.PAID_BODY.of(lang, orderNumber), "ORDER_PAID", Map.of());
    }

    @Override
    @Transactional
    public void orderRefunded(UUID userId, UUID orderId, String orderNumber, String lang) {
        if (userId == null || orderId == null) {
            return;
        }
        storeOrderNotice(userId, orderId, orderNumber, OrderEmailLabel.REFUNDED_TITLE.of(lang),
                OrderEmailLabel.REFUNDED_INAPP_BODY.of(lang, orderNumber), "ORDER_REFUNDED", Map.of());
    }

    @Override
    @Transactional
    public void newProducts(UUID userId, String lang, String productSlug, List<Map<String, Object>> groups) {
        if (userId == null) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        if (productSlug == null || productSlug.isBlank()) {
            payload.put("target", "NEW_PRODUCTS");
        } else {
            payload.put("target", "PRODUCT");
            payload.put("productSlug", productSlug);
        }
        putGroups(payload, groups);
        notificationRepository.save(PlatformNotification.builder().userId(userId)
                .title(NewProductsEmailLabel.TITLE.of(lang)).body(NewProductsEmailLabel.INTRO.of(lang))
                .eventType("NEW_PRODUCTS").channel(IN_APP).payload(payload).build());
    }

    @Override
    @Transactional
    public void viewedProducts(UUID userId, String lang, List<Map<String, Object>> groups) {
        if (userId == null) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("target", "VIEWED_HISTORY");
        putGroups(payload, groups);
        notificationRepository.save(PlatformNotification.builder().userId(userId)
                .title(ViewedProductsEmailLabel.TITLE.of(lang)).body(ViewedProductsEmailLabel.INTRO.of(lang))
                .eventType("VIEWED_PRODUCTS").channel(IN_APP).payload(payload).build());
    }

    /** Los productos del correo viajan en el aviso; sin ninguno no se pone la clave (los avisos viejos no la tienen). */
    private static void putGroups(Map<String, Object> payload, List<Map<String, Object>> groups) {
        if (groups != null && !groups.isEmpty()) {
            payload.put("groups", groups);
        }
    }

    /** Con el pedido y lo que haga falta para volver a redactarlo en otro idioma ({@link LocalizedNotice}). */
    private void storeOrderNotice(UUID userId, UUID orderId, String orderNumber, String title, String body,
            String eventType, Map<String, Object> data) {
        Map<String, Object> payload = new HashMap<>(data);
        payload.put("orderId", orderId.toString());
        payload.put(LocalizedNotice.ORDER_NUMBER, orderNumber == null ? "" : orderNumber);
        notificationRepository.save(PlatformNotification.builder().userId(userId).title(title).body(body)
                .eventType(eventType).channel(IN_APP).payload(payload).build());
    }

    @Override
    @Transactional
    public void orderShipmentPhase(UUID userId, UUID orderId, String orderNumber, ShipmentPhase phase, String lang,
            boolean taxesOnDelivery) {
        ShipmentPhaseMessage message = ShipmentPhaseMessage.of(phase);
        if (userId == null || orderId == null || message == null || phase.eventType() == null) {
            return;
        }
        storeOrderNotice(userId, orderId, orderNumber, message.title(lang),
                LocalizedNotice.phaseBody(lang, message, orderNumber, taxesOnDelivery), phase.eventType(),
                Map.of(LocalizedNotice.TAXES_ON_DELIVERY, taxesOnDelivery));
    }

    @Override
    @Transactional
    public void orderParcelDelivered(UUID userId, UUID orderId, String orderNumber, int sequenceNo, int totalParcels,
            String lang) {
        if (userId == null || orderId == null) {
            return;
        }
        storeOrderNotice(userId, orderId, orderNumber, ShipmentPhaseMessage.PARCEL_DELIVERED.title(lang),
                LocalizedNotice.packageBody(lang, orderNumber, sequenceNo, totalParcels), "ORDER_PARCEL_DELIVERED",
                Map.of(LocalizedNotice.PARCEL_NO, sequenceNo, LocalizedNotice.PARCEL_COUNT, totalParcels));
    }

    private void create(UUID userId, String title, String body, String eventType, Map<String, Object> payload) {
        notificationRepository.save(PlatformNotification.builder().userId(userId).title(title).body(body)
                .eventType(eventType).channel(IN_APP).payload(payload).build());
    }
}
