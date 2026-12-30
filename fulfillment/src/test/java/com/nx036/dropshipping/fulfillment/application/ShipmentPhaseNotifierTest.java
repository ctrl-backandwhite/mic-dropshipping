package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentPhaseNotifier;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.ShipmentPhaseNoticeRepository;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Un aviso por (bulto, fase): el registro de la base es lo que lo garantiza y el correo, el buzón y el push
 * salen juntos o no salen.
 */
class ShipmentPhaseNotifierTest {

    private ShipmentPhaseNoticeRepository notices;
    private ShipmentIncidentService incidents;
    private OrderEmailService email;
    private NotificationUseCase inApp;
    private ShipmentPhaseNotifier notifier;
    private Order order;
    private OrderShipmentEntity parcel;

    @BeforeEach
    void prepare() {
        notices = mock(ShipmentPhaseNoticeRepository.class);
        incidents = mock(ShipmentIncidentService.class);
        email = mock(OrderEmailService.class);
        inApp = mock(NotificationUseCase.class);
        UserRepository users = mock(UserRepository.class);
        notifier = new ShipmentPhaseNotifier(notices, incidents, users, email, inApp);

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1");
        order.setUserId(UUID.randomUUID());
        parcel = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(2).trackingNumber("TRK-2").build();
        parcel.setId(UUID.randomUUID());
        when(users.getById(order.getUserId()))
                .thenReturn(User.builder().id(order.getUserId()).email("a@b.c").language("fr").build());
        when(notices.reserve(any(), anyString())).thenReturn(1);
    }

    @Test
    void theFirstTimeAParcelReachesAPhaseItNotifiesThroughAllThreeChannels() {
        boolean notified = notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(parcel), true);

