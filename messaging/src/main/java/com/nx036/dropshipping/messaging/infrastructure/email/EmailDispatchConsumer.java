package com.nx036.dropshipping.messaging.infrastructure.email;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.common.infrastructure.messaging.NexaTopics;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.EmailFooter;
import com.nx036.dropshipping.messaging.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.NewsletterSubscriberEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.NewsletterSubscriberRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Kafka → email bridge for the monolith (the order/affiliate/newsletter events used to be
 * consumed by an external notification service). Renders the branded Thymeleaf template and
 * enqueues the email via {@link EmailQueueService}; marketing emails respect the user opt-out.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailDispatchConsumer {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String BODYHTML = "bodyHtml";
    private static final String TITLE = "title";

    private final ObjectMapper objectMapper;
    private final EmailQueueService emailQueue;
    private final UserRepository userRepository;
    private final NewsletterSubscriberRepository subscriberRepository;

    @Value("${nexadrop.storefront.base-url:http://localhost:3003}")
    private String baseUrl;

    /** Single transactional / event notification → one branded email. */
    @KafkaListener(topics = NexaTopics.NOTIFICATIONS_DISPATCH, groupId = "nexadrop-email-dispatch")
    public void onDispatch(ConsumerRecord<String, Object> event) {
        try {
            JsonNode n = objectMapper.valueToTree(event.value());
            String email = text(n, "userEmail");
            String title = text(n, TITLE);
            if (email == null || email.isBlank() || title == null || title.isBlank()) {
                return; // not an email-bearing notification
            }
            boolean marketing = n.path("marketing").asBoolean(false);
            if (marketing && isOptedOut(email)) {
                log.debug("Skipping marketing email to {} (opted out)", email);
                return;
            }
            Map<String, Object> vars = new HashMap<>();
            vars.put(TITLE, title);
            vars.put("body", text(n, "body"));
            vars.put(BODYHTML, text(n, BODYHTML));
            vars.put("ctaUrl", absolute(text(n, "ctaUrl")));
            // El evento lleva el idioma de su destinatario («locale»): cabecera, pie y botón por defecto en él.
            String lang = Languages.shortened(text(n, "locale"));
            String cta = text(n, "ctaLabel");
            vars.put("ctaLabel", cta != null && !cta.isBlank() ? cta : ServiceNoticeLabel.CTA_VIEW.of(lang));
            vars.put("preheader", text(n, "preheader"));
            emailQueue.enqueue(email, title, "emails/notification", EmailFooter.inLanguage(vars, lang));
        } catch (RuntimeException e) {
            log.warn("email dispatch failed: {}", e.getMessage());
        }
    }

    /** Newsletter fan-out: one event → an email per subscribed recipient. */
    @KafkaListener(topics = NexaTopics.NEWSLETTER_SEND, groupId = "nexadrop-newsletter")
    public void onNewsletter(ConsumerRecord<String, Object> event) {
        try {
            JsonNode n = objectMapper.valueToTree(event.value());
            String subject = text(n, "subject");
            String bodyHtml = text(n, BODYHTML);
            if (subject == null || bodyHtml == null) {
                return;
            }
            int sent = 0;
            for (NewsletterSubscriberEntity sub : subscriberRepository.findByStatus("SUBSCRIBED")) {
                Map<String, Object> vars = new HashMap<>();
                vars.put(TITLE, subject);
                vars.put(BODYHTML, bodyHtml);
                vars.put("unsubscribeUrl", baseUrl + "/newsletter/unsubscribe?token=" + sub.getToken());
                // El asunto y el cuerpo los escribe el admin en un solo idioma; el resto del correo va en el del
                // suscriptor si tiene cuenta (y en español si no).
                String lang = Languages
                        .shortened(userRepository.findByEmail(sub.getEmail()).map(u -> u.getLanguage()).orElse(null));
                vars.put("footerNote", ServiceNoticeLabel.NEWSLETTER_FOOTER.of(lang));
                vars.put("unsubscribeLabel", ServiceNoticeLabel.NEWSLETTER_UNSUBSCRIBE.of(lang));
                emailQueue.enqueue(sub.getEmail(), subject, "emails/notification", EmailFooter.inLanguage(vars, lang));
                sent++;
            }
            log.info("::> [NEWSLETTER] queued {} emails", sent);
        } catch (RuntimeException e) {
            log.warn("newsletter dispatch failed: {}", e.getMessage());
        }
    }

    private boolean isOptedOut(String email) {
        return userRepository.findByEmail(email).map(u -> u.isMarketingOptOut()).orElse(false);
    }

    /**
     * URL absoluta del botón del email. El orden de comprobación importa: una URL que ya es absoluta se
     * respeta tal cual (puede apuntar fuera del escaparate); solo las rutas relativas se prefijan con la
     * base pública, garantizando la barra separadora.
     */
    private String absolute(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        if (url.startsWith("http")) {
            return url;
        }
        return url.startsWith("/") ? baseUrl + url : baseUrl + "/" + url;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }
}
