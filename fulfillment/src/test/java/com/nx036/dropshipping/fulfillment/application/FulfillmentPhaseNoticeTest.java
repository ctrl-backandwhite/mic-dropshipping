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
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderTrackingEventEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.nx036.dropshipping.fulfillment.config.FulfillmentTestUtil.aSingleCarrier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * El comprador recibe UN aviso por (bulto, fase), no uno por hito del transportista.
 *
 * <p><b>Lo que rompía el sondeo anterior.</b> Mandaba un correo por cada hito intermedio, con el texto del
 * carrier sin traducir: decenas de correos por pedido. Y cuando el freno de ritmo cortaba la consulta, el
 * transportista devolvía «FORWARDED» y el sondeo lo escribía en el bulto, que retrocedía.
 *
 * <p>Aquí el aviso lo da {@code ShipmentPhaseNotifier} (que es quien reserva la fase en la base y manda los
 * tres canales); estas pruebas fijan CUÁNDO se le llama: al llegar a una fase nueva, nunca por un hito, nunca
 * al retroceder y nunca para un bulto anterior a las fases.
 *
 * <p>El repositorio de eventos se dobla con memoria porque lo que importa es que una consulta posterior VE
 * lo que se acaba de guardar, como en la base de datos.
 */
class FulfillmentPhaseNoticeTest {

    private static final String COUNTRY = "ES";
    private static final String WAYBILL = "WB-1";

    /** El timeline del pedido, con la memoria que tiene la base de datos de verdad. */
    private final List<OrderTrackingEventEntity> timeline = new ArrayList<>();

    private OrderRepository orderRepository;
    private OrderTrackingEventRepository trackingRepository;
    private FulfillmentProvider provider;
    private OrderShipmentRepository shipmentRepository;
    private ShipmentPhaseNotifier notifier;
    private ShipmentIncidentService incidents;
    private FulfillmentService service;

    private Order order;
    private OrderShipmentEntity parcel;

    @BeforeEach
    void prepareScenario() {
        orderRepository = mock(OrderRepository.class);
        trackingRepository = mock(OrderTrackingEventRepository.class);
        provider = mock(FulfillmentProvider.class);
        shipmentRepository = mock(OrderShipmentRepository.class);
        notifier = mock(ShipmentPhaseNotifier.class);
        incidents = mock(ShipmentIncidentService.class);
        OrderEmailService orderEmailService = mock(OrderEmailService.class);

        SupplierPurchaseService purchases = mock(SupplierPurchaseService.class);
        lenient().when(purchases.readyForInternationalShipment(any())).thenReturn(true);

        service = new FulfillmentService(orderRepository, trackingRepository, aSingleCarrier(provider),
                mock(UserRepository.class), orderEmailService, new ObjectMapper(), mock(YunExpressEventCipher.class),
                mock(OpsAlertService.class), shipmentRepository, mock(OrderShipmentItemRepository.class),
                mock(TrackingViewMapper.class), purchases, notifier, incidents);

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-AVISOS-1");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingCountry(COUNTRY);
        order.setUserId(UUID.randomUUID());
        order.setTrackingNumber("YT-1");
        order.setForwardedAt(Instant.parse("2026-07-01T08:00:00Z"));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        parcel = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(1).waybillNumber(WAYBILL)
                .trackingNumber("YT-1").build();
        parcel.setId(UUID.randomUUID());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(parcel));

