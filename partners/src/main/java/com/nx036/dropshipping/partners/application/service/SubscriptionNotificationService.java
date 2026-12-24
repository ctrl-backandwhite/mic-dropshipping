package com.nx036.dropshipping.partners.application.service;

import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.EmailFooter;
import com.nx036.dropshipping.messaging.application.service.LocalizedNotice;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.messaging.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionCancelReminderEmailLabel;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionEmailLabel;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionPlanLabel;
import com.nx036.dropshipping.partners.domain.model.CustomerSubscription;
import com.nx036.dropshipping.partners.domain.repository.CustomerSubscriptionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Avisos al usuario sobre el ciclo de vida de su suscripción/plan. Hoy cubre el FALLO de cobro recurrente
 * de la suscripción (evento {@code invoice.payment_failed} de Stripe): notifica in-app (campana) y por
 * email pidiendo revisar/actualizar el método de pago en el perfil. Todo va en try/catch para no bloquear
 * el procesamiento del webhook si la notificación falla.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionNotificationService {

    private final CustomerSubscriptionRepository customerSubscriptionRepository;
    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final EmailQueueService emailQueue;

    @Value("${nexadrop.storefront.base-url:http://localhost:3003}")
    private String baseUrl;

    /**
     * Notifica al dueño de la suscripción de Stripe que su cobro recurrente ha fallado. Resuelve el usuario
     * a partir del id de suscripción de Stripe (fila local {@link CustomerSubscription}); si no hay
     * coincidencia, no hace nada (webhook de una suscripción que no gestionamos).
     */
    public void planPaymentFailed(String stripeSubscriptionId) {
        if (stripeSubscriptionId == null || stripeSubscriptionId.isBlank()
                || "null".equalsIgnoreCase(stripeSubscriptionId)) {
            return;
        }
        Optional<CustomerSubscription> subOpt = customerSubscriptionRepository
                .findByStripeSubscriptionId(stripeSubscriptionId);
        if (subOpt.isEmpty() || subOpt.get().getUserId() == null) {
            log.info("::> [BILLING] payment_failed sin suscripción local para stripeSub={}", stripeSubscriptionId);
            return;
        }
        UUID userId = subOpt.get().getUserId();
        UserEntity owner = userRepository.findById(userId).orElse(null);
        // El aviso va en el idioma del dueño de la suscripción (users.language), no en el de quien dispara el webhook.
        String lang = Languages.shortened(owner == null ? null : owner.getLanguage());

        // Notificación in-app (campana).
        try {
            notificationRepository.save(PlatformNotification.builder().userId(userId).eventType("PLAN_PAYMENT_FAILED")
                    .channel("IN_APP").title(ServiceNoticeLabel.PLANFAIL_TITLE.of(lang))
                    .body(ServiceNoticeLabel.PLANFAIL_BODY.of(lang))
                    .payload(LocalizedNotice.withTexts(l -> new NoticeText(ServiceNoticeLabel.PLANFAIL_TITLE.of(l),
                            ServiceNoticeLabel.PLANFAIL_BODY.of(l))))
                    .build());
        } catch (RuntimeException e) {
            log.warn("::> [BILLING] no se pudo crear la notificación in-app de pago fallido user={}: {}", userId,
                    e.getMessage());
        }

        // Email profesional pidiendo revisar/actualizar el método de pago.
        try {
            String email = owner != null ? owner.getEmail() : null;
            if (email == null || email.isBlank()) {
                return;
            }
            String titulo = ServiceNoticeLabel.PLANFAIL_TITLE.of(lang);
            Map<String, Object> vars = new HashMap<>();
            vars.put("title", titulo);
            vars.put("preheader", titulo);
            vars.put("bodyHtml", ServiceNoticeLabel.PLANFAIL_EMAIL_BODY.of(lang));
            vars.put("ctaUrl", baseUrl + "/profile");
            vars.put("ctaLabel", ServiceNoticeLabel.PLANFAIL_CTA.of(lang));
            vars.put("footer", "NX036");
            emailQueue.enqueue(email, titulo + " — NX036", "emails/notification", EmailFooter.inLanguage(vars, lang));
        } catch (RuntimeException e) {
            log.warn("::> [BILLING] no se pudo encolar el email de pago fallido user={}: {}", userId, e.getMessage());
        }
        log.info("::> [BILLING] Aviso de pago fallido enviado user={} stripeSub={}", userId, stripeSubscriptionId);
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneOffset.UTC);

    /**
     * Email de confirmación al contratar un plan, en el idioma del usuario. {@code trial=true} usa el texto
     * de la prueba de 15 días (con su fecha de fin); {@code trial=false} el de un plan de pago. Best-effort:
     * cualquier fallo se registra y no rompe la contratación.
     */
    public void planActivated(UUID userId, String planCode, Instant periodEnd, boolean trial) {
        planActivated(userId, planCode, periodEnd, trial, null, null);
    }

    /**
     * Recordatorio (uno al día en los 3 días previos) de que un plan CANCELADO a fin de periodo se acerca a
     * su fecha de cancelación. Email + notificación in-app, en el idioma del usuario. Best-effort.
     */
    public void planCancelReminder(UUID userId, String planCode, Instant cancelAt) {
        try {
            UserEntity user = userRepository.findById(userId).orElse(null);
            if (user == null || user.getEmail() == null || user.getEmail().isBlank()) {
                return;
            }
            String lang = user.getLanguage();
            String plan = SubscriptionPlanLabel.planName(planCode, lang);
            String date = cancelAt != null ? DATE.format(cancelAt) : "";
            String body = reminderBody(lang, planCode, date);
            try {
                notificationRepository
                        .save(PlatformNotification.builder().userId(userId).eventType("PLAN_CANCEL_REMINDER")
                                .channel("IN_APP").title(SubscriptionCancelReminderEmailLabel.TITLE.of(lang)).body(body)
                                .payload(LocalizedNotice
                                        .withTexts(l -> new NoticeText(SubscriptionCancelReminderEmailLabel.TITLE.of(l),
                                                reminderBody(l, planCode, date))))
                                .build());
            } catch (RuntimeException e) {
                log.warn("::> [BILLING] no se pudo crear la notificación in-app de recordatorio user={}: {}", userId,
                        e.getMessage());
            }
            Map<String, Object> vars = new HashMap<>();
            vars.put("title", SubscriptionCancelReminderEmailLabel.TITLE.of(lang));
            vars.put("preheader", SubscriptionCancelReminderEmailLabel.TITLE.of(lang));
            vars.put("bodyHtml", body);
            vars.put("ctaUrl", baseUrl + "/profile");
            vars.put("ctaLabel", SubscriptionCancelReminderEmailLabel.CTA.of(lang));
            vars.put("footer", "NX036");
            emailQueue.enqueue(user.getEmail(), SubscriptionCancelReminderEmailLabel.SUBJECT.of(lang),
                    "emails/notification", EmailFooter.inLanguage(vars, lang));
            log.info("::> [BILLING] Recordatorio de cancelación enviado user={} plan={} cancelAt={}", userId, plan,
                    cancelAt);
        } catch (RuntimeException e) {
            log.warn("::> [BILLING] no se pudo enviar el recordatorio de cancelación user={}: {}", userId,
                    e.getMessage());
        }
    }

    /**
     * Como {@link #planActivated(UUID, String, Instant, boolean)} pero adjuntando la FACTURA (PDF) del plan
     * al correo (solo planes de pago; la prueba no genera factura). Además crea una notificación in-app
     * (campana) para que la contratación aparezca en el buzón del usuario. Todo best-effort.
     */
    public void planActivated(UUID userId, String planCode, Instant periodEnd, boolean trial, byte[] invoicePdf,
            String invoiceFilename) {
        try {
            UserEntity user = userRepository.findById(userId).orElse(null);
            if (user == null || user.getEmail() == null || user.getEmail().isBlank()) {
                return;
            }
            String lang = user.getLanguage();
            String name = user.getDisplayName() != null ? user.getDisplayName() : "";
            String date = periodEnd != null ? DATE.format(periodEnd) : "";
            // Nombre del plan traducido al idioma del usuario (no el nombre crudo de la BD "Starter").
            String plan = SubscriptionPlanLabel.planName(planCode, lang);
            SubscriptionEmailLabel bodyText = trial
                    ? SubscriptionEmailLabel.BODY_TRIAL
                    : SubscriptionEmailLabel.BODY_PAID;
            String body = creationBody(bodyText.of(lang), name, plan, date);

            // Notificación in-app (campana): la contratación queda en el buzón del usuario.
            try {
                notificationRepository.save(PlatformNotification.builder().userId(userId).eventType("PLAN_ACTIVATED")
                        .channel("IN_APP").title(SubscriptionEmailLabel.TITLE.of(lang)).body(body)
                        .payload(LocalizedNotice.withTexts(l -> new NoticeText(SubscriptionEmailLabel.TITLE.of(l),
                                creationBody(bodyText.of(l), name, SubscriptionPlanLabel.planName(planCode, l), date))))
                        .build());
            } catch (RuntimeException e) {
                log.warn("::> [BILLING] no se pudo crear la notificación in-app de plan contratado user={}: {}", userId,
                        e.getMessage());
            }

            Map<String, Object> vars = new HashMap<>();
            vars.put("title", SubscriptionEmailLabel.TITLE.of(lang));
            vars.put("preheader", SubscriptionEmailLabel.TITLE.of(lang));
            // El correo lo pinta como HTML: el nombre del usuario entra escapado. El buzón se queda en plano.
            vars.put("bodyHtml", creationBody(bodyText.of(lang),
                    HtmlUtils.htmlEscape(name, StandardCharsets.UTF_8.name()), plan, date));
            vars.put("ctaUrl", baseUrl + "/profile");
            vars.put("ctaLabel", SubscriptionEmailLabel.CTA.of(lang));
            vars.put("footer", "NX036");
            String subject = SubscriptionEmailLabel.SUBJECT.of(lang);
            if (invoicePdf != null && invoicePdf.length > 0) {
                emailQueue.enqueueWithAttachment(user.getEmail(), subject, "emails/notification",
                        EmailFooter.inLanguage(vars, lang), invoicePdf,
                        invoiceFilename != null ? invoiceFilename : "factura.pdf");
            } else {
                emailQueue.enqueue(user.getEmail(), subject, "emails/notification", EmailFooter.inLanguage(vars, lang));
            }
            log.info("::> [BILLING] Email de plan contratado encolado user={} plan={} trial={} conFactura={}", userId,
                    plan, trial, invoicePdf != null);
        } catch (RuntimeException e) {
            log.warn("::> [BILLING] no se pudo encolar el email de plan contratado user={}: {}", userId,
                    e.getMessage());
        }
    }

    private static String creationBody(String template, String name, String plan, String date) {
        return template.replace("{name}", name).replace("{plan}", plan).replace("{date}", date).replace("  ", " ")
                .replace(" ,", ",");
    }

    private static String reminderBody(String lang, String planCode, String date) {
        return SubscriptionCancelReminderEmailLabel.BODY.of(lang)
                .replace("{plan}", SubscriptionPlanLabel.planName(planCode, lang)).replace("{date}", date);
    }
}