        assertThat(notified).isTrue();
        verify(email).shipmentPhase(order, "a@b.c", "fr", ShipmentPhase.EN_REPARTO, "TRK-2", false, true);
        verify(inApp).orderShipmentPhase(order.getUserId(), order.getId(), "NX-1", ShipmentPhase.EN_REPARTO, "fr",
                false, true);
    }

    /** La segunda réplica (o el botón del panel) llega con la fase ya reservada: no puede avisar otra vez. */
    @Test
    void ifThePhaseWasAlreadyReservedItIsNotNotifiedAgain() {
        when(notices.reserve(parcel.getId(), "EN_REPARTO")).thenReturn(0);

        assertThat(notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(parcel), false)).isFalse();

        verifyNoInteractions(email, inApp);
    }

    @Test
    void aDeliveredPackageAmongSeveralNotifiesByEmailAndInbox() {
        assertThat(notifier.notifyParcelDelivered(order, parcel, 3)).isTrue();

        verify(notices).reserve(parcel.getId(), "ENTREGADO");
        verify(email).parcelDelivered(order, "a@b.c", "fr");
        verify(inApp).orderParcelDelivered(order.getUserId(), order.getId(), "NX-1", "fr");
    }

    /** Dos réplicas o el botón del panel: el registro de la base impide el segundo correo del mismo paquete. */
    @Test
    void anAlreadyNotifiedDeliveredPackageIsNotNotifiedAgain() {
        when(notices.reserve(parcel.getId(), "ENTREGADO")).thenReturn(0);

        assertThat(notifier.notifyParcelDelivered(order, parcel, 3)).isFalse();

        verifyNoInteractions(email, inApp);
    }

    @Test
    void withASinglePackageThereIsNoPerPackageNotice() {
        assertThat(notifier.notifyParcelDelivered(order, parcel, 1)).isFalse();

        verifyNoInteractions(notices, email, inApp);
    }

    /** Con otra caja por detrás se avisa de «una parte», y sin guía: la de una sola parecería la de todo el pedido. */
    @Test
    void withAnotherParcelBehindTheNoticeIsPartialAndCarriesNoWaybill() {
        parcel.setPhase("EN_REPARTO");

        notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(other("EN_TRANSITO"), parcel), false);

        verify(email).shipmentPhase(order, "a@b.c", "fr", ShipmentPhase.EN_REPARTO, null, true, false);
        verify(inApp).orderShipmentPhase(order.getUserId(), order.getId(), "NX-1", ShipmentPhase.EN_REPARTO, "fr", true,
                false);
    }

    @Test
    void theLastParcelToReachThePhaseIsNotPartial() {
        parcel.setPhase("EN_REPARTO");

        notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(other("ENTREGADO"), parcel), false);

        verify(email).shipmentPhase(order, "a@b.c", "fr", ShipmentPhase.EN_REPARTO, null, false, false);
    }

    private OrderShipmentEntity other(String phase) {
        OrderShipmentEntity other = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(1)
                .trackingNumber("TRK-1").phase(phase).build();
        other.setId(UUID.randomUUID());
        return other;
    }

    @Test
    void nonEssentialPhasesAreNotNotified() {
        for (ShipmentPhase phase : new ShipmentPhase[]{ShipmentPhase.EN_ALMACEN, ShipmentPhase.EN_TRANSITO,
                ShipmentPhase.EN_ADUANA, ShipmentPhase.EN_DESTINO, ShipmentPhase.ENTREGADO}) {
            assertThat(notifier.notifyBuyer(order, parcel, phase, List.of(parcel), false)).isFalse();
        }
        assertThat(notifier.notifyBuyer(order, parcel, null, List.of(parcel), false)).isFalse();
        verifyNoInteractions(notices, email, inApp);
    }

    @Test
    void anOrderWithoutBuyerDoesNotNotify() {
        order.setUserId(null);

        assertThat(notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(parcel), false)).isFalse();

        verifyNoInteractions(notices, email, inApp);
    }

    /**
     * «La aduana ha retenido tu pedido por infracción de marca» no es un aviso de envío: una incidencia que
     * solo es de NUESTROS datos la ve el equipo, no el comprador.
     */
    @Test
    void anIncidentOnlyInOurDataIsNotToldToTheBuyer() {
        when(incidents.hasTransitIncident(parcel.getId())).thenReturn(false);

        assertThat(notifier.notifyBuyer(order, parcel, ShipmentPhase.INCIDENCIA, List.of(parcel), false)).isFalse();

        verify(notices, never()).reserve(any(), anyString());
        verifyNoInteractions(email, inApp);
    }

    @Test
    void aJourneyIncidentIsNotified() {
        when(incidents.hasTransitIncident(parcel.getId())).thenReturn(true);

        assertThat(notifier.notifyBuyer(order, parcel, ShipmentPhase.INCIDENCIA, List.of(parcel), false)).isTrue();

        verify(inApp).orderShipmentPhase(eq(order.getUserId()), eq(order.getId()), eq("NX-1"),
                eq(ShipmentPhase.INCIDENCIA), eq("fr"), anyBoolean(), anyBoolean());
    }

    /** Un fallo del correo no puede dejar sin buzón ni tumbar el sondeo: cada canal va por su lado. */
    @Test
    void ifOneChannelFailsTheOthersStillGoOut() {
        doThrow(new RuntimeException("cola caída")).when(email).shipmentPhase(any(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean());

        assertThat(notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(parcel), false)).isTrue();

        verify(inApp).orderShipmentPhase(any(), any(), any(), eq(ShipmentPhase.EN_REPARTO), any(), anyBoolean(),
                anyBoolean());
    }

    @Test
    void ifTheInboxFailsTheEmailHasAlreadyGone() {
        doThrow(new RuntimeException("bd")).when(inApp).orderShipmentPhase(any(), any(), any(), any(), any(),
                anyBoolean(), anyBoolean());

        assertThat(notifier.notifyBuyer(order, parcel, ShipmentPhase.EN_REPARTO, List.of(parcel), false)).isTrue();

        verify(email).shipmentPhase(any(), any(), any(), eq(ShipmentPhase.EN_REPARTO), any(), anyBoolean(),
                anyBoolean());
        verify(email, org.mockito.Mockito.times(1)).shipmentPhase(any(), any(), any(), any(), any(), anyBoolean(),
                anyBoolean());
        verify(inApp, org.mockito.Mockito.times(1)).orderShipmentPhase(any(), any(), any(), any(), any(), anyBoolean(),
                anyBoolean());
        verify(email, never()).shipmentPhase(any(), any(), any(), any(), any(), anyBoolean(), eq(true));
    }
}
