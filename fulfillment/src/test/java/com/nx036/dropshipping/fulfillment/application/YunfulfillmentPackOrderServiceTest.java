package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.common.api.exception.BaseException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderIssue;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderRow;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.Readiness;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.ReadyGroup;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.ReadyOrder;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.application.service.WarehouseStaffNotifier;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService.RunSummary;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient.CreateRequest;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient.Outcome;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient.RemoteOrder;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentException;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class YunfulfillmentPackOrderServiceTest {

    private static final UUID ORDER_ID = UUID.randomUUID();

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

    @BeforeEach
    void setUp() {
        service = new YunfulfillmentPackOrderService(client, exportService, purchaseService, repository,
                orderRepository, fulfillmentSync, staffNotice);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "verify", true);
        ReflectionTestUtils.setField(service, "pendingAlertDays", 3);
        lenient().when(repository.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID)).thenReturn(List.of());
        lenient().when(repository.findByStatusIn(anyCollection())).thenReturn(List.of());
        lenient().when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of());
        lenient().when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of());
    }

    private static ReadyOrder ready(List<String> domestic) {
        Order order = Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber("YT999").build();
        PackServiceType type = PackServiceType.forIncomingParcels(domestic.size());
        PackOrderRow row = new PackOrderRow(type, "CNCHASHAN", domestic, List.of("YT999"), false, false, true,
                type.allowsRemarks() ? "Consolidar en un solo envío" : "");
        List<SupplierPurchaseEntity> purchases = List.of(new SupplierPurchaseEntity());
        return new ReadyOrder(order, purchases, List.of(new ReadyGroup(1, purchases, row)));
    }

    private void readyRegistration(ReadyOrder... orders) {
        when(exportService.readiness()).thenReturn(new Readiness(List.of(orders), List.of()));
    }

    private static PackOrderRegistrationEntity reg(PackOrderRegistrationStatus status) {
        Instant now = Instant.now();
        return PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).status(status)
                .ytNumber("YT999").claimedAt(now).createdAt(now).updatedAt(now).pendingSince(now).build();
    }

    private void existente(PackOrderRegistrationEntity r) {
        when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID)).thenReturn(List.of(r));
    }

    private void claimWon(PackOrderRegistrationEntity r) {
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenAnswer(i -> {
            r.setAttempts(r.getAttempts() + 1);
            r.setStatus(PackOrderRegistrationStatus.SUBMITTING);
            return 1;
        });
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));
    }

    private static Outcome ok(String code) {
        return new Outcome(true, code, "Success", null, null);
    }

    // ---------------------------------------------------------------- el cron nunca envía

    @Test
    void whenOffTheCronDoesNothing() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThat(service.runPending()).isEqualTo(new RunSummary(0, 0, 0));

        verifyNoInteractions(client);
        verify(exportService, never()).readiness();
    }

    @Test
    void theCronOnlyLeavesPendingAndNeverWritesToTheWarehouse() {
        // Qué se rompería: el titular decide qué se envía. Si el cron llamara a createConsolidationOrder,
        // un pedido saldría hacia el almacén sin que nadie lo apruebe.
        readyRegistration(ready(List.of("SF123")));

        RunSummary summary = service.runPending();

        assertThat(summary.detected()).isEqualTo(1);
        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).saveAndFlush(saved.capture());
        PackOrderRegistrationEntity r = saved.getValue();
        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.PENDING);
        assertThat(r.getPendingSince()).isNotNull();
        assertThat(r.getAttempts()).isZero();
        assertThat(r.getServiceType()).isEqualTo("REPACKAGING");
        assertThat(r.getYtNumber()).isEqualTo("YT999");
        assertThat(r.getDomesticNumbers()).isEqualTo("SF123");
        verifyNoInteractions(client);
        verify(purchaseService, never()).markRegisteredByApi(any(), any(), anyString(), anyString());
    }

    @Test
    void theCronDoesNotWriteEvenWithDoubtfulOnesItOnlyReads() {
        PackOrderRegistrationEntity doubtful = reg(PackOrderRegistrationStatus.UNCERTAIN);
        doubtful.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN)))
                .thenReturn(List.of(doubtful));
        when(client.listOrdersCreatedSince(any())).thenReturn(List.of());
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        verify(client, never()).createConsolidationOrder(any());
        verify(client, never()).cancelConsolidationOrder(anyString(), anyString());
    }

    @Test
    void anAlreadyDetectedOrderIsNotReinsertedButItsNumbersRefresh() {
        PackOrderRegistrationEntity pending = reg(PackOrderRegistrationStatus.PENDING);
        pending.setDomesticNumbers("SF123");
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(pending));
        readyRegistration(ready(List.of("SF123", "JT456")));

        RunSummary summary = service.runPending();

        assertThat(summary.detected()).isZero();
        verify(repository, never()).saveAndFlush(any());
        // Un segundo bulto con número nuevo cambia el servicio: se manda lo actual, no lo viejo.
        assertThat(pending.getServiceType()).isEqualTo("CONSOLIDATE");
        assertThat(pending.getDomesticNumbers()).isEqualTo("SF123,JT456");
    }

    @Test
    void aCancelledRecordIsNotDetectedAgain() {
        when(repository.findByOrderIdIn(anyCollection()))
                .thenReturn(List.of(reg(PackOrderRegistrationStatus.CANCELLED)));
        readyRegistration(ready(List.of("SF123")));

        assertThat(service.runPending().detected()).isZero();
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void aPendingOneNoLongerReadyIsDeleted() {
        PackOrderRegistrationEntity oldOne = reg(PackOrderRegistrationStatus.PENDING);
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING))).thenReturn(List.of(oldOne));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        RunSummary summary = service.runPending();

        assertThat(summary.removed()).isEqualTo(1);
        verify(repository).delete(oldOne);
    }

    @Test
    void twoReplicasDetectingTheSameOrderOnlyOneInserts() {
        readyRegistration(ready(List.of("SF123")));
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_order"));

        assertThat(service.runPending().detected()).isZero();
    }

    @Test
    void aFailureWithOneOrderDoesNotPreventDetectingTheOthers() {
        UUID other = UUID.randomUUID();
        Order order2 = Order.builder().id(other).orderNumber("NX-101").trackingNumber("YT888").build();
        List<SupplierPurchaseEntity> purchases2 = List.of(new SupplierPurchaseEntity());
        ReadyOrder segundo = new ReadyOrder(order2, purchases2,
                List.of(new ReadyGroup(1, purchases2, new PackOrderRow(PackServiceType.REPACKAGING, "CNCHASHAN",
                        List.of("ZT1"), List.of("YT888"), false, false, true, ""))));
        when(repository.saveAndFlush(any())).thenThrow(new IllegalStateException("bd caída"))
                .thenAnswer(i -> i.getArgument(0));
        readyRegistration(ready(List.of("SF123")), segundo);

        assertThat(service.runPending().detected()).isEqualTo(1);
    }

    @Test
    void aVeryOldInFlightCallIsTakenAsDoubtfulBecauseItsReplicaDied() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.SUBMITTING);
        r.setClaimedAt(Instant.now().minus(Duration.ofMinutes(30)));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.SUBMITTING))).thenReturn(List.of(r));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
    }

    // ---------------------------------------------------------------- reconciliación (solo lectura)

    @Test
    void aDoubtfulCreationThatDidExistIsAdoptedWithoutRecreatingIt() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.UNCERTAIN);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(client.listOrdersCreatedSince(any()))
                .thenReturn(List.of(new RemoteOrder("OC-77", "更换包装", "0", List.of("SF123"), List.of("YT999"))));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        RunSummary summary = service.runPending();

        assertThat(summary.reconciled()).isEqualTo(1);
        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(r.getOrderCode()).isEqualTo("OC-77");
        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void aDoubtfulCreationThatDoesNotExistGoesBackToFailedWithoutAutoRetry() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.UNCERTAIN);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(client.listOrdersCreatedSince(any()))
                .thenReturn(List.of(new RemoteOrder("OC-1", "更换包装", "0", List.of("A"), List.of("YT000")),
                        new RemoteOrder("OC-2", "更换包装", "4", List.of("B"), List.of("YT999"))));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(r.getLastError()).contains("no llegó a crearse");
        assertThat(r.getNextAttemptAt()).isNull();
    }

    @Test
    void ifTheListCannotBeQueriedDoubtfulOnesStayAsTheyWere() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.UNCERTAIN);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(client.listOrdersCreatedSince(any())).thenThrow(new YunFulfillmentException("caído", true, null));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
        assertThat(r.getLastError()).contains("No se pudo aclarar");
    }

    @Test
    void doubtfulOnesWithUnexpiredWaitAreNotQueriedYet() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.UNCERTAIN);
        r.setNextAttemptAt(Instant.now().plus(Duration.ofMinutes(1)));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        verify(client, never()).listOrdersCreatedSince(any());
    }

    // ---------------------------------------------------------------- enviar

    @Test
    void sendingASingleParcelPendingCreatesTheRepackingOrder() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("000094251202000004"));

        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client).createConsolidationOrder(sent.capture());
        assertThat(sent.getValue().serviceTypeName()).isEqualTo("更换包装");
        assertThat(sent.getValue().warehouseCode()).isEqualTo("CNCHASHAN");
        assertThat(sent.getValue().domesticNumbers()).containsExactly("SF123");
        assertThat(sent.getValue().trackingNumbers()).containsExactly("YT999");
        assertThat(sent.getValue().verify()).isTrue();
        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(out.getOrderCode()).isEqualTo("000094251202000004");
        // Las compras salen de la cola del .xls: sin esto el fichero manual repetiría el YT.
        verify(purchaseService).markRegisteredByApi(ORDER_ID, java.util.Set.of("SF123"), "000094251202000004",
                "REPACKAGING");
    }

    @Test
    void sendingSeveralParcelsConsolidatesWithTheFiveYuanService() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123", "JT456")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-2"));

        service.send(ORDER_ID);

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client).createConsolidationOrder(sent.capture());
        assertThat(sent.getValue().serviceTypeName()).isEqualTo("多个快递一个YT单");
        assertThat(sent.getValue().comment()).isEqualTo("Consolidar en un solo envío");
    }

    @Test
    void withVerifyOffSendingLeavesADraftAndDoesNotMarkPurchases() {
        ReflectionTestUtils.setField(service, "verify", false);
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-3"));

        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.DRAFT);
        assertThat(out.isDraft()).isTrue();
        verify(purchaseService, never()).markRegisteredByApi(any(), any(), anyString(), anyString());
    }

    @Test
    void sendingWithAFailureKeepsTheReasonAndDoesNotAutoRetry() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(false, null, "dup", "40001", "YT单号重复"));

        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(out.getLastError()).isEqualTo("[40001] YT单号重复");
        assertThat(out.getNextAttemptAt()).isNull();
        verify(purchaseService, never()).markRegisteredByApi(any(), any(), anyString(), anyString());
    }

    @Test
    void noConnectionLeavesItFailedAndADropAfterSendingLeavesItDoubtful() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any()))
                .thenThrow(new YunFulfillmentException("No se pudo conectar", false, null));
        assertThat(service.send(ORDER_ID).getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);

        // Qué se rompería: tomar el timeout por «no se creó» y reenviar duplica la orden en el almacén.
        PackOrderRegistrationEntity r2 = reg(PackOrderRegistrationStatus.FAILED);
        existente(r2);
        claimWon(r2);
        org.mockito.Mockito.doThrow(new YunFulfillmentException("Se cortó la comunicación", true, null)).when(client)
                .createConsolidationOrder(any());
        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
        assertThat(out.getNextAttemptAt()).isAfter(Instant.now());
    }

    @Test
    void successWithoutOrderNumberIsTreatedAsDoubtful() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(true, null, "Success", null, null));

        assertThat(service.send(ORDER_ID).getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
    }

    @Test
    void retryingAFailedOneOnlyHappensWithTheButton() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.FAILED);
        existente(r);
        claimWon(r);
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-8"));

        assertThat(service.send(ORDER_ID).getOrderCode()).isEqualTo("OC-8");
        assertThat(r.getAttempts()).isEqualTo(1);
    }

    @Test
    void sendingWithTheSwitchOffIsRejectedWithoutCalling() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_API_DISABLED.name()));
        verifyNoInteractions(client);
    }

    @Test
    void sendingWithoutRecordOrCancelledIsNotPending() {
        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
        existente(reg(PackOrderRegistrationStatus.CANCELLED));
        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
        verifyNoInteractions(client);
    }

    @Test
    void sendingAnAlreadyRegisteredOrderIsRejectedToAvoidDuplicates() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-5");
        existente(r);

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name()));
        verifyNoInteractions(client);
    }

    @Test
    void sendingAnOrderWithCallInProgressOrDoubtfulIsRejected() {
        for (PackOrderRegistrationStatus st : List.of(PackOrderRegistrationStatus.SUBMITTING,
                PackOrderRegistrationStatus.UNCERTAIN)) {
            existente(reg(st));
            assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        }
        verifyNoInteractions(client);
    }

    @Test
    void ifTheOrderWasUploadedByHand_SendingIsRefusedEvenIfPending() {
        // Qué se rompería: subir el .xls a mano y luego pulsar Enviar registraría el mismo YT dos veces.
        existente(reg(PackOrderRegistrationStatus.PENDING));
        SupplierPurchaseEntity dumped = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).exportedAt(Instant.now()).build();
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(dumped));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name()));
        verifyNoInteractions(client);
    }

    @Test
    void aCancelledPurchaseWithAnOldOrderDoesNotPreventSending() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimWon(r);
        SupplierPurchaseEntity cancelled = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.CANCELLED).packOrderNo("VIEJA").build();
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(cancelled));
        readyRegistration(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-1"));

        assertThat(service.send(ORDER_ID).getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    void sendingAnOrderNoLongerReadyExplainsWhy() {
        existente(reg(PackOrderRegistrationStatus.PENDING));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));
        when(exportService.plan()).thenReturn(new PackOrderExportService.PackOrderPlan(List.of(), List.of(), List.of(),
                List.of(new PackOrderIssue(ORDER_ID, "NX-100", "El pedido no tiene número YT"))));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class, e -> {
            assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_READY.name());
            assertThat(e.getDetail()).containsExactly("El pedido no tiene número YT");
        });
        verifyNoInteractions(client);
    }

    @Test
    void ifAnotherGetsTheClaimFirstTheWarehouseIsNotCalled() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenReturn(0);
        readyRegistration(ready(List.of("SF123")));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        verify(client, never()).createConsolidationOrder(any());
    }

    // ---------------------------------------------------------------- cancelar

    @Test
    void cancellingAPendingOneOnlyDiscardsItHereWithoutTouchingWarehouse() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);

        PackOrderRegistrationEntity out = service.cancel(ORDER_ID, "  Cliente pidió cancelar ");

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        assertThat(out.getCancelReason()).isEqualTo("Cliente pidió cancelar");
        verifyNoInteractions(client);
    }

    @Test
    void cancellingAFailedOneDoesNotTouchTheWarehouseEither() {
        existente(reg(PackOrderRegistrationStatus.FAILED));

        assertThat(service.cancel(ORDER_ID, "descartado").getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verifyNoInteractions(client);
    }

    @Test
    void cancellingARegisteredOrderVoidsItInTheWarehouseAndClearsPurchases() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-9");
        existente(r);
        when(client.cancelConsolidationOrder("OC-9", "error de datos")).thenReturn(ok("OC-9"));

        PackOrderRegistrationEntity out = service.cancel(ORDER_ID, "error de datos");

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        // Sin limpiar, el .xls y el aviso de destrucción seguirían creyendo que el bulto tiene orden.
        verify(purchaseService).clearRegistrationByApi(eq(ORDER_ID), any());
    }

    @Test
    void cancellingADraftVoidsItButDoesNotTouchPurchases() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.DRAFT);
        r.setOrderCode("OC-3");
        existente(r);
        when(client.cancelConsolidationOrder("OC-3", "prueba")).thenReturn(ok("OC-3"));

        assertThat(service.cancel(ORDER_ID, "prueba").getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verify(purchaseService, never()).clearRegistrationByApi(any(), any());
    }

    @Test
    void ifTheWarehouseRejectsCancellationTheStatusDoesNotChange() {
        // Qué se rompería: dar por cancelada una orden que el almacén ya procesa, y dejar de vigilar un
        // bulto que va a llegar con instrucciones.
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-9");
        existente(r);
        when(client.cancelConsolidationOrder(anyString(), anyString()))
                .thenReturn(new Outcome(false, null, "x", "50002", "订单已审核，无法取消"));

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class, e -> {
            assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_CANCEL_REJECTED.name());
            assertThat(e.getMessage()).contains("订单已审核，无法取消");
        });
        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        verify(purchaseService, never()).clearRegistrationByApi(any(), any());
        verify(repository, never()).save(any());
    }

    @Test
    void ifTheNetworkFailsWhenCancellingTheStatusDoesNotChange() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-9");
        existente(r);
        when(client.cancelConsolidationOrder(anyString(), anyString()))
                .thenThrow(new YunFulfillmentException("Se cortó", true, null));

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_CANCEL_REJECTED.name()));
        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    void cancellingAWarehouseOrderWithTheApiOffIsRejected() {
        ReflectionTestUtils.setField(service, "enabled", false);
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-9");
        existente(r);

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_API_DISABLED.name()));
    }

    @Test
    void cancellingWithACallInProgressOrDoubtfulIsInProgress() {
        for (PackOrderRegistrationStatus st : List.of(PackOrderRegistrationStatus.SUBMITTING,
                PackOrderRegistrationStatus.UNCERTAIN)) {
            existente(reg(st));
            assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        }
        verifyNoInteractions(client);
    }

    @Test
    void cancellingTwiceOrWithoutRecordFails() {
        existente(reg(PackOrderRegistrationStatus.CANCELLED));
        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
        when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID)).thenReturn(List.of());
        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOf(BaseException.class);
    }

    @Test
    void theCancellationReasonIsThreeToTwoHundredChars() {
        existente(reg(PackOrderRegistrationStatus.PENDING));

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "ab")).isInstanceOf(BaseException.class);
        assertThatThrownBy(() -> service.cancel(ORDER_ID, null)).isInstanceOf(BaseException.class);
        assertThatThrownBy(() -> service.cancel(ORDER_ID, "x".repeat(201))).isInstanceOf(BaseException.class);
        assertThat(service.cancel(ORDER_ID, "x".repeat(200)).getStatus())
                .isEqualTo(PackOrderRegistrationStatus.CANCELLED);
    }

    // ---------------------------------------------------------------- borrar, consultar, bandeja

    @Test
    void onlyACancelledRecordCanBeDeleted() {
        PackOrderRegistrationEntity cancelled = reg(PackOrderRegistrationStatus.CANCELLED);
        existente(cancelled);
        service.reset(ORDER_ID);
        verify(repository).deleteAll(List.of(cancelled));

        for (PackOrderRegistrationStatus st : EnumSet.complementOf(EnumSet.of(PackOrderRegistrationStatus.CANCELLED))) {
            PackOrderRegistrationEntity other = reg(st);
            existente(other);
            assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
            verify(repository, never()).deleteAll(List.of(other));
        }
    }

    @Test
    void deletingAnOrderWithoutRecordIsA404() {
        assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOf(BaseException.class);
    }

    @Test
    void theInboxPaginatesOnTheServerAndBringsTheOrderNumber() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        when(repository.findByStatusIn(anyCollection(), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(r)));
        when(orderRepository.findById(ORDER_ID))
                .thenReturn(Optional.of(Order.builder().id(ORDER_ID).orderNumber("NX-100").build()));

        var page = service.list(List.of(PackOrderRegistrationStatus.PENDING), 0, 25);

        assertThat(page.getContent()).singleElement().satisfies(i -> {
            assertThat(i.orderNumber()).isEqualTo("NX-100");
            assertThat(i.registration()).isSameAs(r);
        });
    }

    @Test
    void theUnfilteredInboxLooksAtAllStatusesAndBoundsTheSize() {
        when(repository.findByStatusIn(anyCollection(), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        service.list(null, -5, 9999);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        ArgumentCaptor<java.util.Collection<PackOrderRegistrationStatus>> statuses = ArgumentCaptor
                .forClass(java.util.Collection.class);
        verify(repository).findByStatusIn(statuses.capture(), pageable.capture());
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(PackOrderRegistrationStatus.values());
        assertThat(pageable.getValue().getPageNumber()).isZero();
        assertThat(pageable.getValue().getPageSize()).isEqualTo(100);
    }

    @Test
    void pendingDaysAreOnlyCountedWhilePending() {
        PackOrderRegistrationEntity p = reg(PackOrderRegistrationStatus.PENDING);
        p.setPendingSince(Instant.now().minus(Duration.ofDays(5)).minusSeconds(60));

        assertThat(service.daysPending(p)).isEqualTo(5);
        assertThat(service.daysPending(reg(PackOrderRegistrationStatus.FAILED))).isNull();
    }

    @Test
    void aPendingOverThresholdAFailedOrADoubtfulOneNeedsAttention() {
        PackOrderRegistrationEntity recent = reg(PackOrderRegistrationStatus.PENDING);
        PackOrderRegistrationEntity justAtThreshold = reg(PackOrderRegistrationStatus.PENDING);
        justAtThreshold.setPendingSince(Instant.now().minus(Duration.ofDays(3)).minusSeconds(60));
        PackOrderRegistrationEntity past = reg(PackOrderRegistrationStatus.PENDING);
        past.setPendingSince(Instant.now().minus(Duration.ofDays(4)).minusSeconds(60));

        // «Más de 3 días»: con exactamente 3 todavía no.
        assertThat(service.needsAttention(recent)).isFalse();
        assertThat(service.needsAttention(justAtThreshold)).isFalse();
        assertThat(service.needsAttention(past)).isTrue();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.FAILED))).isTrue();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.UNCERTAIN))).isTrue();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.REGISTERED))).isFalse();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.CANCELLED))).isFalse();
    }

    @Test
    void noticesOnlyBringThoseOverThresholdAndTheFailedOnes() {
        PackOrderRegistrationEntity oldOne = reg(PackOrderRegistrationStatus.PENDING);
        oldOne.setPendingSince(Instant.now().minus(Duration.ofDays(9)));
        PackOrderRegistrationEntity newOne = reg(PackOrderRegistrationStatus.PENDING);
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING)))
                .thenReturn(List.of(oldOne, newOne));
        PackOrderRegistrationEntity failed = reg(PackOrderRegistrationStatus.FAILED);
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.FAILED))).thenReturn(List.of(failed));

        assertThat(service.overduePending()).containsExactly(oldOne);
        assertThat(service.failed()).containsExactly(failed);
    }

    @Test
    void findAllWithEmptyListDoesNotQueryTheDatabaseAndIndexesByOrder() {
        assertThat(service.findAll(List.of())).isEmpty();
        verify(repository, never()).findByOrderIdIn(anyCollection());

        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(r));
        assertThat(service.findAll(List.of(ORDER_ID))).containsEntry(ORDER_ID, r);
        assertThat(service.isEnabled()).isTrue();
        assertThat(service.pendingAlertDays()).isEqualTo(3);
        assertThat(service.find(ORDER_ID)).isEmpty();
    }

    // ---------------------------------------------------------------- un pedido de almacén por grupo de salida

    /** Un grupo de salida listo: sus compras (con seguimiento nacional), sus guías y su servicio. */
    private static ReadyGroup group(int numero, PackServiceType service, List<String> domestic, List<String> yts,
            String nota) {
        List<SupplierPurchaseEntity> purchases = domestic.stream().map(d -> SupplierPurchaseEntity.builder()
                .id(UUID.randomUUID()).orderId(ORDER_ID).domesticTracking(d).build()).toList();
        return new ReadyGroup(numero, purchases,
                new PackOrderRow(service, "CNCHASHAN", domestic, yts, false, false, true, nota));
    }

    private static ReadyOrder orderWithGroups(ReadyGroup... groups) {
        Order order = Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber("YT1").build();
        return new ReadyOrder(order, List.of(), List.of(groups));
    }

    private static PackOrderRegistrationEntity groupRecord(int group, PackOrderRegistrationStatus status,
            String domestic, String yts) {
        PackOrderRegistrationEntity r = reg(status);
        r.setDispatchGroup(group);
        r.setDomesticNumbers(domestic);
        r.setYtNumber(yts);
        return r;
    }

    private void existentes(PackOrderRegistrationEntity... regs) {
        when(repository.findByOrderIdOrderByDispatchGroupAsc(ORDER_ID)).thenReturn(List.of(regs));
    }

    @Test
    void theCronDetectsOnePendingPerOrderGroup() {
        readyRegistration(orderWithGroups(
                group(1, PackServiceType.SPLIT, List.of("SF1"), List.of("YT1", "YT2"), "YT1: A×1; YT2: A×2"),
                group(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));

        assertThat(service.runPending().detected()).isEqualTo(2);

        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository, org.mockito.Mockito.times(2)).saveAndFlush(saved.capture());
        assertThat(saved.getAllValues()).extracting(PackOrderRegistrationEntity::getDispatchGroup).containsExactly(1,
                2);
        assertThat(saved.getAllValues().get(0).getYtNumber()).isEqualTo("YT1,YT2");
        assertThat(saved.getAllValues().get(0).getServiceType()).isEqualTo("SPLIT");
        assertThat(saved.getAllValues().get(1).getYtNumber()).isEqualTo("YT3");
    }

    @Test
    void theCronDoesNotMixGroupsAndRemovesOnlyThePendingNoLongerReady() {
        // Qué se rompería: comparar solo por pedido borraría o refrescaría el grupo equivocado.
        readyRegistration(orderWithGroups(group(1, PackServiceType.REPACKAGING, List.of("SF1"), List.of("YT1"), "")));
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(g1, g2));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING))).thenReturn(List.of(g1, g2));

        RunSummary summary = service.runPending();

        assertThat(summary.removed()).isEqualTo(1);
        verify(repository).delete(g2);
        verify(repository, never()).delete(g1);
    }

    @Test
    void sendingASplitOrderCreatesOneOrderPerGroupWithServiceWaybillsAndNote() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1,YT2");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);
        claimWon(g1);
        claimWon(g2);
        readyRegistration(orderWithGroups(
                group(1, PackServiceType.SPLIT, List.of("SF1"), List.of("YT1", "YT2"), "YT1: A×1; YT2: A×2"),
                group(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-1"), ok("OC-2"));

        service.send(ORDER_ID);

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client, org.mockito.Mockito.times(2)).createConsolidationOrder(sent.capture());
        CreateRequest first = sent.getAllValues().get(0);
        assertThat(first.serviceTypeName()).isEqualTo("一个快递多个YT单");
        assertThat(first.trackingNumbers()).containsExactly("YT1", "YT2");
        assertThat(first.domesticNumbers()).containsExactly("SF1");
        assertThat(first.comment()).isEqualTo("YT1: A×1; YT2: A×2");
        CreateRequest second = sent.getAllValues().get(1);
        assertThat(second.serviceTypeName()).isEqualTo("更换包装");
        assertThat(second.trackingNumbers()).containsExactly("YT3");
        // Cada orden anota SOLO las compras de su grupo.
        verify(purchaseService).markRegisteredByApi(ORDER_ID, java.util.Set.of("SF1"), "OC-1", "SPLIT");
        verify(purchaseService).markRegisteredByApi(ORDER_ID, java.util.Set.of("JT2"), "OC-2", "REPACKAGING");
    }

    @Test
    void ifOneGroupFailsTheOtherIsSentAndTheOrderShowsTheFailure() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1,YT2");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);
        claimWon(g1);
        claimWon(g2);
        readyRegistration(orderWithGroups(group(1, PackServiceType.SPLIT, List.of("SF1"), List.of("YT1", "YT2"), "n"),
                group(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(false, null, "dup", "40001", "repetido"),
                ok("OC-2"));

        PackOrderRegistrationEntity seen = service.send(ORDER_ID);

        assertThat(g1.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(g2.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        // El panel enseña el que pide atención: un grupo fallido no puede quedar escondido tras uno bueno.
        assertThat(seen).isSameAs(g1);
    }

    @Test
    void sendingDoesNotCallTheWarehouseIfAnyGroupIsNoLongerReady() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);
        readyRegistration(orderWithGroups(group(1, PackServiceType.REPACKAGING, List.of("SF1"), List.of("YT1"), "")));
        when(exportService.plan()).thenReturn(new PackOrderExportService.PackOrderPlan(List.of(), List.of(), List.of(),
                List.of(new PackOrderIssue(ORDER_ID, "NX-100", "Falta el seguimiento nacional"))));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_READY.name()));
        verifyNoInteractions(client);
    }

    @Test
    void sendingOnlySendsPendingGroupsAndLeavesTheRegisteredOne() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        g1.setOrderCode("OC-1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.FAILED, "JT2", "YT3");
        existentes(g1, g2);
        claimWon(g2);
        readyRegistration(orderWithGroups(group(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-2"));

        service.send(ORDER_ID);

        verify(client, org.mockito.Mockito.times(1)).createConsolidationOrder(any());
        assertThat(g1.getOrderCode()).isEqualTo("OC-1");
    }

    @Test
    void cancellingASplitOrderVoidsEachGroupAndClearsOnlyItsPurchases() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1,YT2");
        g1.setOrderCode("OC-1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.REGISTERED, "JT2", "YT3");
        g2.setOrderCode("OC-2");
        PackOrderRegistrationEntity g3 = groupRecord(3, PackOrderRegistrationStatus.PENDING, "ZT3", "YT4");
        existentes(g1, g2, g3);
        when(client.cancelConsolidationOrder(anyString(), anyString())).thenReturn(ok("x"));

        service.cancel(ORDER_ID, "error de datos");

        verify(client).cancelConsolidationOrder("OC-1", "error de datos");
        verify(client).cancelConsolidationOrder("OC-2", "error de datos");
        verify(purchaseService).clearRegistrationByApi(ORDER_ID, java.util.Set.of("SF1"));
        verify(purchaseService).clearRegistrationByApi(ORDER_ID, java.util.Set.of("JT2"));
        assertThat(List.of(g1, g2, g3))
                .allSatisfy(g -> assertThat(g.getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED));
    }

    @Test
    void cancellingWithOneGroupInProgressTouchesNoneOfTheOthers() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        g1.setOrderCode("OC-1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.UNCERTAIN, "JT2", "YT3");
        existentes(g1, g2);

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        verifyNoInteractions(client);
        assertThat(g1.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    void cancellingSkipsAlreadyCancelledGroups() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.CANCELLED, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);

        service.cancel(ORDER_ID, "motivo");

        assertThat(g2.getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verify(repository, never()).save(g1);
    }

    @Test
    void deletingOnlyRemovesCancelledGroupsAndKeepsLiveOnes() {
        PackOrderRegistrationEntity g1 = groupRecord(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = groupRecord(2, PackOrderRegistrationStatus.CANCELLED, "JT2", "YT3");
        existentes(g1, g2);

        service.reset(ORDER_ID);

        verify(repository).deleteAll(List.of(g2));
    }

    @Test
    void theRecordShownForAnOrderIsTheOneNeedingMostAttention() {
        PackOrderRegistrationEntity ok = groupRecord(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        PackOrderRegistrationEntity failed = groupRecord(2, PackOrderRegistrationStatus.FAILED, "JT2", "YT3");
        PackOrderRegistrationEntity doubtful = groupRecord(3, PackOrderRegistrationStatus.UNCERTAIN, "ZT3", "YT4");
        existentes(ok, failed);
        assertThat(service.find(ORDER_ID)).containsSame(failed);
        existentes(ok, failed, doubtful);
        assertThat(service.find(ORDER_ID)).containsSame(doubtful);
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(ok, failed));
        assertThat(service.findAll(List.of(ORDER_ID))).containsEntry(ORDER_ID, failed);
    }

    @Test
    void clarificationComparesWaybillSetsNotTheCommaText() {
        // Qué se rompería: el almacén devuelve las YT en el orden que quiere. Comparar «YT1,YT2» con el texto
        // daba por inexistente una orden que sí se creó y el reintento la duplicaba.
        PackOrderRegistrationEntity r = groupRecord(1, PackOrderRegistrationStatus.UNCERTAIN, "SF1", "YT1,YT2");
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(client.listOrdersCreatedSince(any()))
                .thenReturn(List.of(new RemoteOrder("OC-1", "一个快递多个YT单", "0", List.of("SF1"), List.of("YT2", "YT1"))));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(r.getOrderCode()).isEqualTo("OC-1");
    }

    @Test
    void clarificationDoesNotAdoptAnotherGroupsOrderSharingOnlyOneWaybill() {
        PackOrderRegistrationEntity r = groupRecord(2, PackOrderRegistrationStatus.UNCERTAIN, "JT2", "YT3");
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        // La orden del grupo 1 lleva YT1, YT2 y también YT3 (no debería, pero adoptarla sería ligar el grupo 2
        // a una orden que no es la suya).
        when(client.listOrdersCreatedSince(any())).thenReturn(
                List.of(new RemoteOrder("OC-1", "一个快递多个YT单", "0", List.of("SF1"), List.of("YT1", "YT2", "YT3"))));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
    }
}
