package com.nx036.dropshipping.fulfillment.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentPhaseNotifier;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingStep;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.nx036.dropshipping.fulfillment.config.FulfillmentTestUtil.aSingleCarrier;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Con los bultos de 2 kg un pedido llega en varios paquetes, días aparte. El «entregado» del pedido solo sale
 * con el último; sin un aviso por paquete, quien recibe uno de tres cree que falta el resto y escribe.
 *
 * <p><b>Lo que pasaba hasta el 14-dic-2026:</b> el aviso existía, pero se publicaba sin título y el despachador
 * de correo lo descartaba. No le llegaba a nadie.
 */
class FulfillmentPackageDeliveredTest {

    private static final String COUNTRY = "ES";

    private FulfillmentProvider provider;
    private ShipmentPhaseNotifier notifier;
    private FulfillmentService service;
    private Order order;
    private OrderShipmentEntity primero;
    private OrderShipmentEntity segundo;

    @BeforeEach
    void prepareScenario() {
        OrderRepository orderRepository = mock(OrderRepository.class);
        OrderTrackingEventRepository trackingRepository = mock(OrderTrackingEventRepository.class);
        OrderShipmentRepository shipmentRepository = mock(OrderShipmentRepository.class);
        provider = mock(FulfillmentProvider.class);
        notifier = mock(ShipmentPhaseNotifier.class);
        SupplierPurchaseService purchases = mock(SupplierPurchaseService.class);
        lenient().when(purchases.readyForInternationalShipment(any())).thenReturn(true);

        service = new FulfillmentService(orderRepository, trackingRepository, aSingleCarrier(provider),
                mock(UserRepository.class), mock(OrderEmailService.class), new ObjectMapper(),
                mock(YunExpressEventCipher.class), mock(OpsAlertService.class), shipmentRepository,
                mock(OrderShipmentItemRepository.class), mock(TrackingViewMapper.class), purchases, notifier,
                mock(ShipmentIncidentService.class));

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-DOS-BULTOS");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingCountry(COUNTRY);
        order.setUserId(UUID.randomUUID());
        order.setTrackingNumber("YT-1");
        order.setForwardedAt(Instant.parse("2026-12-01T08:00:00Z"));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        primero = bulto(1, "WB-1");
        segundo = bulto(2, "WB-2");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(primero, segundo));
    }

    @Test
    void theFirstDeliveredPackageNotifiesWithItsNumberAndTheOneStillInTransitDoesNot() {
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO);

        service.pollEvents(order.getId());

        verify(notifier).notifyParcelDelivered(order, primero, 2);
        verify(notifier, never()).notifyParcelDelivered(any(), eq(segundo), anyInt());
    }

    @Test
    void aPackageAlreadyDeliveredDoesNotNotifyAgain() {
        primero.setStatus("DELIVERED");
        primero.setPhase("ENTREGADO");
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO);

        service.pollEvents(order.getId());

        verify(notifier, never()).notifyParcelDelivered(any(), any(), anyInt());
    }

    /** Con el último ya sale «Tu pedido ha sido entregado»: «el resto sigue en camino» sería falso. */
    @Test
    void withTheLastPackageOnlyTheOrderDeliveredGoesOut() {
        primero.setStatus("DELIVERED");
        primero.setPhase("ENTREGADO");
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);

        service.pollEvents(order.getId());

        verify(notifier, never()).notifyParcelDelivered(any(), any(), anyInt());
    }

    @Test
    void ifBothArriveInTheSamePollNoPerPackageNoticeGoesOut() {
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);

        service.pollEvents(order.getId());

        verify(notifier, never()).notifyParcelDelivered(any(), any(), anyInt());
    }

    private OrderShipmentEntity bulto(int n, String waybill) {
        OrderShipmentEntity s = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(n)
                .waybillNumber(waybill).trackingNumber("YT-" + n).status("SHIPPED").phase("EN_TRANSITO").build();
        s.setId(UUID.randomUUID());
        return s;
    }

    private void cuenta(String waybill, OrderStatus status, ShipmentPhase phase) {
        TrackingStep step = new TrackingStep(status, "hito", "Madrid, ES", Instant.parse("2026-12-10T09:00:00Z"), phase,
                "X");
        when(provider.track(eq(waybill), any(), eq(COUNTRY)))
                .thenReturn(new TrackingSnapshot(status, List.of(step), false, phase, List.of()));
    }
}
