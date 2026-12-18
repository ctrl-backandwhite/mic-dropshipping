package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.ContactService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase.Status;
import com.nexaplatform.dropshipping.application.usecase.impl.NotificationUseCaseImpl;
import com.nexaplatform.dropshipping.application.usecase.impl.SupportTicketUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.model.SupportTicket;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.domain.repository.SupportTicketRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.integration.locale.LocaleHolder;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupportTicketReplyEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupportTicketReplyJpaRepository;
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
class SoporteYContactoPorIdiomaTest {

    private final NotificationRepository notificaciones = mock(NotificationRepository.class);
    private final UserRepository usuarios = mock(UserRepository.class);
    private final EmailQueueService correo = mock(EmailQueueService.class);

    @AfterEach
    void limpia() {
        LocaleHolder.clear();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> variablesDelCorreo(String asuntoEsperado) {
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        if (asuntoEsperado == null) {
            verify(correo).enqueue(anyString(), anyString(), anyString(), vars.capture());
        } else {
            verify(correo).enqueue(anyString(), eq(asuntoEsperado), anyString(), vars.capture());
        }
        return vars.getValue();
    }

    private PlatformNotification solicitud(Map<String, Object> payload) {
        UUID id = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        PlatformNotification n = PlatformNotification.builder().id(id).userId(admin).title("Contacto")
                .payload(new HashMap<>(payload)).build();
        when(notificaciones.getById(id)).thenReturn(n);
        return n;
    }

    @Test
    void elEstadoDeLaSolicitudSaleEnElIdiomaDeLaCuentaDelSolicitante() {
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(notificaciones, usuarios, correo);
        PlatformNotification n = solicitud(Map.of("email", "hans@example.com", "subject", "Meine Bestellung"));
        when(usuarios.findByEmail("hans@example.com")).thenReturn(
                Optional.of(User.builder().id(UUID.randomUUID()).email("hans@example.com").language("de").build()));

        useCase.setStatus(n.getId(), n.getUserId(), Status.RESOLVED);

        Map<String, Object> vars = variablesDelCorreo("Deine Anfrage wurde gelöst");
        assertThat(vars.get("bodyHtml").toString()).contains("Deine Anfrage „Meine Bestellung“ wurde gelöst");
        assertThat(vars.get("footerNote")).isEqualTo("Aktualisierung zum Status deiner Support-Anfrage.");
        assertThat(vars.get("tagline")).isEqualTo("Mode und Accessoires");
        ArgumentCaptor<PlatformNotification> buzon = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificaciones).save(buzon.capture());
        assertThat(buzon.getValue().getTitle()).isEqualTo("Deine Anfrage wurde gelöst");
    }

    @Test
    void sinCuentaSeUsaElIdiomaEnElQueEscribioElSolicitante() {
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(notificaciones, usuarios, correo);
        PlatformNotification n = solicitud(Map.of("email", "li@example.com", "subject", "订单", "lang", "zh"));
        when(usuarios.findByEmail("li@example.com")).thenReturn(Optional.empty());

        useCase.setStatus(n.getId(), n.getUserId(), Status.WAITING);

        assertThat(variablesDelCorreo("我们需要更多信息").get("bodyHtml").toString()).contains("“订单”");
    }

    @Test
    void sinCuentaNiIdiomaGuardadoSaleEnEspanol() {
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(notificaciones, usuarios, correo);
        PlatformNotification n = solicitud(Map.of("email", "x@example.com", "subject", "Pedido"));
        when(usuarios.findByEmail("x@example.com")).thenReturn(Optional.empty());

        useCase.setStatus(n.getId(), n.getUserId(), Status.IN_PROGRESS);

        variablesDelCorreo("Tu solicitud está en proceso");
    }

