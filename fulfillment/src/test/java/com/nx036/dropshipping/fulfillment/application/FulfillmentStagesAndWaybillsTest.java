package com.nx036.dropshipping.fulfillment.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ConflictException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingEventView;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingView;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentPhaseNotifier;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.domain.enums.ShipmentPhaseLabel;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderTrackingEventEntity;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Lo que el panel y el comprador ven del envío por fases (fase del pedido, enlace, impuesto en destino) y
 * las dos acciones del admin sobre la guía (etiqueta y anulación).
 */
class FulfillmentStagesAndWaybillsTest {

    private OrderRepository orderRepository;
    private OrderShipmentRepository shipmentRepository;
    private OrderTrackingEventRepository trackingRepository;
    private TrackingViewMapper mapper;
    private FulfillmentProvider provider;
    private FulfillmentService service;
    private Order order;
    private OrderShipmentEntity parcel;

    @BeforeEach
    void prepare() {
        orderRepository = mock(OrderRepository.class);
        shipmentRepository = mock(OrderShipmentRepository.class);
        trackingRepository = mock(OrderTrackingEventRepository.class);
        mapper = mock(TrackingViewMapper.class);
        provider = mock(FulfillmentProvider.class);
        SupplierPurchaseService purchases = mock(SupplierPurchaseService.class);
        service = new FulfillmentService(orderRepository, trackingRepository, aSingleCarrier(provider),
                mock(UserRepository.class), mock(OrderEmailService.class), new ObjectMapper(),
                mock(YunExpressEventCipher.class), mock(OpsAlertService.class), shipmentRepository,
                mock(OrderShipmentItemRepository.class), mapper, purchases, mock(ShipmentPhaseNotifier.class),
                mock(ShipmentIncidentService.class));
        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-77");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingCountry("RS");
        order.setUserId(UUID.randomUUID());
        order.setTrackingNumber("TRK-1");
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        parcel = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(2).waybillNumber("WB").build();
        parcel.setId(UUID.randomUUID());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(parcel));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(mapper.toEventViews(any())).thenReturn(List.of());
    }

    @Test
    void theActiveShipmentSweepQueriesByStatusAndDoesNotLoadAllOrders() {
        UUID id = UUID.randomUUID();
        when(orderRepository.findIdsByStatusIn(List.of(OrderStatus.FORWARDED, OrderStatus.SHIPPED)))
                .thenReturn(List.of(id));

        assertThat(service.activeOrderIds()).containsExactly(id);

        verify(orderRepository, never()).findAll();
    }

    @Test
    void theViewCarriesTheLeastAdvancedParcelPhaseTheLinkAndTheDestinationTax() {
        parcel.setPhase("EN_ADUANA");
        when(provider.taxModeFor("RS")).thenReturn(TaxMode.DDU);
        when(provider.trackingUrl("TRK-1")).thenReturn("https://track.example/TRK-1");

        TrackingView view = service.myTrackingView(order.getUserId(), order.getId());

        assertThat(view.phase()).isEqualTo("EN_ADUANA");
        assertThat(view.trackingUrl()).isEqualTo("https://track.example/TRK-1");
        assertThat(view.taxesOnDelivery()).isTrue();
    }

    @Test
    void underDdpNoDestinationTaxNoticeAndAnOrderWithoutPhasesLeavesItNull() {
        when(provider.taxModeFor("RS")).thenReturn(TaxMode.DDP);

        TrackingView view = service.adminTrackingView(order.getId());

        assertThat(view.taxesOnDelivery()).isFalse();
        assertThat(view.phase()).isNull();
        assertThat(view.trackingUrl()).isNull();
    }

    /**
     * El transportista manda decenas de hitos en inglés («Departed from facility»). El comprador ve cuándo empezó
     * cada fase, sin su frase ni su ubicación; el panel, el registro completo.
     */
    @Test
    void theBuyerGetsOneStepPerPhaseWithoutTheCarrierText() {
        Instant output = Instant.parse("2026-12-10T08:00:00Z");
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId()))
                .thenReturn(List.of(milestone("EN_ALMACEN", output.minusSeconds(60)), milestone("EN_TRANSITO", output),
                        milestone("EN_TRANSITO", output.plusSeconds(60)), milestone(null, output.plusSeconds(90)),
                        milestone("EN_ADUANA", output.plusSeconds(120))));

        List<TrackingEventView> steps = service.myTrackingView(order.getUserId(), order.getId()).events();

        assertThat(steps).extracting(TrackingEventView::phase).containsExactly("EN_TRANSITO", "EN_ADUANA");
        assertThat(steps.getFirst().occurredAt()).isEqualTo(output);
        // Cada paso lleva su nombre: sin descripción, la app instalada los junta todos en uno.
        assertThat(steps).extracting(TrackingEventView::description).containsExactly("En tránsito", "En aduana");
        assertThat(steps).allSatisfy(p -> assertThat(p.location()).isNull());
        verify(mapper, never()).toEventViews(any());
    }

    @Test
    void theStepNameComesInTheRequestLanguage() {
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId()))
                .thenReturn(List.of(milestone("EN_REPARTO", Instant.now())));
        LocaleHolder.set("de");
        try {
            assertThat(service.myTrackingView(order.getUserId(), order.getId()).events().getFirst().description())
                    .isEqualTo("In Zustellung");
        } finally {
            LocaleHolder.clear();
        }
    }

    /** Una fase nueva que se enseñe sin nombre tumbaría el seguimiento de quien la tenga. */
    @Test
    void everyStageShownToTheBuyerHasAName() {
        for (ShipmentPhase phase : ShipmentPhase.values()) {
            if (phase != ShipmentPhase.EN_ALMACEN) {
                assertThat(ShipmentPhaseLabel.de(phase, "zh")).isNotBlank();
            }
        }
    }

    @Test
    void thePanelStillSeesAllMilestones() {
        List<OrderTrackingEventEntity> milestones = List.of(milestone("EN_TRANSITO", Instant.now()),
                milestone("EN_TRANSITO", Instant.now()));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(milestones);

        service.adminTrackingView(order.getId());

        verify(mapper).toEventViews(milestones);
    }

    /** Con una caja entregada y otra en camino el comprador ve un solo viaje, sin paquetes y con la guía de la otra. */
    @Test
    void withAParcelStillInTransitTheBuyerSeesASingleJourney() {
        parcel.setPhase("ENTREGADO");
        parcel.setTrackingNumber("YT-2");
        OrderShipmentEntity other = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(3)
                .waybillNumber("WB3").trackingNumber("YT-3").phase("EN_TRANSITO").build();
        other.setId(UUID.randomUUID());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(parcel, other));
        OrderTrackingEventEntity delivered = milestone("ENTREGADO", Instant.now());
        delivered.setShipmentId(parcel.getId());
        OrderTrackingEventEntity moving = milestone("EN_TRANSITO", Instant.now().minusSeconds(60));
        moving.setShipmentId(other.getId());
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId()))
                .thenReturn(List.of(moving, delivered));

        var view = service.myTrackingView(order.getUserId(), order.getId());

        assertThat(view.shipments()).isEmpty();
        assertThat(view.trackingNumber()).isEqualTo("YT-3");
        assertThat(view.events()).extracting(TrackingEventView::phase).containsExactly("EN_TRANSITO", null);
        assertThat(service.adminTrackingView(order.getId()).shipments()).as("el panel sí las ve").hasSize(2);
    }

    private OrderTrackingEventEntity milestone(String phase, Instant when) {
        return OrderTrackingEventEntity.builder().orderId(order.getId()).status("IN_TRANSIT").phase(phase)
                .description("Departed from facility").location("SHENZHEN").occurredAt(when).build();
    }

    @Test
    void theLabelIsRequestedFromTheCarrierAndSaved() {
        when(provider.shippingLabel("NX-77-2")).thenReturn(Optional.of("https://label/x.pdf"));

        assertThat(service.shipmentLabel(order.getId(), 2)).isEqualTo("https://label/x.pdf");

        assertThat(parcel.getLabelUrl()).isEqualTo("https://label/x.pdf");
        verify(shipmentRepository).save(parcel);
    }

    @Test
    void aCarrierWithoutLabelReturns422InsteadOfSilence() {
        when(provider.shippingLabel(anyString())).thenReturn(Optional.empty());
        when(provider.name()).thenReturn("YUNEXPRESS");

        assertThatThrownBy(() -> service.shipmentLabel(order.getId(), 2)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("YUNEXPRESS");
        verify(shipmentRepository, never()).save(any());
    }

    @Test
    void anUnknownParcelIs404() {
        assertThatThrownBy(() -> service.shipmentLabel(order.getId(), 9)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.cancelShipmentGuide(order.getId(), 9)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void cancellingTheWaybillCallsTheCarrierWithItsReferenceAndClearsTheLabel() {
        parcel.setLabelUrl("https://label/x.pdf");
        when(provider.cancelAtCarrier(eq("NX-77-2"), anyString())).thenReturn(true);

        service.cancelShipmentGuide(order.getId(), 2);

        assertThat(parcel.getLabelUrl()).isNull();
        verify(shipmentRepository).save(parcel);
    }

    /** Si salió del almacén, 4PX no la anula: es un 409 y el bulto queda como estaba. */
    @Test
    void ifItCannotBeVoidedItIs409AndTheParcelIsUntouched() {
        parcel.setLabelUrl("https://label/x.pdf");
        when(provider.cancelAtCarrier(anyString(), anyString())).thenReturn(false);

        assertThatThrownBy(() -> service.cancelShipmentGuide(order.getId(), 2)).isInstanceOf(ConflictException.class);

        assertThat(parcel.getLabelUrl()).isEqualTo("https://label/x.pdf");
        verify(shipmentRepository, never()).save(any());
    }
}
