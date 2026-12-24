package com.nx036.dropshipping.application;

import com.nx036.dropshipping.application.service.LocalizedNotice;
import com.nx036.dropshipping.application.usecase.impl.SupportTicketUseCaseImpl;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.domain.enums.ServiceNoticeLabel;
import com.nx036.dropshipping.domain.enums.UserRole;
import com.nx036.dropshipping.domain.model.PlatformNotification;
import com.nx036.dropshipping.domain.model.SupportTicket;
import com.nx036.dropshipping.domain.model.SupportTicketReply;
import com.nx036.dropshipping.domain.model.User;
import com.nx036.dropshipping.domain.repository.NotificationRepository;
import com.nx036.dropshipping.domain.repository.SupportTicketRepository;
import com.nx036.dropshipping.domain.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.persistence.entity.SupportTicketReplyEntity;
import com.nx036.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.SupportTicketReplyJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Hilo de mensajes de un ticket de soporte.
 *
 * <p>Dos cosas que no se pueden romper: el ticket de un cliente no lo puede leer ni contestar otro
 * cliente —y la negativa se da como "no existe", para no confirmar que el ticket existe— y el lado del
 * mensaje (cliente o soporte) se DERIVA de quién escribe, no viaja en la petición: si viajara, cualquiera
 * podría hacerse pasar por soporte en su propio hilo.
 */
class Cov08SupportTicketRepliesTest {

    private SupportTicketRepository ticketRepository;
    private SupportTicketReplyJpaRepository replyRepository;
    private NotificationRepository notificationRepository;
    private UserRepository userRepository;
    private SupportTicketUseCaseImpl useCase;

    private final UUID ticketId = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private final UUID customerId = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private final UUID agentId = UUID.fromString("77777777-7777-7777-7777-777777777777");

    @BeforeEach
    void setUp() {
        ticketRepository = mock(SupportTicketRepository.class);
        replyRepository = mock(SupportTicketReplyJpaRepository.class);
        notificationRepository = mock(NotificationRepository.class);
        userRepository = mock(UserRepository.class);
        useCase = new SupportTicketUseCaseImpl(ticketRepository, replyRepository, notificationRepository,
                userRepository);
        when(replyRepository.save(any(SupportTicketReplyEntity.class))).thenAnswer(i -> {
            SupportTicketReplyEntity e = i.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });
    }

    private SupportTicket existingTicket(String status) {
        SupportTicket ticket = SupportTicket.builder().id(ticketId).userId(customerId).subject("No me llega")
                .status(status).build();
        when(ticketRepository.getById(ticketId)).thenReturn(ticket);
        return ticket;
    }

    private static SupportTicketReplyEntity message(UUID authorId, String body) {
        SupportTicketReplyEntity e = SupportTicketReplyEntity.builder().ticketId(UUID.randomUUID()).authorId(authorId)
                .body(body).createdAt(Instant.now()).build();
        e.setId(UUID.randomUUID());
        return e;
    }

    // ─────────────────────── permisos ───────────────────────

    @Test
    void anotherCustomerCannotReadTheThreadAndGetsNotFound() {
        existingTicket("OPEN");
        UUID intruder = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.listReplies(ticketId, intruder, false)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void anotherCustomerCannotWriteInTheThreadEither() {
        existingTicket("OPEN");
        UUID intruder = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.addReply(ticketId, intruder, false, "hola"))
                .isInstanceOf(NotFoundException.class);
        verify(replyRepository, never()).save(any());
    }

    @Test
    void anAdminCanReadAnyThread() {
        existingTicket("OPEN");
        when(replyRepository.findByTicketIdOrderByCreatedAtAsc(ticketId))
                .thenReturn(List.of(message(customerId, "No me llega el pedido")));

        List<SupportTicketReply> thread = useCase.listReplies(ticketId, agentId, true);

        assertThat(thread).hasSize(1);
    }

    @Test
    void anUnknownTicketGivesNotFoundBothOnReadAndWrite() {
        when(ticketRepository.getById(ticketId)).thenReturn(null);

        assertThatThrownBy(() -> useCase.listReplies(ticketId, customerId, true)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.addReply(ticketId, customerId, true, "hola"))
                .isInstanceOf(NotFoundException.class);
    }

    // ─────────────────────── lado del mensaje ───────────────────────

    @Test
    void theMessageSideIsInferredFromTheWriterNotFromTheRequest() {
        existingTicket("OPEN");
        when(replyRepository.findByTicketIdOrderByCreatedAtAsc(ticketId))
                .thenReturn(List.of(message(customerId, "No me llega"), message(agentId, "Lo revisamos")));

        List<SupportTicketReply> thread = useCase.listReplies(ticketId, customerId, false);

        assertThat(thread).extracting(SupportTicketReply::fromSupport).containsExactly(false, true);
    }

    @Test
    void theOwnersMessageIsNeverMarkedAsSupportEvenIfAdmin() {
        // Un admin que abre su propio ticket sigue siendo el cliente de ese hilo.
        existingTicket("OPEN");

        SupportTicketReply stored = useCase.addReply(ticketId, customerId, true, "sigo esperando");

        assertThat(stored.fromSupport()).isFalse();
    }

