package com.nx036.dropshipping.application;

import com.nx036.dropshipping.application.service.LocalizedNotice;
import com.nx036.dropshipping.application.usecase.NotificationUseCase.Folder;
import com.nx036.dropshipping.application.usecase.NotificationUseCase.Status;
import com.nx036.dropshipping.application.usecase.impl.NotificationUseCaseImpl;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.domain.model.PlatformNotification;
import com.nx036.dropshipping.domain.model.User;
import com.nx036.dropshipping.domain.repository.NotificationRepository;
import com.nx036.dropshipping.domain.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Buzón de notificaciones: carpetas, propiedad de cada mensaje y avisos de estado al solicitante.
 *
 * <p>Lo que se protege aquí es que nadie toque el buzón de otro (las mutaciones van por identificador)
 * y que el flujo tipo ticket avise por correo cuando de verdad hay algo que contar.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov03NotificationMailboxTest {

    @Mock
    NotificationRepository notificationRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    EmailQueueService emailQueue;

    @InjectMocks
    NotificationUseCaseImpl useCase;

    private final UUID ownerId = UUID.randomUUID();

    private PlatformNotification propia(UUID id) {
        return PlatformNotification.builder().id(id).userId(ownerId).title("Contacto").build();
    }

    /* ==================== carpetas ==================== */

    @Test
    void theInboxExcludesArchivedAndTrashedItems() {
        PlatformNotification inInbox = PlatformNotification.builder().userId(ownerId).title("A").build();
        PlatformNotification archived = PlatformNotification.builder().userId(ownerId).title("B")
                .archivedAt(Instant.now()).build();
        PlatformNotification deleted = PlatformNotification.builder().userId(ownerId).title("C")
                .deletedAt(Instant.now()).build();
        when(notificationRepository.findByUserId(ownerId)).thenReturn(List.of(inInbox, archived, deleted));

        assertThat(useCase.myNotifications(ownerId, Folder.INBOX)).containsExactly(inInbox);
    }

    @Test
    void archivedDoesNotShowWhatWasAlsoSentToTrash() {
        // Una notificación archivada y luego borrada pertenece a la papelera: si saliera en las dos
        // carpetas, restaurarla desde Archivados la duplicaría a ojos del usuario.
        PlatformNotification archived = PlatformNotification.builder().userId(ownerId).title("B")
                .archivedAt(Instant.now()).build();
        PlatformNotification archivedAndDeleted = PlatformNotification.builder().userId(ownerId).title("C")
                .archivedAt(Instant.now()).deletedAt(Instant.now()).build();
        when(notificationRepository.findByUserId(ownerId)).thenReturn(List.of(archived, archivedAndDeleted));

        assertThat(useCase.myNotifications(ownerId, Folder.ARCHIVED)).containsExactly(archived);
        assertThat(useCase.myNotifications(ownerId, Folder.TRASH)).containsExactly(archivedAndDeleted);
    }

    @Test
    void withoutAFolderTheInboxOpens() {
        PlatformNotification inInbox = PlatformNotification.builder().userId(ownerId).build();
        PlatformNotification deleted = PlatformNotification.builder().userId(ownerId).deletedAt(Instant.now()).build();
        when(notificationRepository.findByUserId(ownerId)).thenReturn(List.of(inInbox, deleted));

        assertThat(useCase.myNotifications(ownerId, null)).containsExactly(inInbox);
    }

    /* ==================== transiciones de carpeta ==================== */

    @Test
    void archivingRemovesFromTrashSoItIsNotInTwoPlaces() {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setDeletedAt(Instant.now());
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.archive(id, ownerId);

        assertThat(n.getArchivedAt()).isNotNull();
        assertThat(n.getDeletedAt()).isNull();
        verify(notificationRepository).update(n);
    }

    @Test
    void unarchivingReturnsItToTheInbox() {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setArchivedAt(Instant.now());
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.unarchive(id, ownerId);

        assertThat(n.getArchivedAt()).isNull();
    }

    @Test
    void theTrashIsAReversibleSoftDelete() {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.moveToTrash(id, ownerId);
        assertThat(n.getDeletedAt()).isNotNull();

        useCase.restore(id, ownerId);
        assertThat(n.getDeletedAt()).isNull();
        verify(notificationRepository, times(2)).update(n);
    }

    @Test
    void permanentDeletionChecksOwnershipBeforeTouchingTheDb() {
        UUID id = UUID.randomUUID();
        when(notificationRepository.getById(id)).thenReturn(propia(id));

        useCase.deletePermanently(id, ownerId);

        verify(notificationRepository).delete(id);
    }

    @Test
    void nobodyCanTouchAnotherMailboxEvenKnowingTheId() {
        // Mismo error para "no existe" y "no es tuya": responder distinto delataría qué identificadores
        // existen en los buzones ajenos.
        UUID foreign = UUID.randomUUID();
        UUID intruder = UUID.randomUUID();
        when(notificationRepository.getById(foreign)).thenReturn(propia(foreign));

        assertThatThrownBy(() -> useCase.archive(foreign, intruder)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.moveToTrash(foreign, intruder)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.deletePermanently(foreign, intruder)).isInstanceOf(NotFoundException.class);
        verify(notificationRepository, never()).update(any());
        verify(notificationRepository, never()).delete(any());
    }

    @Test
    void aMissingNotificationReturnsNotFoundInsteadOfNullDownTheLine() {
        UUID id = UUID.randomUUID();
        when(notificationRepository.getById(id)).thenReturn(null);

        assertThatThrownBy(() -> useCase.restore(id, ownerId)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void withoutAnAuthenticatedUserNoNotificationCanBeChanged() {
        UUID id = UUID.randomUUID();
        when(notificationRepository.getById(id)).thenReturn(propia(id));

        assertThatThrownBy(() -> useCase.unarchive(id, null)).isInstanceOf(NotFoundException.class);
    }

    /* ==================== acuse de recibo y estados ==================== */

    @Test
    void openingItForTheFirstTimeMovesItFromNewToReceived() {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setStatus("NEW");
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.markRead(id, ownerId);

        assertThat(n.getStatus()).isEqualTo("RECEIVED");
        assertThat(n.getReadAt()).isNotNull();
    }

    @Test
    void aHandledNotificationDoesNotGoBackWhenRead() {
        // Si markRead reescribiera el estado, abrir una incidencia RESUELTA la devolvería a la cola.
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setStatus("RESOLVED");
        n.setReadAt(Instant.now());
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.markRead(id, ownerId);

        assertThat(n.getStatus()).isEqualTo("RESOLVED");
        verify(notificationRepository, never()).update(any());
    }

    @Test
    void changingStatusMarksItReadEvenIfNobodyOpenedIt() {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.setStatus(id, ownerId, Status.IN_PROGRESS);

        assertThat(n.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(n.getReadAt()).isNotNull();
        verify(notificationRepository).update(n);
    }

    @Test
    void withoutAStatusAcknowledgementIsAssumed() {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.setStatus(id, ownerId, null);

        assertThat(n.getStatus()).isEqualTo("RECEIVED");
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"NEW", "RECEIVED"})
    void initialStatusesSendNoEmailToTheRequester(Status status) {
        // El acuse de recibo ya se envía al crear la solicitud: repetirlo sería spam.
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setPayload(new HashMap<>(Map.of("email", "cliente@example.com")));
        when(notificationRepository.getById(id)).thenReturn(n);

        useCase.setStatus(id, ownerId, status);

        verifyNoInteractions(emailQueue);
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"IN_PROGRESS", "WAITING", "RESOLVED"})
    void eachManageableStatusNotifiesTheRequesterByEmail(Status status) {
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setPayload(new HashMap<>(Map.of("email", "cliente@example.com", "subject", "Mi pedido")));
        when(notificationRepository.getById(id)).thenReturn(n);
        when(userRepository.findByEmail("cliente@example.com")).thenReturn(Optional.empty());

        useCase.setStatus(id, ownerId, status);

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.captor();
        verify(emailQueue).enqueue(eq("cliente@example.com"), anyString(), eq("emails/notification"), vars.capture());
        assertThat(vars.getValue().get("bodyHtml").toString()).contains("Mi pedido");
    }

    @Test
    void ifTheRequesterHasAnAccountTheyAlsoGetTheNoticeInTheirMailbox() {
        UUID id = UUID.randomUUID();
        UUID requester = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setPayload(new HashMap<>(Map.of("email", "Cliente@Example.com")));
        when(notificationRepository.getById(id)).thenReturn(n);
        when(userRepository.findByEmail("cliente@example.com"))
                .thenReturn(Optional.of(User.builder().id(requester).email("cliente@example.com").build()));

        useCase.setStatus(id, ownerId, Status.RESOLVED);

        ArgumentCaptor<PlatformNotification> created = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(created.capture());
        assertThat(created.getValue().getUserId()).isEqualTo(requester);
        assertThat(created.getValue().getEventType()).isEqualTo("SUPPORT_STATUS_RESOLVED");
        PlatformNotification enFrances = new LocalizedNotice(mock(ProductRepository.class),
                mock(CategoryRepository.class)).en("fr", List.of(created.getValue())).getFirst();
        assertThat(enFrances.getTitle()).isNotBlank().isNotEqualTo(created.getValue().getTitle());
        assertThat(enFrances.getBody()).isNotBlank().isNotEqualTo(created.getValue().getBody());
        assertThat(created.getValue().getChannel()).isEqualTo("IN_APP");
    }

    @Test
    void theEmailBodyEscapesHtmlComingFromTheForm() {
        // El asunto lo escribe un desconocido: insertarlo tal cual en el HTML del correo es una inyección.
        UUID id = UUID.randomUUID();
        PlatformNotification n = propia(id);
        n.setPayload(new HashMap<>(Map.of("email", "cliente@example.com", "subject", "<script>alert(1)</script>")));
        when(notificationRepository.getById(id)).thenReturn(n);
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());

        useCase.setStatus(id, ownerId, Status.WAITING);

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.captor();
        verify(emailQueue).enqueue(anyString(), anyString(), anyString(), vars.capture());
        assertThat(vars.getValue().get("bodyHtml").toString()).doesNotContain("<script>").contains("&lt;script&gt;");
    }

    @Test
    void withoutAValidEmailInTheRequestNothingIsSent() {
        UUID id = UUID.randomUUID();
        PlatformNotification withoutPayload = propia(id);
        PlatformNotification brokenEmail = propia(id);
        brokenEmail.setPayload(new HashMap<>(Map.of("email", "no-es-un-correo")));
        when(notificationRepository.getById(id)).thenReturn(withoutPayload, brokenEmail);

        useCase.setStatus(id, ownerId, Status.RESOLVED);
        useCase.setStatus(id, ownerId, Status.RESOLVED);

        verify(emailQueue, never()).enqueue(anyString(), anyString(), anyString(), anyMap());
    }

    /* ==================== marcar todo como leído ==================== */

    @Test
    void markingAllAsReadOnlyWritesTheStillUnreadOnes() {
        // Reescribir las ya leídas machacaría la fecha real de lectura y generaría escrituras inútiles.
        PlatformNotification unread = PlatformNotification.builder().userId(ownerId).build();
        Instant readAt = Instant.now().minusSeconds(3600);
        PlatformNotification read = PlatformNotification.builder().userId(ownerId).readAt(readAt).build();
        when(notificationRepository.findByUserId(ownerId)).thenReturn(List.of(unread, read));

        useCase.markAllRead(ownerId);

        assertThat(unread.getReadAt()).isNotNull();
        assertThat(read.getReadAt()).isEqualTo(readAt);
        verify(notificationRepository).update(unread);
        verify(notificationRepository, never()).update(read);
    }

    /* ==================== envío desde el panel de administración ==================== */

    @Test
    void massSendingReachesEveryUserAndReturnsTheCount() {
        when(userRepository.findAll()).thenReturn(
                List.of(User.builder().id(UUID.randomUUID()).build(), User.builder().id(UUID.randomUUID()).build()));

        assertThat(useCase.sendAdminNotification("all", "Aviso", "Cuerpo")).isEqualTo(2);
        verify(notificationRepository, times(2)).save(any());
    }

    @Test
    void withoutARecipientSendingIsTreatedAsMass() {
        when(userRepository.findAll()).thenReturn(List.of(User.builder().id(UUID.randomUUID()).build()));

        assertThat(useCase.sendAdminNotification(null, "Aviso", "Cuerpo")).isEqualTo(1);
        assertThat(useCase.sendAdminNotification("   ", "Aviso", "Cuerpo")).isEqualTo(1);
    }

    @Test
    void individualSendingNormalizesTheRecipientEmail() {
        UUID destination = UUID.randomUUID();
        when(userRepository.findByEmail("cliente@example.com"))
                .thenReturn(Optional.of(User.builder().id(destination).build()));

        assertThat(useCase.sendAdminNotification("  Cliente@Example.COM ", "Aviso", "Cuerpo")).isEqualTo(1);

        ArgumentCaptor<PlatformNotification> created = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(created.capture());
        assertThat(created.getValue().getUserId()).isEqualTo(destination);
        assertThat(created.getValue().getEventType()).isEqualTo("ADMIN_MESSAGE");
    }

    @Test
    void sendingToAnUnknownEmailIsABusinessErrorNotASilentSend() {
        when(userRepository.findByEmail("nadie@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.sendAdminNotification("nadie@example.com", "Aviso", "Cuerpo"))
                .isInstanceOf(BusinessException.class);
        verify(notificationRepository, never()).save(any());
    }
}
