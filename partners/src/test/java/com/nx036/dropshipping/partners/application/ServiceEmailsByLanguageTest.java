package com.nx036.dropshipping.partners.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.infrastructure.messaging.NexaTopics;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailDispatchConsumer;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.NewsletterSubscriberEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.NewsletterSubscriberRepository;
import com.nx036.dropshipping.orders.application.service.SavedPaymentMethodsService;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.PayPalPaymentMethodEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.PayPalPaymentMethodRepository;
import com.nx036.dropshipping.partners.application.service.SubscriptionNotificationService;
import com.nx036.dropshipping.partners.domain.model.CustomerSubscription;
import com.nx036.dropshipping.partners.domain.repository.CustomerSubscriptionRepository;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Qué se rompía: el cobro fallido del plan salía siempre en español (buzón, correo, asunto y botón), y los
 * correos de plan, de borrado de método de pago y de avisos de afiliado llevaban la cabecera «Moda y
 * complementos» y el pie «Este es un mensaje automático…» en español aunque el cuerpo estuviera en el idioma
 * del usuario. El idioma de cada correo es el de su DESTINATARIO.
 */
class ServiceEmailsByLanguageTest {

    private final CustomerSubscriptionRepository subscriptions = mock(CustomerSubscriptionRepository.class);
    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final EmailQueueService email = mock(EmailQueueService.class);

