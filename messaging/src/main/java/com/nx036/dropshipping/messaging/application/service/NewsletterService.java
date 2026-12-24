package com.nx036.dropshipping.messaging.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.common.infrastructure.messaging.NexaTopics;
import com.nx036.dropshipping.common.infrastructure.messaging.outbox.EventPublisher;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import com.nx036.dropshipping.messaging.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.NewsletterCampaignEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.NewsletterSubscriberEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.NewsletterCampaignRepository;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.NewsletterSubscriberRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Newsletter: subscribe / unsubscribe and admin send. Sending publishes a single
 * {@code newsletter.send} event to Kafka; the {@code EmailDispatchConsumer} fans it out to all
 * subscribed recipients with the branded template (DROP email/newsletter feature).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NewsletterService {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String SUBSCRIBED = "SUBSCRIBED";
    /** Alta pedida pero aún sin confirmar desde el buzón. A estos NO se les envía nada. */
    private static final String PENDING = "PENDING";

    private final NewsletterSubscriberRepository subscriberRepo;
    private final NewsletterCampaignRepository campaignRepo;
    private final EventPublisher eventPublisher;
    private final EmailQueueService emailQueueService;

    @Value("${nexadrop.storefront.base-url:http://localhost:3003}")
    private String storefrontBaseUrl;

    /** Resultado de suscribir: el estado final y si el correo YA estaba suscrito (para el aviso al usuario). */
    public record SubscribeResult(String status, boolean alreadySubscribed) {
    }

    @Transactional
    public SubscribeResult subscribe(String email, UUID userId, String source) {
        if (email == null || email.isBlank()) {
            throw new BusinessException(MessagingErrorCode.EMAIL_REQUIRED);
        }
        String normalized = email.trim().toLowerCase();
        NewsletterSubscriberEntity sub = subscriberRepo.findByEmailIgnoreCase(normalized).orElse(null);
        // Idempotente: un mismo correo NUNCA crea filas duplicadas (además del UNIQUE(email) en BD). Si ya
        // estaba suscrito, lo indicamos para que el front muestre "ya estabas suscrito" en vez de "gracias".
        boolean alreadySubscribed = sub != null && SUBSCRIBED.equals(sub.getStatus());
        if (alreadySubscribed) {
            return new SubscribeResult(SUBSCRIBED, true);
        }
        // DOBLE OPT-IN: el alta nace PENDIENTE y sólo pasa a SUBSCRIBED cuando alguien pulsa el enlace
        // que llega a ese buzón. Antes bastaba con escribir una dirección en el formulario, de modo que
        // cualquiera podía dar de alta el correo de otra persona; y ante una reclamación no había forma
        // de demostrar que el titular hubiera consentido nada. El clic en su propio correo es esa prueba.
        if (sub == null) {
            sub = NewsletterSubscriberEntity.builder().email(normalized).userId(userId).status(PENDING)
                    .token(UUID.randomUUID().toString().replace("-", "")).source(source != null ? source : "storefront")
                    .build();
        } else {
            sub.setStatus(PENDING);
            if (userId != null) {
                sub.setUserId(userId);
            }
        }
        NewsletterSubscriberEntity saved = subscriberRepo.save(sub);
        sendConfirmation(saved);
        return new SubscribeResult(saved.getStatus(), false);
    }

    /**
     * Confirma el alta con el testigo que viajó en el correo. Es el momento en que el consentimiento
     * queda acreditado: quien pulsa tiene acceso al buzón, que es lo que no podía saberse al pedirlo.
     */
    @Transactional
    public boolean confirm(String token) {
        return subscriberRepo.findByToken(token).map(s -> {
            if (SUBSCRIBED.equals(s.getStatus())) {
                return true; // pulsar dos veces el enlace no puede fallar
            }
            s.setStatus(SUBSCRIBED);
            s.setConfirmedAt(Instant.now());
            subscriberRepo.save(s);
            return true;
        }).orElse(false);
    }

    /** El correo con el enlace de confirmación. Nunca tumba el alta: la fila pendiente ya está guardada. */
    private void sendConfirmation(NewsletterSubscriberEntity sub) {
        try {
            // El suscriptor no tiene cuenta ni idioma guardado: se escribe en el de la petición con la que se
            // apunta (X-Lang). Antes salía en español para todo el mundo.
            String lang = LocaleHolder.get();
            emailQueueService.enqueue(sub.getEmail(), ServiceNoticeLabel.NEWS_CONFIRM_SUBJECT.of(lang),
                    "emails/welcome",
                    Map.of("title", ServiceNoticeLabel.NEWS_CONFIRM_TITLE.of(lang), "bodyHtml",
                            ServiceNoticeLabel.NEWS_CONFIRM_BODY.of(lang), "ctaLabel",
                            ServiceNoticeLabel.NEWS_CONFIRM_CTA.of(lang), "ctaUrl",
                            storefrontBaseUrl + "/newsletter/confirm?token=" + sub.getToken(), "icon", "circle-check",
                            "lang", lang));
        } catch (RuntimeException e) {
            log.warn("::> [NEWSLETTER] No se pudo enviar la confirmación a un alta pendiente: {}", e.getMessage());
        }
    }

    @Transactional
    public boolean unsubscribe(String token) {
        return subscriberRepo.findByToken(token).map(s -> {
            s.setStatus("UNSUBSCRIBED");
            subscriberRepo.save(s);
            return true;
        }).orElse(false);
    }

    @Transactional(readOnly = true)
    public long subscriberCount() {
        return subscriberRepo.countByStatus(SUBSCRIBED);
    }

    @Transactional(readOnly = true)
    public List<NewsletterCampaignEntity> recentCampaigns() {
        return campaignRepo.findTop20ByOrderByCreatedAtDesc();
    }

    /** Admin send: record the campaign and publish the fan-out event to Kafka. */
    @Transactional
    public NewsletterCampaignEntity send(String subject, String bodyHtml) {
        if (subject == null || subject.isBlank() || bodyHtml == null || bodyHtml.isBlank()) {
            throw new BusinessException(MessagingErrorCode.NEWSLETTER_CONTENT_REQUIRED);
        }
        int recipients = (int) subscriberRepo.countByStatus(SUBSCRIBED);
        NewsletterCampaignEntity campaign = campaignRepo.save(NewsletterCampaignEntity.builder().subject(subject)
                .bodyHtml(bodyHtml).recipients(recipients).status("SENT").build());
        eventPublisher.publish(NexaTopics.NEWSLETTER_SEND, "Newsletter", campaign.getId().toString(),
                campaign.getId().toString(),
                Map.of("subject", subject, "bodyHtml", bodyHtml, "campaignId", campaign.getId().toString()));
        log.info("::> [NEWSLETTER] campaign {} → {} recipients", campaign.getId(), recipients);
        return campaign;
    }
}
