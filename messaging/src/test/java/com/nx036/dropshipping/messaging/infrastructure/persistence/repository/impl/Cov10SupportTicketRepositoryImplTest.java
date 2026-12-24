package com.nx036.dropshipping.messaging.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.port.TicketOrders;
import com.nx036.dropshipping.messaging.domain.model.SupportTicket;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.SupportTicketEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.mapper.SupportTicketEntityMapper;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.SupportTicketJpaRepositoryAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Adaptador de persistencia de tickets de soporte. Fija quién es el dueño de un ticket (no se puede
 * cambiar por un parche), qué pasa con el pedido asociado y qué campos se conservan cuando el parche
 * no los trae.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov10SupportTicketRepositoryImplTest {

    @Mock
    SupportTicketEntityMapper supportTicketEntityMapper;
    @Mock
    SupportTicketJpaRepositoryAdapter supportTicketJpaRepositoryAdapter;
    @Mock
    UserRepository userRepository;
    @Mock
    TicketOrders ticketOrders;

    @InjectMocks
    SupportTicketRepositoryImpl repository;

    @Test
    void aNewTicketIsAttachedToTheUserWhoOpensIt() {
        UUID userId = UUID.randomUUID();
        UserEntity user = UserEntity.builder().email("a@b.com").build();
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.save(SupportTicket.builder().userId(userId).subject("No me llega").build());

        assertThat(guardado().getUser()).isSameAs(user);
    }

    @Test
    void aTicketOfAnUnknownUserIsNotSaved() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findById(userId)).thenReturn(Optional.empty());
        SupportTicket model = SupportTicket.builder().userId(userId).build();

        assertThatThrownBy(() -> repository.save(model)).isInstanceOf(NotFoundException.class);
        verify(supportTicketJpaRepositoryAdapter, never()).save(any());
    }

    @Test
    void theOwnerOfAnOpenTicketCannotBeChangedWithAPatch() {
        UUID id = UUID.randomUUID();
        UserEntity owner = UserEntity.builder().email("dueno@b.com").build();
        SupportTicketEntity managed = SupportTicketEntity.builder().user(owner).build();
        when(supportTicketJpaRepositoryAdapter.findById(id)).thenReturn(Optional.of(managed));
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.update(SupportTicket.builder().id(id).userId(UUID.randomUUID()).build());

        // Si se reasignara, cualquiera podría llevarse el ticket (y su historial) de otro usuario.
        assertThat(guardado().getUser()).isSameAs(owner);
        verify(userRepository, never()).findById(any());
    }

    @Test
    void modifyingATicketThatNoLongerExistsFailsInsteadOfCreatingAnother() {
        UUID id = UUID.randomUUID();
        when(supportTicketJpaRepositoryAdapter.findById(id)).thenReturn(Optional.empty());
        SupportTicket model = SupportTicket.builder().id(id).build();

        assertThatThrownBy(() -> repository.update(model)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void theLinkedOrderIsResolvedWhenThePatchCarriesItsId() {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(userRepository.findById(userId)).thenReturn(Optional.of(user(userId)));
        when(ticketOrders.belongsTo(orderId, userId)).thenReturn(true);
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.save(SupportTicket.builder().userId(userId).orderId(orderId).build());

        assertThat(guardado().getOrderId()).isEqualTo(orderId);
    }

    @Test
    void anOrderThatIsNotTheirsOrNoLongerExistsLeavesTheTicketWithoutOrder() {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(userRepository.findById(userId)).thenReturn(Optional.of(user(userId)));
        when(ticketOrders.belongsTo(orderId, userId)).thenReturn(false);
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.save(SupportTicket.builder().userId(userId).orderId(orderId).build());

        // Ni se enlaza el pedido de otra persona ni un pedido borrado bloquea la atención al cliente.
        assertThat(guardado().getOrderId()).isNull();
    }

    @Test
    void withoutOrderIdentifierTheOrdersTableIsNotEvenQueried() {
        UUID userId = UUID.randomUUID();
        when(userRepository.findById(userId)).thenReturn(Optional.of(user(userId)));
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.save(SupportTicket.builder().userId(userId).build());

        verify(ticketOrders, never()).belongsTo(any(), any());
        assertThat(guardado().getOrderId()).isNull();
    }

    @Test
    void aPatchWithoutStatusOrPriorityKeepsTheOnesTheTicketHad() {
        UUID id = UUID.randomUUID();
        SupportTicketEntity managed = SupportTicketEntity.builder().user(UserEntity.builder().build())
                .status("IN_PROGRESS").priority("HIGH").build();
        when(supportTicketJpaRepositoryAdapter.findById(id)).thenReturn(Optional.of(managed));
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.update(SupportTicket.builder().id(id).build());

        // Editar el asunto no puede reabrir un ticket ya en curso ni bajarle la prioridad.
        assertThat(guardado().getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(guardado().getPriority()).isEqualTo("HIGH");
    }

    @Test
    void aPatchWithStatusAndPriorityAppliesThem() {
        UUID id = UUID.randomUUID();
        SupportTicketEntity managed = SupportTicketEntity.builder().user(UserEntity.builder().build()).status("OPEN")
                .priority("NORMAL").build();
        when(supportTicketJpaRepositoryAdapter.findById(id)).thenReturn(Optional.of(managed));
        when(supportTicketJpaRepositoryAdapter.save(any())).thenAnswer(inv -> inv.getArgument(0));

        repository.update(SupportTicket.builder().id(id).status("CLOSED").priority("LOW").build());

        assertThat(guardado().getStatus()).isEqualTo("CLOSED");
        assertThat(guardado().getPriority()).isEqualTo("LOW");
    }

    @Test
    void findByIdReturnsNullWhenMissingInsteadOfCrashing() {
        UUID id = UUID.randomUUID();
        when(supportTicketJpaRepositoryAdapter.findById(id)).thenReturn(Optional.empty());

        assertThat(repository.getById(id)).isNull();
    }

    @Test
    void listsUseTheQueriesSortedNewestFirst() {
        UUID userId = UUID.randomUUID();
        when(supportTicketJpaRepositoryAdapter.findAll()).thenReturn(List.of());
        when(supportTicketJpaRepositoryAdapter.findByUser_IdOrderByCreatedAtDesc(userId)).thenReturn(List.of());
        when(supportTicketJpaRepositoryAdapter.findByStatusOrderByCreatedAtDesc("OPEN")).thenReturn(List.of());
        when(supportTicketEntityMapper.toDomainList(List.of())).thenReturn(List.of());

        assertThat(repository.findAll()).isEmpty();
        assertThat(repository.findByUserId(userId)).isEmpty();
        assertThat(repository.findByStatus("OPEN")).isEmpty();

        verify(supportTicketJpaRepositoryAdapter).findByUser_IdOrderByCreatedAtDesc(userId);
        verify(supportTicketJpaRepositoryAdapter).findByStatusOrderByCreatedAtDesc("OPEN");
    }

    @Test
    void deleteAndExistenceCheckDelegateToTheAdapter() {
        UUID id = UUID.randomUUID();
        when(supportTicketJpaRepositoryAdapter.existsById(id)).thenReturn(false);

        repository.delete(id);

        verify(supportTicketJpaRepositoryAdapter).deleteById(id);
        assertThat(repository.existsById(id)).isFalse();
    }

    private SupportTicketEntity guardado() {
        ArgumentCaptor<SupportTicketEntity> captor = ArgumentCaptor.forClass(SupportTicketEntity.class);
        verify(supportTicketJpaRepositoryAdapter).save(captor.capture());
        return captor.getValue();
    }

    private static UserEntity user(UUID id) {
        UserEntity user = UserEntity.builder().build();
        user.setId(id);
        return user;
    }
}