        timelineDoubleWithMemory();
    }

    @Test
    @DisplayName("al llegar a una fase nueva se avisa de esa fase, y no de cada hito")
    void notifiesOnPhaseChangeAndNotOnEveryMilestone() {
        // Tres hitos del mismo tramo (tránsito) y dos de aduana: dos fases, un solo aviso de aduana.
        whenTheCarrierCounts(step("a", ShipmentPhase.EN_TRANSITO, 0), step("b", ShipmentPhase.EN_TRANSITO, 1),
                step("c", ShipmentPhase.EN_ADUANA, 2), step("d", ShipmentPhase.EN_ADUANA, 3));

        service.pollEvents(order.getId());

        verify(notifier, times(1)).notifyBuyer(eq(order), eq(parcel), eq(ShipmentPhase.EN_ADUANA), eq(List.of(parcel)),
                eq(false));
        // Cuatro hitos y UNA sola llamada: la del cambio de fase. El tránsito que se atravesó por el camino
        // no se avisa, y los dos hitos de aduana no son dos avisos.
        verify(notifier, times(1)).notifyBuyer(any(), any(), any(), any(), eq(false));
    }

    @Test
    @DisplayName("volver a sondear lo mismo no vuelve a avisar de nada")
    void doesNotRepeatTheNoticeOfAnAlreadyCountedPhase() {
        whenTheCarrierCounts(step("a", ShipmentPhase.EN_TRANSITO, 0), step("c", ShipmentPhase.EN_ADUANA, 2));
        service.pollEvents(order.getId());
        verify(notifier, times(1)).notifyBuyer(any(), any(), any(), any(), eq(false));

        service.pollEvents(order.getId());

        verify(notifier, times(1)).notifyBuyer(any(), any(), any(), any(), eq(false));
    }

    @Test
    @DisplayName("un bulto anterior a las fases adopta la suya sin avisar: de esos ya salió el correo antiguo")
    void aParcelFromBeforePhasesDoesNotNotifyOnDeployment() {
        // Hito guardado ANTES de que existieran las fases: sin fase.
        timeline.add(OrderTrackingEventEntity.builder().orderId(order.getId()).shipmentId(parcel.getId())
                .status("SHIPPED").description("a").build());
        whenTheCarrierCounts(step("a", ShipmentPhase.EN_TRANSITO, 0), step("c", ShipmentPhase.EN_ADUANA, 2));

        service.pollEvents(order.getId());

        verifyNoInteractions(notifier);
        assertThat(parcel.getPhase()).isEqualTo("EN_ADUANA");
    }

    /**
     * Un sondeo sin datos (freno, error, AT014002) NO es un estado. Antes devolvía FORWARDED y el bulto
     * entregado volvía a «registrado».
     */
    @Test
    @DisplayName("un sondeo sin datos no toca el bulto ni el pedido")
    void aPollWithoutDataTouchesNothing() {
        parcel.setStatus("DELIVERED");
        parcel.setPhase("ENTREGADO");
        order.setTrackingStatus("DELIVERED");
        when(provider.track(eq(WAYBILL), any(), eq(COUNTRY))).thenReturn(TrackingSnapshot.withoutReply());

        FulfillmentService.TrackingProgress progress = service.pollEvents(order.getId());

        assertThat(parcel.getStatus()).isEqualTo("DELIVERED");
        assertThat(parcel.getPhase()).isEqualTo("ENTREGADO");
        assertThat(order.getTrackingStatus()).isEqualTo("DELIVERED");
        assertThat(progress.target()).isEqualTo(progress.current());
        verify(shipmentRepository, never()).save(any());
        verifyNoInteractions(notifier);
    }

    @Test
    @DisplayName("el estado y la fase del bulto solo avanzan aunque el transportista conteste con datos rezagados")
    void theParcelDoesNotGoBack() {
        parcel.setStatus("SHIPPED");
        parcel.setPhase("EN_REPARTO");
        timeline.add(OrderTrackingEventEntity.builder().orderId(order.getId()).shipmentId(parcel.getId())
                .status("SHIPPED").description("x").phase("EN_REPARTO").build());
        when(provider.track(eq(WAYBILL), any(), eq(COUNTRY))).thenReturn(new TrackingSnapshot(OrderStatus.FORWARDED,
                List.of(step("a", ShipmentPhase.EN_ALMACEN, 0)), false, ShipmentPhase.EN_ALMACEN, List.of()));

        service.pollEvents(order.getId());

        assertThat(parcel.getStatus()).isEqualTo("SHIPPED");
        assertThat(parcel.getPhase()).isEqualTo("EN_REPARTO");
        verifyNoInteractions(notifier);
    }

    @Test
    @DisplayName("una incidencia del seguimiento se pasa al servicio de incidencias")
    void incidentsAreRecorded() {
        FulfillmentProvider.TrackingIncident incident = new FulfillmentProvider.TrackingIncident("FPX_Y_X", "destruido",
                false, "texto", Instant.parse("2026-07-05T09:00:00Z"));
        when(provider.track(eq(WAYBILL), any(), eq(COUNTRY))).thenReturn(new TrackingSnapshot(OrderStatus.SHIPPED,
                List.of(), false, ShipmentPhase.INCIDENCIA, List.of(incident)));

        service.pollEvents(order.getId());

        verify(incidents).register(eq("NX-AVISOS-1"), eq(parcel), any(), eq(List.of(incident)));
        ArgumentCaptor<ShipmentPhase> phase = ArgumentCaptor.forClass(ShipmentPhase.class);
        verify(notifier).notifyBuyer(eq(order), eq(parcel), phase.capture(), eq(List.of(parcel)), eq(false));
        assertThat(phase.getValue()).isEqualTo(ShipmentPhase.INCIDENCIA);
    }

    @Test
    @DisplayName("el botón del panel salta el freno de ritmo")
    void theAdminSkipsTheThrottle() {
        when(provider.trackUnthrottled(eq(WAYBILL), any(), eq(COUNTRY))).thenReturn(TrackingSnapshot.withoutReply());

        service.pollEvents(order.getId(), true);

        verify(provider).trackUnthrottled(eq(WAYBILL), any(), eq(COUNTRY));
        verify(provider, never()).track(any(), any(), any());
    }

    @Test
    @DisplayName("si el pedido aún no ha salido, el aviso de fase espera a que salga «va en camino»")
    void thePhaseNoticeOfAnOrderNotYetShippedIsReturnedAndNotSent() {
        order.setStatus(OrderStatus.FORWARDED);
        whenTheCarrierCounts(step("a", ShipmentPhase.EN_TRANSITO, 0), step("c", ShipmentPhase.EN_ADUANA, 2));

        FulfillmentService.TrackingProgress progress = service.pollEvents(order.getId());

        verifyNoInteractions(notifier);
        assertThat(progress.notices()).containsExactly(
                new FulfillmentService.PendingNotice(parcel.getId(), ShipmentPhase.EN_ADUANA, 1, false, false));

        service.notifyPending(order.getId(), progress.notices());

        verify(notifier).notifyBuyer(eq(order), eq(parcel), eq(ShipmentPhase.EN_ADUANA), eq(List.of(parcel)),
                eq(false));
    }

    @Test
    @DisplayName("un pedido que ya había salido avisa en el mismo sondeo y no deja nada pendiente")
    void anAlreadyShippedOrderNotifiesOnPolling() {
        whenTheCarrierCounts(step("c", ShipmentPhase.EN_ADUANA, 2));

        FulfillmentService.TrackingProgress progress = service.pollEvents(order.getId());

        verify(notifier).notifyBuyer(eq(order), eq(parcel), eq(ShipmentPhase.EN_ADUANA), eq(List.of(parcel)),
                eq(false));
        assertThat(progress.notices()).isEmpty();
    }

    private TrackingStep step(String description, ShipmentPhase phase, int hour) {
        return new TrackingStep(OrderStatus.SHIPPED, description, "Madrid, ES",
                Instant.parse("2026-07-05T09:00:00Z").plusSeconds(hour * 3600L), phase, description);
    }

    /** Lo que el transportista responde al consultar la guía, en el orden en que ocurrió. */
    private void whenTheCarrierCounts(TrackingStep... steps) {
        ShipmentPhase last = steps[steps.length - 1].phase();
        when(provider.track(eq(WAYBILL), any(), eq(COUNTRY)))
                .thenReturn(new TrackingSnapshot(OrderStatus.SHIPPED, List.of(steps), false, last, List.of()));
    }

    private void timelineDoubleWithMemory() {
        when(trackingRepository.save(any())).thenAnswer(invocation -> {
            OrderTrackingEventEntity event = invocation.getArgument(0);
            timeline.add(event);
            return event;
        });
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId()))
                .thenAnswer(invocation -> List.copyOf(timeline));
        when(trackingRepository.findByShipmentIdOrderByOccurredAtAsc(parcel.getId())).thenAnswer(
                invocation -> timeline.stream().filter(e -> parcel.getId().equals(e.getShipmentId())).toList());
    }
}
