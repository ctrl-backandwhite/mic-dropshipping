package com.nx036.dropshipping.messaging.application;

import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.ContactService;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.Status;
import com.nx036.dropshipping.messaging.application.usecase.impl.NotificationUseCaseImpl;
import com.nx036.dropshipping.messaging.application.usecase.impl.SupportTicketUseCaseImpl;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.model.SupportTicket;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.domain.repository.SupportTicketRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.SupportTicketReplyEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.SupportTicketReplyJpaRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Qué se rompía: los correos y avisos de soporte (estado de la solicitud, respuesta del ticket, acuse del
 * formulario de contacto, respuesta del admin) salían siempre en español, y varios sin cabecera ni pie del
 * idioma del destinatario. El estado de una solicitud va a quien la envió: su cuenta manda; sin cuenta, el
 * idioma en el que escribió (guardado en la solicitud).
 */
class SupportAndContactByLanguageTest {

    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final EmailQueueService email = mock(EmailQueueService.class);

    @AfterEach
    void clean() {
        LocaleHolder.clear();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> emailVariables(String expectedSubject) {
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        if (expectedSubject == null) {
            verify(email).enqueue(anyString(), anyString(), anyString(), vars.capture());
        } else {
            verify(email).enqueue(anyString(), eq(expectedSubject), anyString(), vars.capture());
        }
        return vars.getValue();
    }

    private PlatformNotification request(Map<String, Object> payload) {
        UUID id = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        PlatformNotification n = PlatformNotification.builder().id(id).userId(admin).title("Contacto")
                .payload(new HashMap<>(payload)).build();
        when(notifications.getById(id)).thenReturn(n);
        return n;
    }

    @Test
    void theRequestStatusIsInTheApplicantAccountLanguage() {
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(notifications, users, email);
        PlatformNotification n = request(Map.of("email", "hans@example.com", "subject", "Meine Bestellung"));
        when(users.findByEmail("hans@example.com")).thenReturn(
                Optional.of(User.builder().id(UUID.randomUUID()).email("hans@example.com").language("de").build()));

        useCase.setStatus(n.getId(), n.getUserId(), Status.RESOLVED);

        Map<String, Object> vars = emailVariables("Deine Anfrage wurde gelöst");
        assertThat(vars.get("bodyHtml").toString()).contains("Deine Anfrage „Meine Bestellung“ wurde gelöst");
        assertThat(vars.get("footerNote")).isEqualTo("Aktualisierung zum Status deiner Support-Anfrage.");
        assertThat(vars).doesNotContainKey("tagline");
        ArgumentCaptor<PlatformNotification> inbox = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notifications).save(inbox.capture());
        assertThat(inbox.getValue().getTitle()).isEqualTo("Deine Anfrage wurde gelöst");
    }

    @Test
    void withoutAccountTheLanguageTheApplicantWroteInIsUsed() {
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(notifications, users, email);
        PlatformNotification n = request(Map.of("email", "li@example.com", "subject", "订单", "lang", "zh"));
        when(users.findByEmail("li@example.com")).thenReturn(Optional.empty());

        useCase.setStatus(n.getId(), n.getUserId(), Status.WAITING);

        assertThat(emailVariables("我们需要更多信息").get("bodyHtml").toString()).contains("“订单”");
    }

    @Test
    void withoutAccountOrStoredLanguageItIsInSpanish() {
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(notifications, users, email);
        PlatformNotification n = request(Map.of("email", "x@example.com", "subject", "Pedido"));
        when(users.findByEmail("x@example.com")).thenReturn(Optional.empty());

        useCase.setStatus(n.getId(), n.getUserId(), Status.IN_PROGRESS);

        emailVariables("Tu solicitud está en proceso");
    }

