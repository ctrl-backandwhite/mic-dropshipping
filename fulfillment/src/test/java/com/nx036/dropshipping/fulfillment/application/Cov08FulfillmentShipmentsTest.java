package com.nx036.dropshipping.fulfillment.application;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.ShipmentTrackingView;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingProgress;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingView;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentPhaseNotifier;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.FulfillmentResult;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingStep;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.PartialShipmentException;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderTrackingEventEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.nx036.dropshipping.fulfillment.config.FulfillmentTestUtil.aSingleCarrier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Un pedido que no cabe en un paquete viaja en varios bultos, cada uno con su guía y su ritmo.
 *
 * <p>Lo que se fija aquí es lo que hace que el seguimiento de esos pedidos no mienta: que el pedido no
 * se dé por entregado mientras alguno de sus bultos siga en camino, que los eventos de cada guía queden
 * etiquetados con su bulto (si no, se mezclarían en una sola lista imposible de leer) y que un sondeo
 * repetido no duplique el timeline.
 */
class Cov08FulfillmentShipmentsTest {

    private OrderRepository orderRepository;
    private OrderTrackingEventRepository trackingRepository;
    private FulfillmentProvider provider;
    private OrderShipmentRepository shipmentRepository;
    private OrderShipmentItemRepository shipmentItemRepository;
    private TrackingViewMapper trackingViewMapper;
    private FulfillmentService service;

