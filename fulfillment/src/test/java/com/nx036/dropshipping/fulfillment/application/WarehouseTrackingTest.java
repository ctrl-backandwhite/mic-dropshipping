package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.catalog.domain.enums.WarehouseStatus;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.application.service.WarehouseStaffNotifier;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.WarehouseOrderStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.WarehouseUnreachableException;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * El seguimiento automático de la orden en el almacén: cada pasada del cron lee el estado y solo AVANZA lo
 * nuestro. Las compras viven en una lista compartida y los simulacros de {@code markReceived}/{@code markPacked}
 * cambian su estado de verdad, para comprobar el resultado y no solo las llamadas.
 */
@ExtendWith(MockitoExtension.class)
class WarehouseTrackingTest {

    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final Instant ARRIVED = Instant.parse("2026-12-08T03:00:00Z");
    private static final Instant PACKED = Instant.parse("2026-12-09T03:00:00Z");

    @Mock
    YunFulfillmentClient client;
    @Mock
    PackOrderExportService exportService;
    @Mock
    SupplierPurchaseService purchaseService;
    @Mock
    PackOrderRegistrationRepository repository;
    @Mock
    OrderRepository orderRepository;
    @Mock
    FulfillmentSyncScheduler fulfillmentSync;
    @Mock
    WarehouseStaffNotifier staffNotice;

    YunfulfillmentPackOrderService service;
    PackOrderRegistrationEntity reg;
    List<SupplierPurchaseEntity> purchases;