    @Test
    void theSupportReplyInTheInboxIsInTheTicketOwnerLanguage() {
        SupportTicketRepository tickets = mock(SupportTicketRepository.class);
        SupportTicketReplyJpaRepository replies = mock(SupportTicketReplyJpaRepository.class);
        SupportTicketUseCaseImpl useCase = new SupportTicketUseCaseImpl(tickets, replies, notifications, users);
        UUID client = UUID.randomUUID();
        UUID agent = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();
        when(tickets.getById(ticketId)).thenReturn(
                SupportTicket.builder().id(ticketId).userId(client).subject("Paket fehlt").status("OPEN").build());
        when(users.getById(client)).thenReturn(User.builder().id(client).role(UserRole.USER).language("de").build());
        when(replies.save(any(SupportTicketReplyEntity.class))).thenAnswer(i -> {
            SupportTicketReplyEntity e = i.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });

        useCase.addReply(ticketId, agent, true, "Es ist unterwegs");

        ArgumentCaptor<PlatformNotification> notice = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notifications).save(notice.capture());
        assertThat(notice.getValue().getTitle()).isEqualTo("Antwort vom Support: Paket fehlt");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theFormAcknowledgementIsInTheRequestLanguage() {
        ContactService service = new ContactService(users, notifications, email);
        when(users.findAll()).thenReturn(List.of());
        when(users.findByEmail("anna@example.com")).thenReturn(Optional.empty());
        LocaleHolder.set("it");

        service.submit("Anna", "anna@example.com", "Ordine", "Dov'è il mio pacco?");

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(email).enqueue(eq("anna@example.com"), eq("Abbiamo ricevuto il tuo messaggio — NX036"),
                eq("emails/contact-ack"), vars.capture());
        assertThat(vars.getValue().get("greeting")).isEqualTo("Ciao Anna,");
        assertThat(vars.getValue().get("hours")).isEqualTo("il prima possibile");
        assertThat(vars.getValue().get("footerNote").toString()).startsWith("Questo è un messaggio automatico");
        assertThat(vars.getValue()).doesNotContainKey("tagline");
    }

    @Test
    @SuppressWarnings("unchecked")
    void ifTheWriterHasAnAccountItsLanguagePrevailsOverTheRequestOne() {
        ContactService service = new ContactService(users, notifications, email);
        when(users.findAll()).thenReturn(List.of());
        when(users.findByEmail("pedro@example.com")).thenReturn(
                Optional.of(User.builder().id(UUID.randomUUID()).email("pedro@example.com").language("pt").build()));
        LocaleHolder.set("en");

        service.submit("Pedro", "pedro@example.com", "Encomenda", "Onde está?");

        verify(email).enqueue(eq("pedro@example.com"), eq("Recebemos a sua mensagem — NX036"), eq("emails/contact-ack"),
                any(Map.class));
    }

    @Test
    void theRequestStoresTheLanguageItWasWrittenIn() {
        ContactService service = new ContactService(users, notifications, email);
        UUID admin = UUID.randomUUID();
        when(users.findAll())
                .thenReturn(List.of(User.builder().id(admin).role(UserRole.ADMIN).email("a@x.com").build()));
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());
        LocaleHolder.set("nl");

        service.submit("Jan", "jan@example.com", "Bestelling", "Waar is mijn pakket?");

        ArgumentCaptor<PlatformNotification> n = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notifications).save(n.capture());
        assertThat(n.getValue().getPayload()).containsEntry("lang", "nl");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theAdminReplyHasHeaderAndFooterInTheUserLanguage() {
        ContactService service = new ContactService(users, notifications, email);
        when(users.findByEmail("marie@example.com")).thenReturn(
                Optional.of(User.builder().id(UUID.randomUUID()).email("marie@example.com").language("fr").build()));
        // El admin trabaja en español: su idioma NO decide el del correo de quien recibe.
        LocaleHolder.set("es");

        service.replyTo("marie@example.com", "Votre colis", "Il arrive demain.");

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(email).enqueue(eq("marie@example.com"), eq("Votre colis"), eq("emails/notification"), vars.capture());
        assertThat(vars.getValue().get("footerNote"))
                .isEqualTo("Réponse de notre équipe d'assistance à votre demande.");
        assertThat(vars.getValue()).doesNotContainKey("tagline");
    }
}
