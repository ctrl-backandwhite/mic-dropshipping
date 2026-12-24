package com.nx036.dropshipping.fulfillment.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentProviderSelector;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentPhaseNotifier;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La guía se le pide a quien cobró el porte.
 *
 * <p>Hasta ahora se le pedía siempre al transportista primario, porque solo había uno. Con dos, el pedido
 * guarda cuál eligió el cliente, y despachar por el otro no da error: se cobra un porte y se paga otro, y
 * el paquete sale por quien nadie eligió. Estas pruebas fijan las cuatro situaciones que pueden darse.
 */
class DispatchByChosenCarrierTest {

    private OrderRepository orderRepository;
    private FulfillmentProvider yunExpress;
    private FulfillmentProvider segundo;
    private Order order;

    @BeforeEach
    void prepareScenario() {
        orderRepository = mock(OrderRepository.class);
        yunExpress = transportista("YUNEXPRESS");
        segundo = transportista("SEGUNDO");
        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1787000000-0001");
        order.setStatus(OrderStatus.FORWARDED);
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void anOrderChargedByCjIsDispatchedByCj() {
        order.setShippingCarrier("SEGUNDO");

        service().createShipment(order.getId());

        verify(segundo).createShipments(order);
        verify(yunExpress, never()).createShipments(any(Order.class));
    }

    @Test
    void anOrderWithoutRecordedCarrierIsNotDispatchedAndIsLeftAsChannelNotAllowed() {
        // Lo que se rompía: los pedidos sin transportista caían en el primario con el product-code de
        // configuración, sin mirar qué llevaban. Ahora no se emite NADA: fallo permanente con su motivo
        // propio, a la vista de quien mire la bandeja de incidencias.
        order.setShippingCarrier(null);

        service().createShipment(order.getId());

        verify(yunExpress, never()).createShipments(any(Order.class));
        verify(segundo, never()).createShipments(any(Order.class));
        assertThat(order.getFulfillmentError()).startsWith("CANAL_NO_ADMISIBLE");
        assertThat(order.getFulfillmentFailedAt()).as("permanente: no se reintenta solo").isNotNull();
    }

    @Test
    void aBlankCarrierDoesNotFallToThePrimaryEither() {
        order.setShippingCarrier("   ");

        service().createShipment(order.getId());

        verify(yunExpress, never()).createShipments(any(Order.class));
        assertThat(order.getFulfillmentError()).startsWith("CANAL_NO_ADMISIBLE");
    }

    @Test
    void ifTheOrderCarrierIsNotAvailableItIsNotDispatchedByAnother() {
        // SEGUNDO apagado en producción, o un valor que ya no existe. Sustituirlo sería pagar un porte
        // distinto del cobrado, así que no se despacha y alguien tiene que mirarlo.
        order.setShippingCarrier("DHL");

        service().createShipment(order.getId());

        verify(yunExpress, never()).createShipments(any(Order.class));
        verify(segundo, never()).createShipments(any(Order.class));
        assertThat(order.getFulfillmentError()).contains("DHL").startsWith("CANAL_NO_ADMISIBLE");
        assertThat(order.getFulfillmentFailedAt()).isNotNull();
    }

    @Test
    void ifTheCarrierCannotIssueTheWaybillYetWeWaitWithoutMarkingItFailed() {
        // SEGUNDO todavía no tiene la mercancía dada de alta: es «todavía no», no un error. Si esto se
        // registrara como fallo, la bandeja de incidencias se llenaría de pedidos que solo esperan.
        order.setShippingCarrier("SEGUNDO");
        when(segundo.readyToShip(order)).thenReturn(false);

        service().createShipment(order.getId());

        verify(segundo, never()).createShipments(any(Order.class));
        assertThat(order.getFulfillmentError()).isNull();
        assertThat(order.getFulfillmentFailedAt()).isNull();
    }

    @Test
    void trackingIsAskedToTheCarrierOfTheOrder() {
        // Preguntarle a YunExpress por una guía de SEGUNDO no da error: contesta que no sabe nada, y el
        // cliente se queda mirando un seguimiento que no avanza nunca.
        order.setShippingCarrier("SEGUNDO");
        order.setTrackingNumber("SEGUNDO-123456789");
        when(segundo.track(any(), any(), any())).thenReturn(new TrackingSnapshot(OrderStatus.SHIPPED, List.of()));

        service().pollEvents(order.getId());

        verify(segundo).track("SEGUNDO-123456789", order.getForwardedAt(), order.getShippingCountry());
        verify(yunExpress, never()).track(any(), any(), any());
    }

    private FulfillmentService service() {
        FulfillmentProviderSelector selector = new FulfillmentProviderSelector(List.of(yunExpress, segundo));
        return new FulfillmentService(orderRepository, mock(OrderTrackingEventRepository.class), selector,
                mock(UserRepository.class), mock(OrderEmailService.class), new ObjectMapper(),
                new YunExpressEventCipher(), mock(OpsAlertService.class), mock(OrderShipmentRepository.class),
                mock(OrderShipmentItemRepository.class), mock(TrackingViewMapper.class), readyPurchases(),
                mock(ShipmentPhaseNotifier.class), mock(ShipmentIncidentService.class));
    }

    private static FulfillmentProvider transportista(String name) {
        FulfillmentProvider carrier = mock(FulfillmentProvider.class);
        lenient().when(carrier.name()).thenReturn(name);
        lenient().when(carrier.readyToShip(any(Order.class))).thenReturn(true);
        lenient().when(carrier.createShipments(any(Order.class))).thenReturn(List.of());
        return carrier;
    }

    /** La mercancía ya va camino del almacén: sin ese permiso, createShipment se para antes. */
    private static SupplierPurchaseService readyPurchases() {
        SupplierPurchaseService purchases = mock(SupplierPurchaseService.class);
        lenient().when(purchases.readyForInternationalShipment(any())).thenReturn(true);
        return purchases;
    }
}