    @Test
    void laRespuestaDeSoporteEnElBuzonSaleEnElIdiomaDelDuenoDelTicket() {
        SupportTicketRepository tickets = mock(SupportTicketRepository.class);
        SupportTicketReplyJpaRepository respuestas = mock(SupportTicketReplyJpaRepository.class);
        SupportTicketUseCaseImpl useCase = new SupportTicketUseCaseImpl(tickets, respuestas, notificaciones, usuarios);
        UUID cliente = UUID.randomUUID();
        UUID agente = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();
        when(tickets.getById(ticketId)).thenReturn(
                SupportTicket.builder().id(ticketId).userId(cliente).subject("Paket fehlt").status("OPEN").build());
        when(usuarios.getById(cliente))
                .thenReturn(User.builder().id(cliente).role(UserRole.USER).language("de").build());
        when(respuestas.save(any(SupportTicketReplyEntity.class))).thenAnswer(i -> {
            SupportTicketReplyEntity e = i.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });

        useCase.addReply(ticketId, agente, true, "Es ist unterwegs");

        ArgumentCaptor<PlatformNotification> aviso = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificaciones).save(aviso.capture());
        assertThat(aviso.getValue().getTitle()).isEqualTo("Antwort vom Support: Paket fehlt");
    }

    @Test
    @SuppressWarnings("unchecked")
    void elAcuseDelFormularioSaleEnElIdiomaDeLaPeticion() {
        ContactService service = new ContactService(usuarios, notificaciones, correo);
        when(usuarios.findAll()).thenReturn(List.of());
        when(usuarios.findByEmail("anna@example.com")).thenReturn(Optional.empty());
        LocaleHolder.set("it");

        service.submit("Anna", "anna@example.com", "Ordine", "Dov'è il mio pacco?");

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(correo).enqueue(eq("anna@example.com"), eq("Abbiamo ricevuto il tuo messaggio — NX036"),
                eq("emails/contact-ack"), vars.capture());
        assertThat(vars.getValue().get("greeting")).isEqualTo("Ciao Anna,");
        assertThat(vars.getValue().get("hours")).isEqualTo("24-48 ore");
        assertThat(vars.getValue().get("footerNote").toString()).startsWith("Questo è un messaggio automatico");
        assertThat(vars.getValue().get("tagline")).isEqualTo("Moda e accessori");
    }

    @Test
    @SuppressWarnings("unchecked")
    void siElQueEscribeTieneCuentaMandaSuIdiomaSobreElDeLaPeticion() {
        ContactService service = new ContactService(usuarios, notificaciones, correo);
        when(usuarios.findAll()).thenReturn(List.of());
        when(usuarios.findByEmail("pedro@example.com")).thenReturn(
                Optional.of(User.builder().id(UUID.randomUUID()).email("pedro@example.com").language("pt").build()));
        LocaleHolder.set("en");

        service.submit("Pedro", "pedro@example.com", "Encomenda", "Onde está?");

        verify(correo).enqueue(eq("pedro@example.com"), eq("Recebemos a sua mensagem — NX036"),
                eq("emails/contact-ack"), any(Map.class));
    }

    @Test
    void laSolicitudGuardaElIdiomaEnQueSeEscribio() {
        ContactService service = new ContactService(usuarios, notificaciones, correo);
        UUID admin = UUID.randomUUID();
        when(usuarios.findAll())
                .thenReturn(List.of(User.builder().id(admin).role(UserRole.ADMIN).email("a@x.com").build()));
        when(usuarios.findByEmail(anyString())).thenReturn(Optional.empty());
        LocaleHolder.set("nl");

        service.submit("Jan", "jan@example.com", "Bestelling", "Waar is mijn pakket?");

        ArgumentCaptor<PlatformNotification> n = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificaciones).save(n.capture());
        assertThat(n.getValue().getPayload()).containsEntry("lang", "nl");
    }

    @Test
    @SuppressWarnings("unchecked")
    void laRespuestaDelAdminLlevaPieYCabeceraDelIdiomaDelUsuario() {
        ContactService service = new ContactService(usuarios, notificaciones, correo);
        when(usuarios.findByEmail("marie@example.com")).thenReturn(
                Optional.of(User.builder().id(UUID.randomUUID()).email("marie@example.com").language("fr").build()));
        // El admin trabaja en español: su idioma NO decide el del correo de quien recibe.
        LocaleHolder.set("es");

        service.replyTo("marie@example.com", "Votre colis", "Il arrive demain.");

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(correo).enqueue(eq("marie@example.com"), eq("Votre colis"), eq("emails/notification"), vars.capture());
        assertThat(vars.getValue().get("footerNote"))
                .isEqualTo("Réponse de notre équipe d'assistance à votre demande.");
        assertThat(vars.getValue().get("tagline")).isEqualTo("Mode et accessoires");
    }
}
