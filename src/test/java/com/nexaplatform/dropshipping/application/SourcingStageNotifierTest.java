package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.OrderEmailService;
import com.nexaplatform.dropshipping.application.service.SourcingStageNotifier;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.SourcingStage;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderStageNoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Un aviso por (pedido, etapa): el registro de la base lo garantiza, y el correo y el buzón salen
 * independientes (un canal caído no puede dejar sin aviso al otro). Nada sube al controlador del panel.
 */
class SourcingStageNotifierTest {

    private SupplierPurchaseService purchases;
    private OrderStageNoticeRepository notices;
    private OrderRepository orders;
    private OrderEmailService email;
    private NotificationUseCase inApp;
    private SourcingStageNotifier notifier;
    private Order order;

    @BeforeEach
    void preparar() {
        purchases = mock(SupplierPurchaseService.class);
        notices = mock(OrderStageNoticeRepository.class);
        orders = mock(OrderRepository.class);
        email = mock(OrderEmailService.class);
        inApp = mock(NotificationUseCase.class);
        UserRepository users = mock(UserRepository.class);
        notifier = new SourcingStageNotifier(purchases, notices, orders, users, email, inApp,
                new TransactionTemplate(mock(PlatformTransactionManager.class)));

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1");
        order.setUserId(UUID.randomUUID());
        order.setStatus(OrderStatus.FORWARDED);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(users.getById(order.getUserId()))
                .thenReturn(User.builder().id(order.getUserId()).email("a@b.c").language("de").build());
        when(purchases.sourcingStageOf(order.getId())).thenReturn(Optional.of(SourcingStage.TO_WAREHOUSE));
        when(notices.reserve(any(), anyString())).thenReturn(1);
    }

    @Test
    void laPrimeraVezQueElPedidoVaCaminoDelAlmacenSeAvisaPorCorreoYBuzon() {
        assertThat(notifier.avisaSiAvanza(order.getId())).isTrue();

        verify(notices).reserve(order.getId(), "TO_WAREHOUSE");
        verify(email).sourcingStage(order, "a@b.c", "de", SourcingStage.TO_WAREHOUSE);
        verify(inApp).orderSourcingStage(order.getUserId(), order.getId(), "NX-1", SourcingStage.TO_WAREHOUSE, "de");
    }

    @Test
    void alLlegarAlAlmacenSeAvisaConLaEtapaNueva() {
        when(purchases.sourcingStageOf(order.getId())).thenReturn(Optional.of(SourcingStage.AT_WAREHOUSE));

        assertThat(notifier.avisaSiAvanza(order.getId())).isTrue();

        verify(notices).reserve(order.getId(), "AT_WAREHOUSE");
        verify(inApp).orderSourcingStage(order.getUserId(), order.getId(), "NX-1", SourcingStage.AT_WAREHOUSE, "de");
    }

    /** Marcar «enviado» no tiene guarda y se puede repetir: sin esto el comprador recibiría el aviso N veces. */
    @Test
    void siLaEtapaYaEstabaReservadaNoSeAvisaOtraVez() {
        when(notices.reserve(order.getId(), "TO_WAREHOUSE")).thenReturn(0);

        assertThat(notifier.avisaSiAvanza(order.getId())).isFalse();

        verifyNoInteractions(email, inApp);
    }

    @Test
    void enPurchasedOPendingNoSeAvisaNiSeReserva() {
        when(purchases.sourcingStageOf(order.getId())).thenReturn(Optional.of(SourcingStage.PURCHASED));
        assertThat(notifier.avisaSiAvanza(order.getId())).isFalse();

        when(purchases.sourcingStageOf(order.getId())).thenReturn(Optional.of(SourcingStage.PENDING));
        assertThat(notifier.avisaSiAvanza(order.getId())).isFalse();

        verify(notices, never()).reserve(any(), anyString());
        verifyNoInteractions(email, inApp);
    }

    @Test
    void sinComprasVivasNoSeAvisa() {
        when(purchases.sourcingStageOf(order.getId())).thenReturn(Optional.empty());

        assertThat(notifier.avisaSiAvanza(order.getId())).isFalse();

        verify(notices, never()).reserve(any(), anyString());
    }

    /**
     * Un pedido que ya salió del almacén (o murió) y se corrige a mano la compra no puede anunciar «va camino
     * de nuestro almacén»: el comprador ya lo tiene en reparto o reembolsado.
     */
    @Test
    void siElPedidoYaSalioOMurioNoSeAvisa() {
        for (OrderStatus estado : new OrderStatus[]{OrderStatus.SHIPPED, OrderStatus.DELIVERED, OrderStatus.CANCELLED,
                OrderStatus.REFUNDED}) {
            order.setStatus(estado);

            assertThat(notifier.avisaSiAvanza(order.getId())).as(estado.name()).isFalse();
        }

        verify(notices, never()).reserve(any(), anyString());
        verifyNoInteractions(email, inApp);
    }

    @Test
    void siFallaElCorreoElBuzonSigueAvisando() {
        doThrow(new RuntimeException("cola caída")).when(email).sourcingStage(any(), any(), any(), any());

        assertThat(notifier.avisaSiAvanza(order.getId())).isTrue();

        verify(inApp).orderSourcingStage(order.getUserId(), order.getId(), "NX-1", SourcingStage.TO_WAREHOUSE, "de");
    }

    @Test
    void siFallaElBuzonElCorreoYaSalio() {
        doThrow(new RuntimeException("bd")).when(inApp).orderSourcingStage(any(), any(), any(), any(), any());

        assertThat(notifier.avisaSiAvanza(order.getId())).isTrue();

        verify(email).sourcingStage(order, "a@b.c", "de", SourcingStage.TO_WAREHOUSE);
    }

    /** Lo llama el panel justo tras guardar: un fallo del aviso no puede devolver un error por algo ya hecho. */
    @Test
    void nuncaLanzaHaciaElControlador() {
        when(purchases.sourcingStageOf(any())).thenThrow(new IllegalStateException("bd caída"));

        assertThatCode(() -> notifier.avisaSiAvanza(order.getId())).doesNotThrowAnyException();
        assertThat(notifier.avisaSiAvanza(order.getId())).isFalse();
    }

    @Test
    void sinPedidoOUsuarioNoSeAvisa() {
        assertThat(notifier.avisaSiAvanza(null)).isFalse();
        assertThat(notifier.avisaSiAvanza(UUID.randomUUID())).isFalse();

        order.setUserId(null);
        assertThat(notifier.avisaSiAvanza(order.getId())).isFalse();

        verifyNoInteractions(email, inApp);
    }
}