    // ─────────────────────── contenido ───────────────────────

    @Test
    void anEmptyMessageIsRejected() {
        assertThatThrownBy(() -> useCase.addReply(ticketId, customerId, false, "   "))
                .isInstanceOf(BusinessException.class);
        verify(replyRepository, never()).save(any());
    }

    @Test
    void aMissingMessageIsRejected() {
        assertThatThrownBy(() -> useCase.addReply(ticketId, customerId, false, null))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void theMessageIsStoredWithoutExtraSpaces() {
        existingTicket("OPEN");

        SupportTicketReply stored = useCase.addReply(ticketId, customerId, false, "  hola  ");

        assertThat(stored.body()).isEqualTo("hola");
    }

    // ─────────────────────── reapertura ───────────────────────

    @Test
    void ifTheCustomerWritesOnAResolvedTicketItReopens() {
        // Sin esto, la respuesta del cliente caería en un ticket cerrado que nadie vuelve a mirar.
        SupportTicket ticket = existingTicket("RESOLVED");

        useCase.addReply(ticketId, customerId, false, "sigue sin llegar");

        assertThat(ticket.getStatus()).isEqualTo("OPEN");
        verify(ticketRepository).update(ticket);
    }

    @Test
    void ifSupportWritesTheResolvedTicketStaysResolved() {
        SupportTicket ticket = existingTicket("RESOLVED");

        useCase.addReply(ticketId, agentId, true, "te confirmamos el reembolso");

        assertThat(ticket.getStatus()).isEqualTo("RESOLVED");
        verify(ticketRepository, never()).update(any());
    }

    // ─────────────────────── avisos ───────────────────────

    @Test
    void theSupportReplyNotifiesTheTicketOwner() {
        existingTicket("OPEN");

        useCase.addReply(ticketId, agentId, true, "Ya está en camino");

        ArgumentCaptor<PlatformNotification> notice = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(notice.capture());
        assertThat(notice.getValue().getUserId()).isEqualTo(customerId);
        assertThat(notice.getValue().getEventType()).isEqualTo("SUPPORT_REPLY");
        assertThat(notice.getValue().getTitle()).contains("No me llega");

        PlatformNotification inGerman = new LocalizedNotice(mock(ProductRepository.class),
                mock(CategoryRepository.class)).en("de", List.of(notice.getValue())).getFirst();
        assertThat(inGerman.getTitle())
                .startsWith(ServiceNoticeLabel.SUPPORT_REPLY_TITLE.of("de", Map.of("subject", "No me llega")));
        assertThat(inGerman.getBody()).as("lo que escribe el agente no se toca").isEqualTo("Ya está en camino");
    }

    @Test
    void theCustomerMessageNotifiesAllAdmins() {
        existingTicket("OPEN");
        when(userRepository.findAll())
                .thenReturn(List.of(User.builder().id(UUID.randomUUID()).role(UserRole.ADMIN).build(),
                        User.builder().id(UUID.randomUUID()).role(UserRole.ADMIN).build(),
                        User.builder().id(customerId).role(UserRole.USER).build()));

        useCase.addReply(ticketId, customerId, false, "sigo esperando");

        verify(notificationRepository, times(2)).save(any(PlatformNotification.class));
    }

    @Test
    void theNoticeCarriesOnlyAnExcerptOfTheMessage() {
        // El aviso es un resumen: un mensaje de miles de caracteres no cabe en la bandeja del panel.
        existingTicket("OPEN");

        useCase.addReply(ticketId, agentId, true, "z".repeat(500));

        ArgumentCaptor<PlatformNotification> notice = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(notice.capture());
        assertThat(notice.getValue().getBody()).hasSize(121).endsWith("…");
    }

    // ─────────────────────── listados ───────────────────────

    @Test
    void theUnfilteredAdminListBringsAllTickets() {
        useCase.adminList(null);
        useCase.adminList("   ");

        verify(ticketRepository, times(2)).findAll();
        verify(ticketRepository, never()).findByStatus(any());
    }

    @Test
    void theFilteredAdminListSearchesByStatus() {
        useCase.adminList("OPEN");

        verify(ticketRepository).findByStatus("OPEN");
        verify(ticketRepository, never()).findAll();
    }

    @Test
    void myTicketsOnlyQueriesTheUsersOwn() {
        useCase.myTickets(customerId);

        verify(ticketRepository).findByUserId(customerId);
    }

    @Test
    void aTicketWithAGivenPriorityKeepsIt() {
        // El valor por defecto solo debe aplicarse cuando NO viene: si sobrescribiera, una urgencia
        // marcada por el agente se degradaría a normal.
        SupportTicket incoming = SupportTicket.builder().subject("Caída total").priority("HIGH").build();
        when(ticketRepository.save(incoming)).thenReturn(incoming);

        useCase.open(customerId, incoming);

        assertThat(incoming.getPriority()).isEqualTo("HIGH");
        assertThat(incoming.getStatus()).isEqualTo("OPEN");
    }
}
