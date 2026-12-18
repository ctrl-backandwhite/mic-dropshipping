package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.application.service.SavedPaymentMethodsService;
import com.nexaplatform.dropshipping.application.service.SubscriptionNotificationService;
import com.nexaplatform.dropshipping.domain.model.CustomerSubscription;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.repository.CustomerSubscriptionRepository;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.infrastructure.email.EmailDispatchConsumer;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.messaging.NexaTopics;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.NewsletterSubscriberEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PayPalPaymentMethodEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.NewsletterSubscriberRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PayPalPaymentMethodRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
class CorreosDeServicioPorIdiomaTest {

    private final CustomerSubscriptionRepository suscripciones = mock(CustomerSubscriptionRepository.class);
    private final NotificationRepository notificaciones = mock(NotificationRepository.class);
    private final UserRepository usuarios = mock(UserRepository.class);
    private final EmailQueueService correo = mock(EmailQueueService.class);

    private SubscriptionNotificationService servicioDePlanes() {
        SubscriptionNotificationService s = new SubscriptionNotificationService(suscripciones, notificaciones, usuarios,
                correo);
        ReflectionTestUtils.setField(s, "baseUrl", "https://tienda.example");
        return s;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> vars() {
        return ArgumentCaptor.forClass(Map.class);
    }

    @Test
    void elCobroFallidoSaleEnElIdiomaDelDueno() {
        UUID userId = UUID.randomUUID();
        when(suscripciones.findByStripeSubscriptionId("sub_1"))
                .thenReturn(Optional.of(CustomerSubscription.builder().userId(userId).build()));
        when(usuarios.findById(userId))
                .thenReturn(Optional.of(UserEntity.builder().email("hans@example.com").language("de").build()));

        servicioDePlanes().planPaymentFailed("sub_1");

        ArgumentCaptor<PlatformNotification> aviso = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificaciones).save(aviso.capture());
        assertThat(aviso.getValue().getTitle()).isEqualTo("Problem mit der Zahlung deines Tarifs");
        assertThat(aviso.getValue().getBody()).startsWith("Wir konnten die Gebühr");
        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(correo).enqueue(eq("hans@example.com"), eq("Problem mit der Zahlung deines Tarifs — NX036"),
                eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("ctaLabel", "Meine Zahlungsmethode prüfen")
                .containsEntry("tagline", "Mode und Accessoires").containsEntry("footerNote",
                        "Dies ist eine automatische Nachricht, bitte antworte nicht auf diese E-Mail.");
        assertThat(v.getValue().get("bodyHtml").toString()).startsWith("Wir konnten die Abbuchung");
    }

    @Test
    void sinIdiomaGuardadoElCobroFallidoSaleEnEspanol() {
        UUID userId = UUID.randomUUID();
        when(suscripciones.findByStripeSubscriptionId("sub_1"))
                .thenReturn(Optional.of(CustomerSubscription.builder().userId(userId).build()));
        when(usuarios.findById(userId)).thenReturn(Optional.of(UserEntity.builder().email("a@example.com").build()));

        servicioDePlanes().planPaymentFailed("sub_1");

        verify(correo).enqueue(eq("a@example.com"), eq("Problema con el pago de tu plan — NX036"),
                eq("emails/notification"), anyMap());
    }

    @Test
    void elPlanContratadoLlevaCabeceraYPieEnElIdiomaDelUsuario() {
        UUID userId = UUID.randomUUID();
        when(usuarios.findById(userId)).thenReturn(
                Optional.of(UserEntity.builder().email("ana@example.com").displayName("Ana").language("pt").build()));

        servicioDePlanes().planActivated(userId, "starter", Instant.parse("2027-01-01T00:00:00Z"), false);

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(correo).enqueue(eq("ana@example.com"), anyString(), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("tagline", "Moda e acessórios").containsEntry("footerNote",
                "Esta é uma mensagem automática, não responda a este e-mail.");
    }

    @Test
    void elRecordatorioDeCancelacionLlevaCabeceraYPieEnElIdiomaDelUsuario() {
        UUID userId = UUID.randomUUID();
        when(usuarios.findById(userId))
                .thenReturn(Optional.of(UserEntity.builder().email("li@example.com").language("zh").build()));

        servicioDePlanes().planCancelReminder(userId, "starter", Instant.parse("2027-01-01T00:00:00Z"));

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(correo).enqueue(eq("li@example.com"), anyString(), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("tagline", "时尚与配饰");
    }

    @Test
    void elCodigoParaBorrarUnMetodoDePagoLlevaCabeceraYPieEnSuIdioma() throws Exception {
        PayPalPaymentMethodRepository paypal = mock(PayPalPaymentMethodRepository.class);
        SavedPaymentMethodsService service = new SavedPaymentMethodsService(
                mock(com.nexaplatform.dropshipping.infrastructure.integration.stripe.StripeService.class), paypal,
                mock(com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserDefaultPaymentRepository.class),
                usuarios, mock(com.nexaplatform.dropshipping.infrastructure.security.crypto.TokenCryptoService.class),
                correo);
        UUID userId = UUID.randomUUID();
        UUID ppId = UUID.randomUUID();
        when(paypal.findById(ppId))
                .thenReturn(Optional.of(PayPalPaymentMethodEntity.builder().id(ppId).userId(userId).build()));
        when(usuarios.findById(userId))
                .thenReturn(Optional.of(UserEntity.builder().email("ana@example.com").language("it").build()));

        service.requestDelete(userId, "paypal:" + ppId);

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(correo).enqueue(eq("ana@example.com"), anyString(), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("tagline", "Moda e accessori");
        assertThat(v.getValue().get("footerNote").toString()).startsWith("Questo è un messaggio automatico");
    }

    // ───────────── puente Kafka → correo (avisos de afiliado) ─────────────

    private EmailDispatchConsumer consumer(NewsletterSubscriberRepository subs) {
        EmailDispatchConsumer c = new EmailDispatchConsumer(new ObjectMapper(), correo, usuarios, subs);
        ReflectionTestUtils.setField(c, "baseUrl", "https://tienda.test");
        return c;
    }

    private static ConsumerRecord<String, Object> evento(String topic, Map<String, Object> payload) {
        return new ConsumerRecord<>(topic, 0, 0L, "k", payload);
    }

    @Test
    void elAvisoDeKafkaUsaElIdiomaDelEventoParaCabeceraPieYBoton() {
        Map<String, Object> e = new HashMap<>();
        e.put("userEmail", "li@example.com");
        e.put("title", "新佣金");
        e.put("locale", "zh");
        e.put("ctaUrl", "/affiliate");

        consumer(mock(NewsletterSubscriberRepository.class)).onDispatch(evento(NexaTopics.NOTIFICATIONS_DISPATCH, e));

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(correo).enqueue(eq("li@example.com"), eq("新佣金"), eq("emails/notification"), v.capture());
        assertThat(v.getValue()).containsEntry("tagline", "时尚与配饰").containsEntry("ctaLabel", "查看")
                .containsEntry("footerNote", "这是一封自动邮件，请勿回复。");
    }

    @Test
    void elBoletinLlevaElPieEnElIdiomaDeCadaSuscriptorSiTieneCuenta() {
        NewsletterSubscriberRepository subs = mock(NewsletterSubscriberRepository.class);
        NewsletterSubscriberEntity con = NewsletterSubscriberEntity.builder().email("hans@example.com").token("t1")
                .build();
        NewsletterSubscriberEntity sin = NewsletterSubscriberEntity.builder().email("anonimo@example.com").token("t2")
                .build();
        when(subs.findByStatus("SUBSCRIBED")).thenReturn(List.of(con, sin));
        when(usuarios.findByEmail("hans@example.com"))
                .thenReturn(Optional.of(UserEntity.builder().email("hans@example.com").language("de").build()));
        when(usuarios.findByEmail("anonimo@example.com")).thenReturn(Optional.empty());
        Map<String, Object> e = new HashMap<>();
        e.put("subject", "Novedades");
        e.put("bodyHtml", "<p>Hola</p>");

        consumer(subs).onNewsletter(evento(NexaTopics.NEWSLETTER_SEND, e));

        ArgumentCaptor<Map<String, Object>> v = vars();
        verify(correo).enqueue(eq("hans@example.com"), eq("Novedades"), eq("emails/notification"), v.capture());
        assertThat(v.getValue())
                .containsEntry("footerNote", "Du erhältst diese E-Mail, weil du den NX036-Newsletter abonniert hast.")
                .containsEntry("unsubscribeLabel", "Abbestellen");
        verify(correo).enqueue(eq("anonimo@example.com"), eq("Novedades"), eq("emails/notification"), any(Map.class));
    }
}