    private Order order;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        trackingRepository = mock(OrderTrackingEventRepository.class);
        provider = mock(FulfillmentProvider.class);
        // Un transportista de verdad SIEMPRE tiene nombre, y es lo que se graba como origen del
        // hito. Sin esto el origen cae al valor neutro y el timeline no dice de quién vino el paso.
        lenient().when(provider.name()).thenReturn("YUNEXPRESS");
        shipmentRepository = mock(OrderShipmentRepository.class);
        shipmentItemRepository = mock(OrderShipmentItemRepository.class);
        trackingViewMapper = mock(TrackingViewMapper.class);
        service = new FulfillmentService(orderRepository, trackingRepository, aSingleCarrier(provider),
                mock(UserRepository.class), mock(OrderEmailService.class), new ObjectMapper(),
                mock(YunExpressEventCipher.class), mock(OpsAlertService.class), shipmentRepository,
                shipmentItemRepository, trackingViewMapper, readyPurchases(), mock(ShipmentPhaseNotifier.class),
                mock(ShipmentIncidentService.class));

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-BULTOS-1");
        order.setStatus(OrderStatus.FORWARDED);
        order.setShippingCountry("ES");
        order.setForwardedAt(Instant.parse("2026-07-01T08:00:00Z"));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
    }

    /**
     * Una declaración como la que arma el transportista al crear la guía: a quién va el paquete y qué
     * lleva, con su partida arancelaria.
     */
    private static FulfillmentProvider.ShipmentDeclaration declaration() {
        return new FulfillmentProvider.ShipmentDeclaration(
                new FulfillmentProvider.DeclaredReceiver("Ana", "López", "ES", "Zaragoza", "Zaragoza",
                        List.of("Calle Mayor 1"), "50001", "+34600000000", "ana@example.com"),
                List.of(new FulfillmentProvider.DeclaredLine("Cotton T-shirt", "棉T恤", "610910", "none", "CN", 2,
                        new BigDecimal("15.00"), "USD", new BigDecimal("0.400"), "cotton", "daily use", "SKU-1",
                        "https://detail.1688.com/offer/1.html", null, null, null)));
    }

    /** La misma declaración tal como queda archivada en la columna jsonb del bulto. */
    private static Map<String, Object> archivedDeclaration() {
        return new ObjectMapper().convertValue(declaration(), new TypeReference<Map<String, Object>>() {
        });
    }

    private static OrderShipmentEntity shipment(int sequenceNo, String waybill, String tracking) {
        OrderShipmentEntity s = OrderShipmentEntity.builder().orderId(UUID.randomUUID()).sequenceNo(sequenceNo)
                .waybillNumber(waybill).trackingNumber(tracking).build();
        s.setId(UUID.randomUUID());
        return s;
    }

    private static TrackingSnapshot snapshot(OrderStatus current, String description) {
        return new TrackingSnapshot(current,
                List.of(new TrackingStep(current, description, "Madrid, ES", Instant.parse("2026-07-05T09:00:00Z"))));
    }

    // ─────────────────────── alta de los bultos ───────────────────────

    @Test
    void eachParcelIsRegisteredWithItsWaybillAndRealWeight() {
        when(provider.createShipments(order))
                .thenReturn(List.of(new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15, 1, 500, 1200, "CH01"),
                        new FulfillmentResult("YunExpress", "YT-2", "WB-2", 15, 2, 700, 900, "CH01")));

        service.createShipment(order.getId());

        ArgumentCaptor<OrderShipmentEntity> saved = ArgumentCaptor.forClass(OrderShipmentEntity.class);
        verify(shipmentRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(OrderShipmentEntity::getSequenceNo).containsExactly(1, 2);
        assertThat(saved.getAllValues()).extracting(OrderShipmentEntity::getWaybillNumber).containsExactly("WB-1",
                "WB-2");
        assertThat(saved.getAllValues()).extracting(OrderShipmentEntity::getWeightGrams).containsExactly(500, 700);
        assertThat(saved.getAllValues()).extracting(OrderShipmentEntity::getDeclaredValueCents).containsExactly(1200,
                900);
    }

    /**
     * Los pedidos anteriores a la direccion con email llevan el destinatario sin correo: antes de pedir la
     * guia se rellena, en memoria, con el de la cuenta del comprador.
     */
    @Test
    void withoutRecipientEmailTheCarrierGetsTheAccountOne() {
        UUID compradorId = UUID.randomUUID();
        order.setUserId(compradorId);
        order.setShippingEmail(" ");
        UserRepository users = mock(UserRepository.class);
        User comprador = new User();
        comprador.setEmail("cuenta@x.com");
        when(users.getById(compradorId)).thenReturn(comprador);
        FulfillmentService withUsers = new FulfillmentService(orderRepository, trackingRepository,
                aSingleCarrier(provider), users, mock(OrderEmailService.class), new ObjectMapper(),
                mock(YunExpressEventCipher.class), mock(OpsAlertService.class), shipmentRepository,
                shipmentItemRepository, trackingViewMapper, readyPurchases(), mock(ShipmentPhaseNotifier.class),
                mock(ShipmentIncidentService.class));
        List<String> seenEmail = new ArrayList<>();
        when(provider.createShipments(order)).thenAnswer(inv -> {
            seenEmail.add(((Order) inv.getArgument(0)).getShippingEmail());
            return List.of(new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15, 1, 500, 1200, "CH01"));
        });

        withUsers.createShipment(order.getId());

        assertThat(seenEmail).containsExactly("cuenta@x.com");
    }

    @Test
    void withRecipientEmailItIsNotTouched() {
        order.setUserId(UUID.randomUUID());
        order.setShippingEmail("destinatario@x.com");
        List<String> seenEmail = new ArrayList<>();
        when(provider.createShipments(order)).thenAnswer(inv -> {
            seenEmail.add(((Order) inv.getArgument(0)).getShippingEmail());
            return List.of(new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15, 1, 500, 1200, "CH01"));
        });

        service.createShipment(order.getId());

        assertThat(seenEmail).containsExactly("destinatario@x.com");
    }

    @Test
    void theOrderKeepsTheFirstParcelDataForListsAndEmails() {
        // Los listados, el email y la factura siguen enseñando UNA guía: la del primer bulto. El detalle
        // paquete a paquete vive aparte, así que si esto cambiara, el cliente vería una guía distinta de
        // la que le llegó por correo.
        when(provider.createShipments(order))
                .thenReturn(List.of(new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15, 1, 500, 1200, "CH01"),
                        new FulfillmentResult("YunExpress", "YT-2", "WB-2", 15, 2, 700, 900, "CH01")));

        service.createShipment(order.getId());

        assertThat(order.getTrackingNumber()).isEqualTo("YT-1");
        assertThat(order.getFulfillmentRef()).isEqualTo("WB-1");
        assertThat(order.getCarrier()).isEqualTo("YunExpress");
    }

    /**
     * Si un bulto falla, las guías de los anteriores NO se pierden.
     *
     * <p>Un pedido que supera el tope del canal se reparte en varios bultos y se emite una guía por cada
     * uno. Cuando el segundo se topaba con un error, la excepción se llevaba por delante el primero: la
     * etiqueta existía y estaba pagada en el transportista, pero no se guardaba en ninguna parte —ni en el
     * pedido, ni en {@code order_shipment}, ni en el registro—. El javadoc del adaptador decía que «las
     * guías ya creadas se pueden anular desde el panel»; no se podía, porque el panel no las veía.
     *
     * <p>Y el reintento lo remataba: el número de cliente es determinista, así que el transportista
     * rechazaba el segundo intento del bulto 1 por duplicado, lo que se clasifica como fallo PERMANENTE y
     * manda el pedido a la bandeja de incidencias sin vuelta atrás.
     */
    @Test
    void ifAParcelFailsTheWaybillsAlreadyIssuedAreStillSaved() {
        FulfillmentResult primero = new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15, 1, 500, 1200, "CH01");
        when(provider.createShipments(order)).thenThrow(
                new PartialShipmentException(List.of(primero), new IllegalStateException("502 del transportista")));

        service.createShipment(order.getId());

        ArgumentCaptor<OrderShipmentEntity> stored = ArgumentCaptor.forClass(OrderShipmentEntity.class);
        verify(shipmentRepository).save(stored.capture());
        assertThat(stored.getValue().getWaybillNumber()).isEqualTo("WB-1");
        // El pedido NO queda despachado: le falta un bulto y tiene que verlo un humano.
        assertThat(order.getFulfillmentAttempts()).isEqualTo(1);
        assertThat(order.getTrackingNumber()).isNull();
    }

    /**
     * El reintento tras un fallo a mitad NO vuelve a emitir los bultos que ya tienen guía (13-dic-2026).
     *
     * <p>Lo que se rompería en producción: el pedido seguía sin número de seguimiento y el reintento volvía
     * a pedir guía para el bulto 1, que ya estaba emitido y PAGADO. Con bultos de 2 kg los pedidos de varios
     * bultos dejan de ser raros, y con ellos los reintentos a mitad.
     */
    @Test
    void theRetryOnlyRequestsParcelsThatStillHaveNoWaybill() {
        OrderShipmentEntity alreadyIssued = shipment(1, "WB-1", "YT-1");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(alreadyIssued));
        FulfillmentResult segundo = new FulfillmentResult("YunExpress", "YT-2", "WB-2", 15, 2, 800, 1500, "CH01");
        when(provider.createShipments(order, java.util.Set.of(1))).thenReturn(List.of(segundo));

        service.createShipment(order.getId());

        verify(provider, never()).createShipments(order);
        ArgumentCaptor<OrderShipmentEntity> stored = ArgumentCaptor.forClass(OrderShipmentEntity.class);
        verify(shipmentRepository).save(stored.capture());
        assertThat(stored.getValue().getSequenceNo()).isEqualTo(2);
        // El pedido conserva el número del PRIMER bulto, el que ya existía.
        assertThat(order.getTrackingNumber()).isEqualTo("YT-1");
    }

    @Test
    void ifTheCarrierReturnsNoShipmentItIsRecordedAsTransientFailure() {
        // Una respuesta vacía no es un éxito: sin este caso el pedido se quedaría en FORWARDED sin guía y
        // sin rastro del intento.
        when(provider.createShipments(order)).thenReturn(List.of());

        service.createShipment(order.getId());

        assertThat(order.getFulfillmentAttempts()).isEqualTo(1);
        assertThat(order.getFulfillmentError()).contains("no devolvió ningún envío");
        assertThat(order.getFulfillmentFailedAt()).isNull();
        assertThat(order.getTrackingNumber()).isNull();
        verify(shipmentRepository, never()).save(any());
    }

    // ─────────────────────── sondeo con varios bultos ───────────────────────

    @Test
    void theOrderIsNotMarkedDeliveredWhileAParcelIsStillOnTheWay() {
        order.setTrackingNumber("YT-1");
        order.setStatus(OrderStatus.SHIPPED);
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        OrderShipmentEntity dos = shipment(2, "WB-2", "YT-2");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one, dos));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.DELIVERED, "Entregado"));
        when(provider.track(eq("WB-2"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.SHIPPED, "En tránsito"));

        TrackingProgress progress = service.pollEvents(order.getId());

        assertThat(progress.target()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(order.getTrackingStatus()).isEqualTo(OrderStatus.SHIPPED.name());
    }

    @Test
    void theOrderIsDeliveredOnlyWhenAllParcelsAreDelivered() {
        order.setTrackingNumber("YT-1");
        order.setStatus(OrderStatus.SHIPPED);
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        OrderShipmentEntity dos = shipment(2, "WB-2", "YT-2");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one, dos));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.DELIVERED, "Entregado 1"));
        when(provider.track(eq("WB-2"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.DELIVERED, "Entregado 2"));

        TrackingProgress progress = service.pollEvents(order.getId());

        assertThat(progress.target()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(one.getStatus()).isEqualTo(OrderStatus.DELIVERED.name());
        assertThat(dos.getStatus()).isEqualTo(OrderStatus.DELIVERED.name());
    }

    @Test
    void itIsPolledByWaybillAndOnlyFallsBackToTrackingNumberWithoutWaybill() {
        // La guía es como el transportista identifica el envío; el número que ve el cliente puede
        // asignarse más tarde. Consultar por el que no toca devuelve "sin trazabilidad".
        order.setTrackingNumber("YT-1");
        OrderShipmentEntity withWaybill = shipment(1, "WB-1", "YT-1");
        OrderShipmentEntity withoutWaybill = shipment(2, null, "YT-2");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId()))
                .thenReturn(List.of(withWaybill, withoutWaybill));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.DELIVERED, "Entregado"));
        when(provider.track(eq("YT-2"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.DELIVERED, "Entregado"));

        service.pollEvents(order.getId());

        verify(provider).track(eq("WB-1"), any(), eq("ES"));
        verify(provider).track(eq("YT-2"), any(), eq("ES"));
    }

    @Test
    void aParcelWithoutWaybillOrTrackingNumberIsSkippedWithoutBreakingThePoll() {
        order.setTrackingNumber("YT-1");
        OrderShipmentEntity valid = shipment(1, "WB-1", null);
        OrderShipmentEntity orphan = shipment(2, null, null);
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(valid, orphan));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.SHIPPED, "En tránsito"));

        service.pollEvents(order.getId());

        verify(provider, times(1)).track(anyString(), any(), anyString());
    }

    @Test
    void theEventsOfEachParcelAreTaggedWithTheirParcel() {
        order.setTrackingNumber("YT-1");
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.SHIPPED, "En tránsito"));

        service.pollEvents(order.getId());

        ArgumentCaptor<OrderTrackingEventEntity> saved = ArgumentCaptor.forClass(OrderTrackingEventEntity.class);
        verify(trackingRepository).save(saved.capture());
        assertThat(saved.getValue().getShipmentId()).isEqualTo(one.getId());
        assertThat(saved.getValue().getOrderId()).isEqualTo(order.getId());
        assertThat(saved.getValue().getSource()).isEqualTo("YUNEXPRESS");
    }

    @Test
    void aRepeatedPollDoesNotDuplicateTheEventsOfAParcel() {
        order.setTrackingNumber("YT-1");
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(snapshot(OrderStatus.SHIPPED, "En tránsito"));
        when(trackingRepository.findByShipmentIdOrderByOccurredAtAsc(one.getId()))
                .thenReturn(List.of(OrderTrackingEventEntity.builder().orderId(order.getId()).shipmentId(one.getId())
                        .status(OrderStatus.SHIPPED.name()).description("En tránsito").build()));

        service.pollEvents(order.getId());

        verify(trackingRepository, never()).save(any());
    }

    @Test
    void withParcelsTheEventIsStoredOnceAndNotAlsoInTheGlobalTimeline() {
        // Si además se guardara desde el timeline global, cada paso saldría dos veces en el seguimiento.
        order.setTrackingNumber("YT-1");
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one));
        when(provider.track(eq("WB-1"), any(), eq("ES"))).thenReturn(new TrackingSnapshot(OrderStatus.SHIPPED,
                List.of(new TrackingStep(OrderStatus.SHIPPED, "Salió del almacén", "Shenzhen", Instant.now()),
                        new TrackingStep(OrderStatus.SHIPPED, "En tránsito", "Madrid", Instant.now()))));

        service.pollEvents(order.getId());

        verify(trackingRepository, times(2)).save(any());
    }

    // ─────────────────────── vistas ───────────────────────

    @Test
    void aSinglePackageOrderShowsTheBuyerNoPerParcelBreakdown() {
        // "Paquete 1 de 1" no aporta nada al comprador: la lista global y la raíz ya lo dicen todo. El admin
        // sí lo recibe (ver la prueba siguiente), porque en el bulto están la etiqueta y las incidencias.
        order.setStatus(OrderStatus.SHIPPED);
        UUID comprador = UUID.randomUUID();
        order.setUserId(comprador);
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId()))
                .thenReturn(List.of(shipment(1, "WB-1", "YT-1")));

        TrackingView view = service.myTrackingView(comprador, order.getId());

        assertThat(view.shipments()).isEmpty();
        verify(trackingViewMapper, never()).toShipmentView(any(), anyList(), anyList(), any(), any(), any(), any());
    }

    @Test
    void theAdminReceivesTheParcelEvenIfThereIsOnlyOne() {
        // La etiqueta, la anulación de guía y el contador de incidencias viven en el bulto: con una sola guía
        // también tienen que estar en la ficha del admin.
        order.setStatus(OrderStatus.SHIPPED);
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId()))
                .thenReturn(List.of(shipment(1, "WB-1", "YT-1")));
        when(trackingViewMapper.toShipmentView(any(), anyList(), anyList(), any(), any(), any(), any()))
                .thenReturn(new ShipmentTrackingView(1, "YunExpress", "YT-1", "SHIPPED", 500, null, List.of(),
                        List.of(), null, null, null, null, 0));

        TrackingView view = service.adminTrackingView(order.getId());

        assertThat(view.shipments()).hasSize(1);
    }

    @Test
    void withSeveralParcelsEachPackageShowsItsOwnEvents() {
        order.setStatus(OrderStatus.SHIPPED);
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        OrderShipmentEntity dos = shipment(2, "WB-2", "YT-2");
        OrderTrackingEventEntity parcelOneEvent = OrderTrackingEventEntity.builder().orderId(order.getId())
                .shipmentId(one.getId()).status("SHIPPED").description("En tránsito").build();
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of(parcelOneEvent));
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one, dos));
        when(trackingViewMapper.toShipmentView(any(), anyList(), anyList(), any(), any(), any(), any()))
                .thenReturn(new ShipmentTrackingView(1, "YunExpress", "YT-1", "SHIPPED", 500, null, List.of(),
                        List.of(), null, null, null, null, null));

        TrackingView view = service.adminTrackingView(order.getId());

        assertThat(view.shipments()).hasSize(2);
        verify(trackingViewMapper, times(2)).toShipmentView(any(), anyList(), anyList(), any(), any(), any(), any());
    }

    // ─────────────────────── consultas del panel ───────────────────────

    @Test
    void onlyOrdersWithOngoingShipmentArePolled() {
        // Sondear un pedido cancelado o aún sin pagar sería llamar al transportista para nada.
        Order dispatched = new Order();
        dispatched.setId(UUID.randomUUID());
        dispatched.setStatus(OrderStatus.FORWARDED);
        Order enCamino = new Order();
        enCamino.setId(UUID.randomUUID());
        enCamino.setStatus(OrderStatus.SHIPPED);
        Order paid = new Order();
        paid.setId(UUID.randomUUID());
        paid.setStatus(OrderStatus.PAID);
        Order delivered = new Order();
        delivered.setId(UUID.randomUUID());
        delivered.setStatus(OrderStatus.DELIVERED);
        when(orderRepository.findIdsByStatusIn(List.of(OrderStatus.FORWARDED, OrderStatus.SHIPPED)))
                .thenReturn(List.of(dispatched.getId(), enCamino.getId()));

        List<UUID> active = service.activeOrderIds();

        assertThat(active).containsExactly(dispatched.getId(), enCamino.getId());
    }

    @Test
    void theIncidentInboxIsRequestedPagedFromTheServerAndReturnsItsPage() {
        // El filtro (envío abandonado y sin guía) y el orden (más reciente primero) los resuelve ahora la
        // CONSULTA del repositorio, no el servicio: a volumen no se puede traer la tabla entera. Aquí se
        // comprueba que el servicio delega paginado con el tamaño pedido y devuelve lo que llega.
        Order recent = new Order();
        recent.setId(UUID.randomUUID());
        recent.setFulfillmentFailedAt(Instant.parse("2026-07-20T00:00:00Z"));
        Order old = new Order();
        old.setId(UUID.randomUUID());
        old.setFulfillmentFailedAt(Instant.parse("2026-07-01T00:00:00Z"));
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        when(orderRepository.findFailedFulfillments(any())).thenReturn(new PageImpl<>(List.of(recent, old)));

        Page<Order> failed = service.failedFulfillments(0, 25);

        verify(orderRepository).findFailedFulfillments(pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(25);
        assertThat(failed.getContent()).extracting(Order::getId).containsExactly(recent.getId(), old.getId());
    }

    @Test
    void theIncidentInboxTrimsARunawayPageSize() {
        when(orderRepository.findFailedFulfillments(any())).thenReturn(new PageImpl<>(List.of()));
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);

        service.failedFulfillments(0, 100_000);

        verify(orderRepository).findFailedFulfillments(pageable.capture());
        // Un tamaño desbocado se topa a 200: nadie tumba la memoria del admin pidiendo «todo».
        assertThat(pageable.getValue().getPageSize()).isEqualTo(200);
    }

    @Test
    void theTimelineAndParcelsAreReadInOrder() {
        UUID orderId = order.getId();
        OrderTrackingEventEntity event = OrderTrackingEventEntity.builder().orderId(orderId).status("SHIPPED")
                .description("En tránsito").build();
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(orderId)).thenReturn(List.of(event));
        OrderShipmentEntity parcel = shipment(1, "WB-1", "YT-1");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(orderId)).thenReturn(List.of(parcel));

        assertThat(service.timeline(orderId)).containsExactly(event);
        assertThat(service.shipmentsOf(orderId)).containsExactly(parcel);
    }

    /**
     * Las compras al proveedor ya están en camino: estos tests van del transportista internacional, no
     * del tramo chino, y sin este permiso {@code createShipment} se frena antes de llamar al carrier.
     */
    private static SupplierPurchaseService readyPurchases() {
        SupplierPurchaseService s = mock(SupplierPurchaseService.class);
        lenient().when(s.readyForInternationalShipment(any())).thenReturn(true);
        return s;
    }

    /* ─────────────────── contenido del bulto y aviso por paquete ─────────────────── */

    /**
     * El seguimiento enseña qué va dentro de cada paquete.
     *
     * <p>Sin esto, «Paquete 1/2» no decía nada: quien recibía uno no sabía a qué le estaba siguiendo la
     * pista. El reparto ya se calculaba al crear los envíos, pero se tiraba.
     */
    @Test
    void eachParcelShowsWhatItCarries() {
        order.setStatus(OrderStatus.SHIPPED);
        UUID lineId = UUID.randomUUID();
        OrderItem linea = OrderItem.builder().productId(UUID.randomUUID()).quantity(3).titleSnapshot("Chaqueta")
                .imageUrlSnapshot("http://img/1.jpg").variantName("Caño 872 / M").build();
        linea.setId(lineId);
        order.setItems(List.of(linea));
        OrderShipmentEntity one = shipment(1, "WB-1", "YT-1");
        OrderShipmentEntity dos = shipment(2, "WB-2", "YT-2");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(one, dos));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());
        when(shipmentItemRepository.findByShipmentIdIn(anyCollection())).thenReturn(List
                .of(OrderShipmentItemEntity.builder().shipmentId(one.getId()).orderItemId(lineId).quantity(2).build()));

        ArgumentCaptor<List<FulfillmentService.ParcelItemView>> captor = ArgumentCaptor.forClass(List.class);
        when(trackingViewMapper.toShipmentView(any(), anyList(), captor.capture(), any(), any(), any(), any()))
                .thenReturn(new ShipmentTrackingView(1, "YunExpress", "YT-1", "SHIPPED", 500, null, List.of(),
                        List.of(), null, null, null, null, null));

        service.adminTrackingView(order.getId());

        List<FulfillmentService.ParcelItemView> firstParcelItems = captor.getAllValues().get(0);
        assertThat(firstParcelItems).hasSize(1);
        assertThat(firstParcelItems.get(0).title()).isEqualTo("Chaqueta");
        assertThat(firstParcelItems.get(0).imageUrl()).isEqualTo("http://img/1.jpg");
        // Dos de las tres unidades de la línea: el resto viaja en el otro bulto.
        assertThat(firstParcelItems.get(0).quantity()).isEqualTo(2);
        assertThat(captor.getAllValues().get(1)).as("el segundo bulto no tiene contenido registrado").isEmpty();
    }

    /**
     * Un envío anterior a que se guardara el reparto no rompe el seguimiento.
     *
     * <p>Se pinta sin fotos, como siempre, en vez de fallar: es un seguimiento menos rico, no un error.
     */
    @Test
    void aParcelWithoutRecordedContentsIsStillRendered() {
        order.setStatus(OrderStatus.SHIPPED);
        order.setItems(List.of());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId()))
                .thenReturn(List.of(shipment(1, "WB-1", "YT-1"), shipment(2, "WB-2", "YT-2")));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());
        when(shipmentItemRepository.findByShipmentIdIn(anyCollection())).thenReturn(List.of());
        when(trackingViewMapper.toShipmentView(any(), anyList(), anyList(), any(), any(), any(), any()))
                .thenReturn(new ShipmentTrackingView(1, "YunExpress", "YT-1", "SHIPPED", 500, null, List.of(),
                        List.of(), null, null, null, null, null));

        TrackingView view = service.adminTrackingView(order.getId());

        assertThat(view.shipments()).hasSize(2);
    }

    /* ─────────────────── declaración enviada al transportista ─────────────────── */

    /**
     * La declaración transmitida se archiva junto al bulto.
     *
     * <p>Del alta de la guía solo se guardaba el resultado —guía, canal, peso y valor—, así que cuando
     * aduana o el transportista rechazaban un envío no había manera de comprobar qué se había declarado
     * sin entrar al panel del transportista, donde no queda histórico propio.
     */
    @Test
    void theDeclarationSentToTheCarrierIsArchivedWithTheParcel() {
        when(provider.createShipments(order)).thenReturn(List.of(new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15,
                1, 500, 1200, "CH01", List.of(), declaration())));

        service.createShipment(order.getId());

        ArgumentCaptor<OrderShipmentEntity> saved = ArgumentCaptor.forClass(OrderShipmentEntity.class);
        verify(shipmentRepository).save(saved.capture());
        Map<String, Object> archived = saved.getValue().getDeclaration();
        assertThat(archived).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> recipient = (Map<String, Object>) archived.get("receiver");
        assertThat(recipient).containsEntry("city", "Zaragoza").containsEntry("countryCode", "ES")
                .containsEntry("postalCode", "50001");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lineas = (List<Map<String, Object>>) archived.get("lines");
        assertThat(lineas).singleElement().satisfies(l -> {
            assertThat(l).containsEntry("hsCode", "610910").containsEntry("quantity", 2);
            assertThat(l).containsEntry("nameLocal", "棉T恤");
        });
    }

    /**
     * Un transportista que no aporte declaración no puede impedir el despacho.
     *
     * <p>La guía ya está emitida y pagada: perder el envío por no poder archivar una copia sería mucho
     * peor que quedarse sin la copia.
     */
    @Test
    void aShipmentWithoutDeclarationIsRegisteredAnyway() {
        when(provider.createShipments(order))
                .thenReturn(List.of(new FulfillmentResult("YunExpress", "YT-1", "WB-1", 15)));

        service.createShipment(order.getId());

        ArgumentCaptor<OrderShipmentEntity> saved = ArgumentCaptor.forClass(OrderShipmentEntity.class);
        verify(shipmentRepository).save(saved.capture());
        assertThat(saved.getValue().getDeclaration()).isNull();
        assertThat(order.getTrackingNumber()).isEqualTo("YT-1");
    }

    /** La ficha del pedido enseña, por cada bulto, lo que se le declaró al transportista. */
    @Test
    void theAdminSheetShowsWhatWasDeclaredToTheCarrier() {
        order.setStatus(OrderStatus.SHIPPED);
        OrderShipmentEntity parcel = shipment(1, "WB-1", "YT-1");
        parcel.setDeclaration(archivedDeclaration());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(parcel));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());

        TrackingView view = service.adminTrackingView(order.getId());

        assertThat(view.declarations()).singleElement().satisfies(d -> {
            assertThat(d.sequenceNo()).isEqualTo(1);
            assertThat(d.waybillNumber()).isEqualTo("WB-1");
            assertThat(d.declaration().receiver().city()).isEqualTo("Zaragoza");
            assertThat(d.declaration().receiver().addressLines()).containsExactly("Calle Mayor 1");
            assertThat(d.declaration().lines()).singleElement().extracting(FulfillmentProvider.DeclaredLine::hsCode)
                    .isEqualTo("610910");
        });
    }

    /**
     * Un envío anterior a este cambio no tiene declaración archivada y la ficha se abre igual.
     *
     * <p>Es justo cuando algo va mal cuando el admin necesita poder abrir el pedido: fallar aquí sería
     * dejarle sin la pantalla en el peor momento.
     */
    @Test
    void aShipmentWithoutArchivedDeclarationDoesNotBreakTheOrderSheet() {
        order.setStatus(OrderStatus.SHIPPED);
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId()))
                .thenReturn(List.of(shipment(1, "WB-1", "YT-1")));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());

        TrackingView view = service.adminTrackingView(order.getId());

        assertThat(view.declarations()).isEmpty();
    }

    /**
     * La declaración NO viaja en el seguimiento del comprador.
     *
     * <p>Lleva partidas arancelarias, valores declarados, la referencia del proveedor y la URL de origen
     * del artículo: es información del negocio, no del pedido de quien compra.
     */
    @Test
    void theDeclarationDoesNotAppearInTheBuyerTracking() {
        UUID comprador = UUID.randomUUID();
        order.setUserId(comprador);
        order.setStatus(OrderStatus.SHIPPED);
        OrderShipmentEntity parcel = shipment(1, "WB-1", "YT-1");
        parcel.setDeclaration(archivedDeclaration());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(parcel));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(trackingViewMapper.toEventViews(anyList())).thenReturn(List.of());

        TrackingView view = service.myTrackingView(comprador, order.getId());

        assertThat(view.declarations()).isEmpty();
    }
}