    private SubscriptionNotificationService planService() {
        SubscriptionNotificationService s = new SubscriptionNotificationService(subscriptions, notifications, users,
                email);
        ReflectionTestUtils.setField(s, "baseUrl", "https://tienda.example");
        return s;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> vars() {
        return ArgumentCaptor.forClass(Map.class);
    }

    @Test
    void failedChargeGoesOutInTheOwnersLanguage() {
        UUID userId = UUID.randomUUID();
        when(subscriptions.findByStripeSubscriptionId("sub_1"))
                .thenReturn(Optional.of(CustomerSubscription.builder().userId(userId).build()));
        when(users.findById(userId))
                .thenReturn(Optional.of(UserEntity.builder().email("hans@example.com").language("de").build()));

        planService().planPaymentFailed("sub_1");

        ArgumentCaptor<PlatformNotification> notice = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notifications).save(notice.capture());
        assertThat(notice.getValue().getTitle()).isEqualTo("Problem mit der Zahlung deines Tarifs");
        assertThat(notice.getValue().getBody()).startsWith("Wir konnten die Gebühr");
        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(email).enqueue(eq("hans@example.com"), eq("Problem mit der Zahlung deines Tarifs — NX036"),
                eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("ctaLabel", "Meine Zahlungsmethode prüfen").containsEntry("footerNote",
                "Dies ist eine automatische Nachricht, bitte antworte nicht auf diese E-Mail.");
        assertThat(v.getValue().get("bodyHtml").toString()).startsWith("Wir konnten die Abbuchung");
    }

    @Test
    void withoutSavedLanguageTheFailedChargeGoesOutInSpanish() {
        UUID userId = UUID.randomUUID();
        when(subscriptions.findByStripeSubscriptionId("sub_1"))
                .thenReturn(Optional.of(CustomerSubscription.builder().userId(userId).build()));
        when(users.findById(userId)).thenReturn(Optional.of(UserEntity.builder().email("a@example.com").build()));

        planService().planPaymentFailed("sub_1");

        verify(email).enqueue(eq("a@example.com"), eq("Problema con el pago de tu plan — NX036"),
                eq("emails/notification"), anyMap());
    }

    @Test
    void subscribedPlanHasHeaderAndFooterInTheUserLanguage() {
        UUID userId = UUID.randomUUID();
        when(users.findById(userId)).thenReturn(
                Optional.of(UserEntity.builder().email("ana@example.com").displayName("Ana").language("pt").build()));

        planService().planActivated(userId, "starter", Instant.parse("2027-01-01T00:00:00Z"), false);

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(email).enqueue(eq("ana@example.com"), anyString(), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("footerNote",
                "Esta é uma mensagem automática, não responda a este e-mail.");
    }

    @Test
    void cancellationReminderHasHeaderAndFooterInTheUserLanguage() {
        UUID userId = UUID.randomUUID();
        when(users.findById(userId))
                .thenReturn(Optional.of(UserEntity.builder().email("li@example.com").language("zh").build()));

        planService().planCancelReminder(userId, "starter", Instant.parse("2027-01-01T00:00:00Z"));

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(email).enqueue(eq("li@example.com"), anyString(), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).doesNotContainKey("tagline");
    }

    @Test
    void codeToDeleteAPaymentMethodHasHeaderAndFooterInTheirLanguage() throws Exception {
        PayPalPaymentMethodRepository paypal = mock(PayPalPaymentMethodRepository.class);
        SavedPaymentMethodsService service = new SavedPaymentMethodsService(
                mock(com.nx036.dropshipping.orders.infrastructure.integration.stripe.StripeService.class), paypal,
                mock(com.nx036.dropshipping.orders.infrastructure.persistence.repository.UserDefaultPaymentRepository.class),
                users, mock(com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService.class),
                email);
        UUID userId = UUID.randomUUID();
        UUID ppId = UUID.randomUUID();
        when(paypal.findById(ppId))
                .thenReturn(Optional.of(PayPalPaymentMethodEntity.builder().id(ppId).userId(userId).build()));
        when(users.findById(userId))
                .thenReturn(Optional.of(UserEntity.builder().email("ana@example.com").language("it").build()));

        service.requestDelete(userId, "paypal:" + ppId);

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(email).enqueue(eq("ana@example.com"), anyString(), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).doesNotContainKey("tagline");
        assertThat(v.getValue().get("footerNote").toString()).startsWith("Questo è un messaggio automatico");
    }

    // ───────────── puente Kafka → correo (avisos de afiliado) ─────────────

    private EmailDispatchConsumer consumer(NewsletterSubscriberRepository subs) {
        EmailDispatchConsumer c = new EmailDispatchConsumer(new ObjectMapper(), email, users, subs);
        ReflectionTestUtils.setField(c, "baseUrl", "https://tienda.test");
        return c;
    }

    private static ConsumerRecord<String, Object> event(String topic, Map<String, Object> payload) {
        return new ConsumerRecord<>(topic, 0, 0L, "k", payload);
    }

    @Test
    void kafkaNoticeUsesEventLanguageForHeaderFooterAndButton() {
        Map<String, Object> e = new HashMap<>();
        e.put("userEmail", "li@example.com");
        e.put("title", "新佣金");
        e.put("locale", "zh");
        e.put("ctaUrl", "/affiliate");

        consumer(mock(NewsletterSubscriberRepository.class)).onDispatch(event(NexaTopics.NOTIFICATIONS_DISPATCH, e));

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(email).enqueue(eq("li@example.com"), eq("新佣金"), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("ctaLabel", "查看").containsEntry("footerNote", "这是一封自动邮件，请勿回复。");
    }

    @Test
    void newsletterFooterUsesEachSubscriberLanguageIfTheyHaveAnAccount() {
        NewsletterSubscriberRepository subs = mock(NewsletterSubscriberRepository.class);
        NewsletterSubscriberEntity withIt = NewsletterSubscriberEntity.builder().email("hans@example.com").token("t1")
                .build();
        NewsletterSubscriberEntity without = NewsletterSubscriberEntity.builder().email("anonimo@example.com")
                .token("t2").build();
        when(subs.findByStatus("SUBSCRIBED")).thenReturn(List.of(withIt, without));
        when(users.findByEmail("hans@example.com"))
                .thenReturn(Optional.of(UserEntity.builder().email("hans@example.com").language("de").build()));
        when(users.findByEmail("anonimo@example.com")).thenReturn(Optional.empty());
        Map<String, Object> e = new HashMap<>();
        e.put("subject", "Novedades");
        e.put("bodyHtml", "<p>Hola</p>");

        consumer(subs).onNewsletter(event(NexaTopics.NEWSLETTER_SEND, e));

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(email).enqueue(eq("hans@example.com"), eq("Novedades"), eq("emails/notification"), v.capture());
        assertThat(v.getValue())
                .containsEntry("footerNote", "Du erhältst diese E-Mail, weil du den NX036-Newsletter abonniert hast.")
                .containsEntry("unsubscribeLabel", "Abbestellen");
        verify(email).enqueue(eq("anonimo@example.com"), eq("Novedades"), eq("emails/notification"), any(Map.class));
    }
}
