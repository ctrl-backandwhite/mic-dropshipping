package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.PendingNotice;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingProgress;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Crear guías y seguirlas son dos cosas, y apagar la primera no puede apagar la segunda.
 *
 * <p>Lo que pasó (10-dic-2026): PRE tiene {@code FULFILLMENT_SYNC_ENABLED=false} desde agosto para no
 * emitir guías reales solas. Esa bandera apagaba el programador ENTERO, y con él el sondeo de las guías
 * que ya existían: la guía del primer envío real iba en tránsito en YunExpress con cuatro eventos y la
 * ficha del pedido seguía en «Envío registrado», sin que el registro dijera nada.
 */
@ExtendWith(MockitoExtension.class)
class TrackWaybillsWithoutCreatingThemTest {

    private static final UUID ORDER = UUID.fromString("e0123331-315f-45ff-82b0-0582c082e842");
    private static final UUID OTHER = UUID.fromString("8abcb80d-ed3e-43b6-9438-28252624a343");

    @Mock
    FulfillmentService fulfillmentService;
    @Mock
    OrderUseCase orderUseCase;

    FulfillmentSyncScheduler scheduler;

    @BeforeEach
    void buildSetup() {
        scheduler = new FulfillmentSyncScheduler(fulfillmentService, orderUseCase);
    }

    private void flags(boolean createWaybills, boolean trackWaybills) {
        ReflectionTestUtils.setField(scheduler, "createWaybills", createWaybills);
        ReflectionTestUtils.setField(scheduler, "trackWaybills", trackWaybills);
    }

    @Test
    void withCreationOffExistingWaybillsAreStillTrackedAndAdvance() {
        flags(false, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER));
        when(fulfillmentService.pollEvents(ORDER))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.SHIPPED));

        scheduler.run();

        verify(fulfillmentService).pollEvents(ORDER);
        verify(orderUseCase).shipOrder(ORDER);
        verify(fulfillmentService, never()).createShipment(any());
    }

    /**
     * El primer sondeo de un pedido puede traer de golpe la salida y la aduana. El aviso de aduana salía en el
     * sondeo y el «va en camino» después, en {@code shipOrder}: el comprador leía «está en la aduana» antes que
     * «ha salido».
     */
    @Test
    void stageNoticesOfAJustShippedOrderComeAfterTheOnItsWayNotice() {
        flags(false, true);
        List<PendingNotice> notices = List
                .of(new PendingNotice(UUID.randomUUID(), ShipmentPhase.EN_ADUANA, 1, false, false));
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER));
        when(fulfillmentService.pollEvents(ORDER))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.SHIPPED, notices));

        scheduler.run();

        InOrder order = inOrder(orderUseCase, fulfillmentService);
        order.verify(orderUseCase).shipOrder(ORDER);
        order.verify(fulfillmentService).notifyPending(ORDER, notices);
    }

    @Test
    void withoutPendingNoticesNothingIsCalled() {
        flags(false, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER));
        when(fulfillmentService.pollEvents(ORDER))
                .thenReturn(new TrackingProgress(OrderStatus.SHIPPED, OrderStatus.SHIPPED));

        scheduler.run();

        verify(fulfillmentService, never()).notifyPending(any(), any());
    }

    @Test
    void withCreationOffNoWaybillIsIssued() {
        flags(false, true);
        // Un pedido despachado sin guía: el sondeo no tiene nada que leer y devuelve su estado tal cual.
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER));
        when(fulfillmentService.pollEvents(ORDER))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.FORWARDED));

        scheduler.run();

        verify(fulfillmentService, never()).createShipment(any());
        verify(orderUseCase, never()).shipOrder(any());
    }

    @Test
    void withEverythingOnItCreatesAndTracksAsUsual() {
        flags(true, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER));
        when(fulfillmentService.pollEvents(ORDER))
                .thenReturn(new TrackingProgress(OrderStatus.SHIPPED, OrderStatus.DELIVERED));

        scheduler.run();

        verify(fulfillmentService).createShipment(ORDER);
        verify(orderUseCase).deliverOrder(ORDER);
    }

    @Test
    void withTrackingOffWaybillsAreCreatedButNotPolled() {
        flags(true, false);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER));

        scheduler.run();

        verify(fulfillmentService).createShipment(ORDER);
        verify(fulfillmentService, never()).pollEvents(any());
        verifyNoInteractions(orderUseCase);
    }

    @Test
    void withBothOffNothingIsDone() {
        flags(false, false);

        scheduler.run();

        verifyNoInteractions(fulfillmentService, orderUseCase);
    }

    @Test
    void aFailingOrderDoesNotStopTrackingTheRest() {
        flags(false, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(ORDER, OTHER));
        when(fulfillmentService.pollEvents(ORDER)).thenThrow(new IllegalStateException("YunExpress caído"));
        when(fulfillmentService.pollEvents(OTHER))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.SHIPPED));

        scheduler.run();

        verify(orderUseCase).shipOrder(OTHER);
    }
}