    @BeforeEach
    void setUp() {
        service = new YunfulfillmentPackOrderService(client, exportService, purchaseService, repository,
                orderRepository, fulfillmentSync, staffNotice);
        ReflectionTestUtils.setField(service, "enabled", true);
        Instant now = Instant.now();
        reg = PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).orderCode("000094251202000004")
                .serviceType("CONSOLIDATE").ytNumber("YT1").createdAt(now).updatedAt(now).build();
        purchases = List.of(purchase("SF1", SupplierPurchaseStatus.IN_TRANSIT));
        lenient().when(purchaseService.forOrder(ORDER_ID)).thenAnswer(i -> purchases);
        lenient().when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(purchaseService.markReceived(any())).thenAnswer(i -> {
            SupplierPurchaseEntity p = byId(i.getArgument(0));
            p.setStatus(SupplierPurchaseStatus.AT_WAREHOUSE);
            return p;
        });
        lenient().when(purchaseService.markPacked(any(), anyString(), anyString())).thenAnswer(i -> {
            SupplierPurchaseEntity p = byId(i.getArgument(0));
            p.setStatus(SupplierPurchaseStatus.PACKED);
            return p;
        });
    }

    private SupplierPurchaseEntity byId(UUID id) {
        return purchases.stream().filter(p -> p.getId().equals(id)).findFirst().orElseThrow();
    }

    private static SupplierPurchaseEntity purchase(String domestic, SupplierPurchaseStatus status) {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).domesticTracking(domestic)
                .status(status).build();
    }

    private static WarehouseOrderStatus status(WarehouseStatus e, Map<String, Instant> arrivals, Instant packed,
            Instant outbound, List<String> incidents) {
        return new WarehouseOrderStatus(e, e == null ? "9" : e.code(), arrivals, packed, outbound, incidents, 1750L);
    }

    private static Map<String, Instant> arrivals(Object... pares) {
        Map<String, Instant> m = new LinkedHashMap<>();
        for (int i = 0; i < pares.length; i += 2) {
            m.put((String) pares[i], (Instant) pares[i + 1]);
        }
        return m;
    }

    private void theWarehouseResponds(WarehouseOrderStatus e) {
        when(client.queryOrder(reg.getOrderCode())).thenReturn(e);
    }

    @Test
    void receivingAParcelMovesThePurchaseToInWarehouseAndNotifiesBuyerOnce() {
        theWarehouseResponds(
                status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", ARRIVED), null, null, List.of()));

        service.trackOrder(reg);
        service.trackOrder(reg);

        assertThat(purchases.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.AT_WAREHOUSE);
        // Qué se rompe: la segunda pasada (20 min después) volvería a marcar la llegada y a avisar al comprador.
        verify(purchaseService, times(1)).markReceived(purchases.get(0).getId());
        assertThat(reg.getArrivedCount()).isEqualTo(1);
        assertThat(reg.getExpectedCount()).isEqualTo(1);
        assertThat(reg.getWarehouseStatus()).isEqualTo(WarehouseStatus.PENDIENTE_DE_ENVIO);
        assertThat(reg.getWarehouseFeeCnyCents()).isEqualTo(1750L);
        assertThat(reg.getCheckedAt()).isNotNull();
    }

    @Test
    void withSeveralParcelsOnlyTheArrivedOneIsMarked() {
        purchases = List.of(purchase("SF1", SupplierPurchaseStatus.IN_TRANSIT),
                purchase("SF2", SupplierPurchaseStatus.IN_TRANSIT));
        theWarehouseResponds(status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", ARRIVED, "SF2", null), null,
                null, List.of()));

        service.trackOrder(reg);

        assertThat(purchases.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.AT_WAREHOUSE);
        assertThat(purchases.get(1).getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        assertThat(reg.getArrivedCount()).isEqualTo(1);
        assertThat(reg.getExpectedCount()).isEqualTo(2);
    }

    @Test
    void aPurchaseAlreadyMarkedByAdminDoesNotGoBackNorGetTouchedAgain() {
        purchases = List.of(purchase("SF1", SupplierPurchaseStatus.PACKED),
                purchase("SF2", SupplierPurchaseStatus.AT_WAREHOUSE));
        theWarehouseResponds(status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", ARRIVED, "SF2", ARRIVED), null,
                null, List.of()));

        service.trackOrder(reg);

        // Qué se rompe: el cron devolvería a «en el almacén» un bulto que el admin ya dio por reempaquetado.
        verify(purchaseService, never()).markReceived(any());
        verify(purchaseService, never()).markPacked(any(), anyString(), anyString());
        assertThat(purchases.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.PACKED);
    }

    @Test
    void aCancelledPurchaseIsUntouchedEvenIfTheWarehouseSaysItArrived() {
        purchases = List.of(purchase("SF1", SupplierPurchaseStatus.CANCELLED));
        theWarehouseResponds(
                status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", ARRIVED), null, null, List.of()));

        service.trackOrder(reg);

        verify(purchaseService, never()).markReceived(any());
    }

    @Test
    void whenRepackedPurchasesBecomeRepackedEvenIfArrivalWasNotRecorded() {
        purchases = List.of(purchase("SF1", SupplierPurchaseStatus.IN_TRANSIT),
                purchase("SF2", SupplierPurchaseStatus.AT_WAREHOUSE),
                purchase("SF3", SupplierPurchaseStatus.CANCELLED));
        theWarehouseResponds(status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", null, "SF2", ARRIVED), PACKED,
                null, List.of()));

        service.trackOrder(reg);

        // Si el almacén reempaquetó, el bulto llegó: pasa antes por AT_WAREHOUSE para no saltarse el hito.
        verify(purchaseService).markReceived(purchases.get(0).getId());
        verify(purchaseService, never()).markReceived(purchases.get(1).getId());
        verify(purchaseService).markPacked(purchases.get(0).getId(), "000094251202000004", "CONSOLIDATE");
        verify(purchaseService).markPacked(purchases.get(1).getId(), "000094251202000004", "CONSOLIDATE");
        verify(purchaseService, never()).markPacked(eq(purchases.get(2).getId()), anyString(), anyString());
        assertThat(reg.getPackedAt()).isEqualTo(PACKED);
    }

    @Test
    void leavingTheWarehouseStopsPollingAndForcesThatOrdersWaybillPoll() {
        Instant departed = Instant.parse("2026-12-10T10:00:00Z");
        theWarehouseResponds(status(WarehouseStatus.ENVIADA, arrivals("SF1", ARRIVED), PACKED, departed, List.of()));

        service.trackOrder(reg);

        assertThat(reg.getOutboundAt()).isEqualTo(departed);
        // Qué se rompe: el pedido tardaría hasta el siguiente ciclo en pasar a «enviado» y el comprador no sabría que salió.
        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void aShippedStatusWithoutDepartureDateAlsoClosesTracking() {
        theWarehouseResponds(status(WarehouseStatus.ENVIADA, arrivals("SF1", ARRIVED), null, null, List.of()));

        service.trackOrder(reg);

        assertThat(reg.getOutboundAt()).isNotNull();
        assertThat(purchases.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.PACKED);
        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void aFailureForcingTheWaybillPollDoesNotUndoTheRecordedDeparture() {
        theWarehouseResponds(status(WarehouseStatus.ENVIADA, arrivals("SF1", ARRIVED), PACKED, PACKED, List.of()));
        doAnswer(i -> {
            throw new IllegalStateException("transportista caído");
        }).when(fulfillmentSync).syncOrderById(ORDER_ID, true);

        service.trackOrder(reg);

        assertThat(reg.getOutboundAt()).isNotNull();
        verify(repository).save(reg);
    }

    @Test
    void anIncidentNotifiesStaffOnlyOnceWhileItDoesNotChange() {
        theWarehouseResponds(status(WarehouseStatus.INCIDENCIA, arrivals("SF1", null), null, null,
                List.of("Sin pedido: no coincide")));

        service.trackOrder(reg);
        service.trackOrder(reg);

        assertThat(reg.getExceptionInfo()).isEqualTo("Sin pedido: no coincide");
        // Qué se rompe: un correo al admin cada 20 minutos mientras la incidencia siga abierta.
        verify(staffNotice, times(1)).notifyAdmins(any(), any());
    }

    @Test
    void aDifferentIncidentNotifiesAgainAndAResolvedOneClearsTheNotice() {
        theWarehouseResponds(status(WarehouseStatus.INCIDENCIA, arrivals("SF1", null), null, null, List.of("A")));
        service.trackOrder(reg);
        theWarehouseResponds(status(WarehouseStatus.INCIDENCIA, arrivals("SF1", null), null, null, List.of("B")));
        service.trackOrder(reg);
        verify(staffNotice, times(2)).notifyAdmins(any(), any());

        theWarehouseResponds(status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", null), null, null, List.of()));
        service.trackOrder(reg);

        assertThat(reg.getExceptionInfo()).isNull();
    }

    @Test
    void anOrderVoidedInTheWarehouseNotifiesStaffButCancelsNothing() {
        theWarehouseResponds(status(WarehouseStatus.ANULADA, arrivals("SF1", null), null, null, List.of()));

        service.trackOrder(reg);
        service.trackOrder(reg);

        verify(staffNotice, times(1)).notifyAdmins(any(), any());
        // Qué se rompe: cancelar solos el pedido o su registro por un descarte del almacén que puede ser un error.
        verify(client, never()).cancelConsolidationOrder(anyString(), anyString());
        verify(purchaseService, never()).clearRegistrationByApi(any(), any());
        assertThat(reg.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(reg.getWarehouseStatus()).isEqualTo(WarehouseStatus.ANULADA);
    }

    @Test
    void ifTheWarehouseDoesNotRespondNoStatusChangesAndSinceWhenIsNoted() {
        when(client.queryOrder(any()))
                .thenThrow(new WarehouseUnreachableException("Allowed memory size exhausted", null));

        service.trackOrder(reg);
        Instant first = reg.getCheckFailingSince();
        service.trackOrder(reg);

        assertThat(purchases.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        verifyNoInteractions(staffNotice, fulfillmentSync);
        verify(purchaseService, never()).markReceived(any());
        assertThat(reg.getCheckError()).contains("Allowed memory size");
        assertThat(first).isNotNull();
        // La fecha es la de la PRIMERA vez: es lo que mide cuánto lleva el almacén sin contestar.
        assertThat(reg.getCheckFailingSince()).isEqualTo(first);
        assertThat(reg.getCheckedAt()).isNull();
    }

    @Test
    void aSuccessfulQueryClearsTheErrorAndTheSinceMark() {
        reg.setCheckError("fallo");
        reg.setCheckFailingSince(Instant.now().minus(Duration.ofHours(8)));
        theWarehouseResponds(status(WarehouseStatus.EN_REVISION, arrivals("SF1", null), null, null, List.of()));

        service.trackOrder(reg);

        assertThat(reg.getCheckError()).isNull();
        assertThat(reg.getCheckFailingSince()).isNull();
    }

    @Test
    void anUnknownStatusNeitherBreaksNorChangesThePurchase() {
        theWarehouseResponds(status(null, arrivals("SF1", null), null, null, List.of()));

        service.trackOrder(reg);

        assertThat(reg.getWarehouseStatus()).isNull();
        assertThat(purchases.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        assertThat(reg.getCheckedAt()).isNotNull();
    }

    @Test
    void aFailingOrderDoesNotStopTheOthersInTheRun() {
        PackOrderRegistrationEntity other = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED).orderCode("OTRA")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED))
                .thenReturn(List.of(other, reg));
        when(client.queryOrder("OTRA")).thenThrow(new IllegalStateException("bug inesperado"));
        theWarehouseResponds(status(WarehouseStatus.EN_REVISION, arrivals("SF1", null), null, null, List.of()));

        int vistas = service.trackOrders();

        assertThat(vistas).isEqualTo(1);
        assertThat(reg.getCheckedAt()).isNotNull();
    }

    @Test
    void whenDisabledTrackingCallsNobody() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThat(service.trackOrders()).isZero();

        verifyNoInteractions(client);
    }

    @Test
    void ordersWithoutWarehouseCodeAreNotQueried() {
        reg.setOrderCode(null);
        when(repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED))
                .thenReturn(List.of(reg));

        assertThat(service.trackOrders()).isZero();

        verifyNoInteractions(client);
    }

    @Test
    void ordersUnansweredForOverSixHoursAreListedForTheDailyNotice() {
        PackOrderRegistrationEntity without = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED)
                .checkFailingSince(Instant.now().minus(Duration.ofHours(7))).createdAt(Instant.now())
                .updatedAt(Instant.now()).build();
        PackOrderRegistrationEntity recent = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED)
                .checkFailingSince(Instant.now().minus(Duration.ofHours(1))).createdAt(Instant.now())
                .updatedAt(Instant.now()).build();
        PackOrderRegistrationEntity withIncident = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED).exceptionInfo("roto")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED))
                .thenReturn(List.of(without, recent, withIncident));

        assertThat(service.withoutWarehouseReply()).containsExactly(without);
        assertThat(service.withWarehouseIncident()).containsExactly(withIncident);
    }

    // ---------------------------------------------------------------- pedidos repartidos en varios grupos

    private PackOrderRegistrationEntity anotherGroup(int group, PackOrderRegistrationStatus status, Instant departed) {
        return PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).dispatchGroup(group)
                .status(status).orderCode("OTRO" + group).outboundAt(departed).createdAt(Instant.now())
                .updatedAt(Instant.now()).build();
    }

    @Test
    void theOrderIsNotShippedWhileAnotherGroupStaysInTheWarehouse() {
        // Qué se rompería: con un solo grupo fuera se forzaba la guía del pedido y el comprador recibía el
        // aviso de «en camino» con otro paquete todavía en Dongguan.
        reg.setDispatchGroup(1);
        when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID))
                .thenReturn(List.of(reg, anotherGroup(2, PackOrderRegistrationStatus.REGISTERED, null)));
        theWarehouseResponds(status(WarehouseStatus.ENVIADA, arrivals("SF1", ARRIVED), PACKED, PACKED, List.of()));

        service.trackOrder(reg);

        assertThat(reg.getOutboundAt()).isNotNull();
        verify(fulfillmentSync, never()).syncOrderById(any(), anyBoolean());
    }

    @Test
    void whenTheLastGroupLeavesTheOrderWaybillIsForced() {
        reg.setDispatchGroup(2);
        when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID))
                .thenReturn(List.of(anotherGroup(1, PackOrderRegistrationStatus.REGISTERED, PACKED), reg));
        theWarehouseResponds(status(WarehouseStatus.ENVIADA, arrivals("SF1", ARRIVED), PACKED, PACKED, List.of()));

        service.trackOrder(reg);

        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void aCancelledGroupDoesNotStopTheOrderFromBeingShipped() {
        when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID))
                .thenReturn(List.of(anotherGroup(1, PackOrderRegistrationStatus.CANCELLED, null), reg));
        theWarehouseResponds(status(WarehouseStatus.ENVIADA, arrivals("SF1", ARRIVED), PACKED, PACKED, List.of()));

        service.trackOrder(reg);

        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void repackingAGroupOnlyMarksThatGroupsPurchases() {
        // Qué se rompería: el primer grupo reempaquetado daba por empaquetado el pedido entero y el comprador
        // recibía el aviso de «preparado» con mercancía del otro grupo sin haber llegado.
        purchases = List.of(purchase("SF1", SupplierPurchaseStatus.AT_WAREHOUSE),
                purchase("JT2", SupplierPurchaseStatus.IN_TRANSIT));
        reg.setDomesticNumbers("SF1");
        theWarehouseResponds(
                status(WarehouseStatus.PENDIENTE_DE_ENVIO, arrivals("SF1", ARRIVED), PACKED, null, List.of()));

        service.trackOrder(reg);

        verify(purchaseService).markPacked(purchases.get(0).getId(), "000094251202000004", "CONSOLIDATE");
        verify(purchaseService, never()).markPacked(eq(purchases.get(1).getId()), anyString(), anyString());
    }
}
