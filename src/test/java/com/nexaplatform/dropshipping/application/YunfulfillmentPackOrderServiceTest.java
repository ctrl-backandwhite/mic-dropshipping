package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BaseException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.AvisoDelAlmacenAlPersonal;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderIssue;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderRow;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.Readiness;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.ReadyGroup;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.ReadyOrder;
import com.nexaplatform.dropshipping.application.service.SourcingStageNotifier;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService.RunSummary;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.domain.enums.PackServiceType;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.CreateRequest;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.Outcome;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.RemoteOrder;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentException;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PackOrderRegistrationRepository;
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
    SourcingStageNotifier stageNotifier;
    @Mock
    FulfillmentSyncScheduler fulfillmentSync;
    @Mock
    AvisoDelAlmacenAlPersonal staffNotice;

    YunfulfillmentPackOrderService service;

    @BeforeEach
    void setUp() {
        service = new YunfulfillmentPackOrderService(client, exportService, purchaseService, repository,
                orderRepository, stageNotifier, fulfillmentSync, staffNotice);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "verify", true);
        ReflectionTestUtils.setField(service, "pendingAlertDays", 3);
        lenient().when(repository.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID)).thenReturn(List.of());
        lenient().when(repository.findByStatusIn(anyCollection())).thenReturn(List.of());
        lenient().when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of());
        lenient().when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of());
    }

    private static ReadyOrder ready(List<String> domestic) {
        Order order = Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber("YT999").build();
        PackServiceType type = PackServiceType.forIncomingParcels(domestic.size());
        PackOrderRow row = new PackOrderRow(type, "CNCHASHAN", domestic, List.of("YT999"), false, false, true,
                type.allowsRemarks() ? "Consolidar en un solo envío" : "");
        List<SupplierPurchaseEntity> compras = List.of(new SupplierPurchaseEntity());
        return new ReadyOrder(order, compras, List.of(new ReadyGroup(1, compras, row)));
    }

    private void listo(ReadyOrder... orders) {
        when(exportService.readiness()).thenReturn(new Readiness(List.of(orders), List.of()));
    }

    private static PackOrderRegistrationEntity reg(PackOrderRegistrationStatus status) {
        Instant now = Instant.now();
        return PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).status(status)
                .ytNumber("YT999").claimedAt(now).createdAt(now).updatedAt(now).pendingSince(now).build();
    }

    private void existente(PackOrderRegistrationEntity r) {
        when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID)).thenReturn(List.of(r));
    }

    private void claimGanado(PackOrderRegistrationEntity r) {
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
    void apagadoElCronNoHaceNada() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThat(service.runPending()).isEqualTo(new RunSummary(0, 0, 0));

        verifyNoInteractions(client);
        verify(exportService, never()).readiness();
    }

    @Test
    void elCronSoloDejaPendienteYNuncaEscribeEnElAlmacen() {
        // Qué se rompería: el titular decide qué se envía. Si el cron llamara a createConsolidationOrder,
        // un pedido saldría hacia el almacén sin que nadie lo apruebe.
        listo(ready(List.of("SF123")));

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
    void elCronNoEscribeNiAunqueHayaDudososSoloLee() {
        PackOrderRegistrationEntity dudoso = reg(PackOrderRegistrationStatus.UNCERTAIN);
        dudoso.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(dudoso));
        when(client.listOrdersCreatedSince(any())).thenReturn(List.of());
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        verify(client, never()).createConsolidationOrder(any());
        verify(client, never()).cancelConsolidationOrder(anyString(), anyString());
    }

    @Test
    void unPedidoYaDetectadoNoSeVuelveAInsertarPeroSeRefrescanSusNumeros() {
        PackOrderRegistrationEntity pendiente = reg(PackOrderRegistrationStatus.PENDING);
        pendiente.setDomesticNumbers("SF123");
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(pendiente));
        listo(ready(List.of("SF123", "JT456")));

        RunSummary summary = service.runPending();

        assertThat(summary.detected()).isZero();
        verify(repository, never()).saveAndFlush(any());
        // Un segundo bulto con número nuevo cambia el servicio: se manda lo actual, no lo viejo.
        assertThat(pendiente.getServiceType()).isEqualTo("CONSOLIDATE");
        assertThat(pendiente.getDomesticNumbers()).isEqualTo("SF123,JT456");
    }

    @Test
    void unRegistroCanceladoNoSeVuelveADetectar() {
        when(repository.findByOrderIdIn(anyCollection()))
                .thenReturn(List.of(reg(PackOrderRegistrationStatus.CANCELLED)));
        listo(ready(List.of("SF123")));

        assertThat(service.runPending().detected()).isZero();
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void unPendienteQueDejoDeEstarListoSeBorra() {
        PackOrderRegistrationEntity viejo = reg(PackOrderRegistrationStatus.PENDING);
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING))).thenReturn(List.of(viejo));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        RunSummary summary = service.runPending();

        assertThat(summary.removed()).isEqualTo(1);
        verify(repository).delete(viejo);
    }

    @Test
    void dosReplicasDetectandoElMismoPedidoSoloInsertaUna() {
        listo(ready(List.of("SF123")));
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_order"));

        assertThat(service.runPending().detected()).isZero();
    }

    @Test
    void unFalloConUnPedidoNoImpideDetectarLosDemas() {
        UUID otro = UUID.randomUUID();
        Order order2 = Order.builder().id(otro).orderNumber("NX-101").trackingNumber("YT888").build();
        List<SupplierPurchaseEntity> compras2 = List.of(new SupplierPurchaseEntity());
        ReadyOrder segundo = new ReadyOrder(order2, compras2,
                List.of(new ReadyGroup(1, compras2, new PackOrderRow(PackServiceType.REPACKAGING, "CNCHASHAN",
                        List.of("ZT1"), List.of("YT888"), false, false, true, ""))));
        when(repository.saveAndFlush(any())).thenThrow(new IllegalStateException("bd caída"))
                .thenAnswer(i -> i.getArgument(0));
        listo(ready(List.of("SF123")), segundo);

        assertThat(service.runPending().detected()).isEqualTo(1);
    }

    @Test
    void unaLlamadaEnVueloMuyViejaSeTomaPorDudosaPorqueSuReplicaMurio() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.SUBMITTING);
        r.setClaimedAt(Instant.now().minus(Duration.ofMinutes(30)));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.SUBMITTING))).thenReturn(List.of(r));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
    }

    // ---------------------------------------------------------------- reconciliación (solo lectura)

    @Test
    void unaCreacionDudosaQueSiExistiaSeAdoptaSinRecrearla() {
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
    void unaCreacionDudosaQueNoExisteVuelveAFallidaYNoSeReintentaSola() {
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
    void siNoSePuedeConsultarLaListaLoDudosoSeQuedaComoEstaba() {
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
    void lasDudosasConEsperaSinVencerNoSeConsultanTodavia() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.UNCERTAIN);
        r.setNextAttemptAt(Instant.now().plus(Duration.ofMinutes(1)));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        verify(client, never()).listOrdersCreatedSince(any());
    }

    // ---------------------------------------------------------------- enviar

    @Test
    void enviarUnPendienteDeUnBultoCreaLaOrdenDeReempaquetado() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123")));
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
    void enviarVariosBultosConsolidaConElServicioDeCincoYuanes() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123", "JT456")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-2"));

        service.send(ORDER_ID);

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client).createConsolidationOrder(sent.capture());
        assertThat(sent.getValue().serviceTypeName()).isEqualTo("多个快递一个YT单");
        assertThat(sent.getValue().comment()).isEqualTo("Consolidar en un solo envío");
    }

    @Test
    void conVerifyApagadoEnviarDejaUnBorradorYNoMarcaLasCompras() {
        ReflectionTestUtils.setField(service, "verify", false);
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-3"));

        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.DRAFT);
        assertThat(out.isDraft()).isTrue();
        verify(purchaseService, never()).markRegisteredByApi(any(), any(), anyString(), anyString());
    }

    @Test
    void enviarConUnFailureDejaElMotivoYNoReintentaSolo() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(false, null, "dup", "40001", "YT单号重复"));

        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(out.getLastError()).isEqualTo("[40001] YT单号重复");
        assertThat(out.getNextAttemptAt()).isNull();
        verify(purchaseService, never()).markRegisteredByApi(any(), any(), anyString(), anyString());
    }

    @Test
    void sinConexionQuedaFallidoYUnCorteTrasEnviarQuedaDudoso() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any()))
                .thenThrow(new YunFulfillmentException("No se pudo conectar", false, null));
        assertThat(service.send(ORDER_ID).getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);

        // Qué se rompería: tomar el timeout por «no se creó» y reenviar duplica la orden en el almacén.
        PackOrderRegistrationEntity r2 = reg(PackOrderRegistrationStatus.FAILED);
        existente(r2);
        claimGanado(r2);
        org.mockito.Mockito.doThrow(new YunFulfillmentException("Se cortó la comunicación", true, null)).when(client)
                .createConsolidationOrder(any());
        PackOrderRegistrationEntity out = service.send(ORDER_ID);

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
        assertThat(out.getNextAttemptAt()).isAfter(Instant.now());
    }

    @Test
    void successSinNumeroDeOrdenSeTrataComoDudoso() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(true, null, "Success", null, null));

        assertThat(service.send(ORDER_ID).getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
    }

    @Test
    void reintentarUnFallidoSoloOcurreConElBoton() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.FAILED);
        existente(r);
        claimGanado(r);
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-8"));

        assertThat(service.send(ORDER_ID).getOrderCode()).isEqualTo("OC-8");
        assertThat(r.getAttempts()).isEqualTo(1);
    }

    @Test
    void enviarConElInterruptorApagadoSeRechazaSinLlamar() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_API_DISABLED.name()));
        verifyNoInteractions(client);
    }

    @Test
    void enviarSinRegistroOCanceladoEsNoPendiente() {
        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
        existente(reg(PackOrderRegistrationStatus.CANCELLED));
        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
        verifyNoInteractions(client);
    }

    @Test
    void enviarUnPedidoYaRegistradoSeRechazaParaNoDuplicar() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-5");
        existente(r);

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name()));
        verifyNoInteractions(client);
    }

    @Test
    void enviarUnPedidoConLlamadaEnCursoODudosoSeRechaza() {
        for (PackOrderRegistrationStatus st : List.of(PackOrderRegistrationStatus.SUBMITTING,
                PackOrderRegistrationStatus.UNCERTAIN)) {
            existente(reg(st));
            assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        }
        verifyNoInteractions(client);
    }

    @Test
    void siElPedidoSeSubioAMano_EnviarSeNiegaAunqueEstePendiente() {
        // Qué se rompería: subir el .xls a mano y luego pulsar Enviar registraría el mismo YT dos veces.
        existente(reg(PackOrderRegistrationStatus.PENDING));
        SupplierPurchaseEntity volcada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.IN_TRANSIT).exportedAt(Instant.now()).build();
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(volcada));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name()));
        verifyNoInteractions(client);
    }

    @Test
    void unaCompraCanceladaConOrdenViejaNoImpideEnviar() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        claimGanado(r);
        SupplierPurchaseEntity cancelada = SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.CANCELLED).packOrderNo("VIEJA").build();
        when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of(cancelada));
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-1"));

        assertThat(service.send(ORDER_ID).getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    void enviarUnPedidoQueDejoDeEstarListoExplicaPorQue() {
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
    void siOtroSeAdelantaConElClaimNoSeLlamaAlAlmacen() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenReturn(0);
        listo(ready(List.of("SF123")));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        verify(client, never()).createConsolidationOrder(any());
    }

    // ---------------------------------------------------------------- cancelar

    @Test
    void cancelarUnPendienteSoloLoDescartaAquiSinTocarElAlmacen() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.PENDING);
        existente(r);

        PackOrderRegistrationEntity out = service.cancel(ORDER_ID, "  Cliente pidió cancelar ");

        assertThat(out.getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        assertThat(out.getCancelReason()).isEqualTo("Cliente pidió cancelar");
        verifyNoInteractions(client);
    }

    @Test
    void cancelarUnFallidoTampocoTocaElAlmacen() {
        existente(reg(PackOrderRegistrationStatus.FAILED));

        assertThat(service.cancel(ORDER_ID, "descartado").getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verifyNoInteractions(client);
    }

    @Test
    void cancelarUnaOrdenRegistradaLaAnulaEnElAlmacenYLimpiaLasCompras() {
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
    void cancelarUnBorradorLaAnulaPeroNoTocaLasCompras() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.DRAFT);
        r.setOrderCode("OC-3");
        existente(r);
        when(client.cancelConsolidationOrder("OC-3", "prueba")).thenReturn(ok("OC-3"));

        assertThat(service.cancel(ORDER_ID, "prueba").getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verify(purchaseService, never()).clearRegistrationByApi(any(), any());
    }

    @Test
    void siElAlmacenRechazaLaCancelacionElEstadoNoCambia() {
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
    void siFallaLaRedAlCancelarElEstadoNoCambia() {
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
    void cancelarUnaOrdenDelAlmacenConLaApiApagadaSeRechaza() {
        ReflectionTestUtils.setField(service, "enabled", false);
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.REGISTERED);
        r.setOrderCode("OC-9");
        existente(r);

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_API_DISABLED.name()));
    }

    @Test
    void cancelarConLlamadaEnCursoODudosaEsEnCurso() {
        for (PackOrderRegistrationStatus st : List.of(PackOrderRegistrationStatus.SUBMITTING,
                PackOrderRegistrationStatus.UNCERTAIN)) {
            existente(reg(st));
            assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        }
        verifyNoInteractions(client);
    }

    @Test
    void cancelarDosVecesOSinRegistroFalla() {
        existente(reg(PackOrderRegistrationStatus.CANCELLED));
        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
        when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID)).thenReturn(List.of());
        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOf(BaseException.class);
    }

    @Test
    void elMotivoDeLaCancelacionVaDeTresADoscientosCaracteres() {
        existente(reg(PackOrderRegistrationStatus.PENDING));

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "ab")).isInstanceOf(BaseException.class);
        assertThatThrownBy(() -> service.cancel(ORDER_ID, null)).isInstanceOf(BaseException.class);
        assertThatThrownBy(() -> service.cancel(ORDER_ID, "x".repeat(201))).isInstanceOf(BaseException.class);
        assertThat(service.cancel(ORDER_ID, "x".repeat(200)).getStatus())
                .isEqualTo(PackOrderRegistrationStatus.CANCELLED);
    }

    // ---------------------------------------------------------------- borrar, consultar, bandeja

    @Test
    void soloSePuedeBorrarUnRegistroCancelado() {
        PackOrderRegistrationEntity cancelado = reg(PackOrderRegistrationStatus.CANCELLED);
        existente(cancelado);
        service.reset(ORDER_ID);
        verify(repository).deleteAll(List.of(cancelado));

        for (PackOrderRegistrationStatus st : EnumSet.complementOf(EnumSet.of(PackOrderRegistrationStatus.CANCELLED))) {
            PackOrderRegistrationEntity otro = reg(st);
            existente(otro);
            assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
            verify(repository, never()).deleteAll(List.of(otro));
        }
    }

    @Test
    void borrarUnPedidoSinRegistroEsUn404() {
        assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOf(BaseException.class);
    }

    @Test
    void laBandejaPaginaEnServidorYTraeElNumeroDePedido() {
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
    void laBandejaSinFiltroMiraTodosLosEstadosYAcotaElTamano() {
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
    void losDiasPendienteSoloSeCuentanEnPendiente() {
        PackOrderRegistrationEntity p = reg(PackOrderRegistrationStatus.PENDING);
        p.setPendingSince(Instant.now().minus(Duration.ofDays(5)).minusSeconds(60));

        assertThat(service.daysPending(p)).isEqualTo(5);
        assertThat(service.daysPending(reg(PackOrderRegistrationStatus.FAILED))).isNull();
    }

    @Test
    void pideAtencionUnPendientePasadoDeUmbralUnFallidoOUnDudoso() {
        PackOrderRegistrationEntity reciente = reg(PackOrderRegistrationStatus.PENDING);
        PackOrderRegistrationEntity justoEnElUmbral = reg(PackOrderRegistrationStatus.PENDING);
        justoEnElUmbral.setPendingSince(Instant.now().minus(Duration.ofDays(3)).minusSeconds(60));
        PackOrderRegistrationEntity pasado = reg(PackOrderRegistrationStatus.PENDING);
        pasado.setPendingSince(Instant.now().minus(Duration.ofDays(4)).minusSeconds(60));

        // «Más de 3 días»: con exactamente 3 todavía no.
        assertThat(service.needsAttention(reciente)).isFalse();
        assertThat(service.needsAttention(justoEnElUmbral)).isFalse();
        assertThat(service.needsAttention(pasado)).isTrue();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.FAILED))).isTrue();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.UNCERTAIN))).isTrue();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.REGISTERED))).isFalse();
        assertThat(service.needsAttention(reg(PackOrderRegistrationStatus.CANCELLED))).isFalse();
    }

    @Test
    void losAvisosSoloTraenLoPasadoDeUmbralYLosFallidos() {
        PackOrderRegistrationEntity viejo = reg(PackOrderRegistrationStatus.PENDING);
        viejo.setPendingSince(Instant.now().minus(Duration.ofDays(9)));
        PackOrderRegistrationEntity nuevo = reg(PackOrderRegistrationStatus.PENDING);
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING)))
                .thenReturn(List.of(viejo, nuevo));
        PackOrderRegistrationEntity fallido = reg(PackOrderRegistrationStatus.FAILED);
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.FAILED))).thenReturn(List.of(fallido));

        assertThat(service.overduePending()).containsExactly(viejo);
        assertThat(service.failed()).containsExactly(fallido);
    }

    @Test
    void findAllConListaVaciaNoConsultaLaBaseYIndexaPorPedido() {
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
    private static ReadyGroup grupo(int numero, PackServiceType servicio, List<String> domestic, List<String> yts,
            String nota) {
        List<SupplierPurchaseEntity> compras = domestic.stream().map(d -> SupplierPurchaseEntity.builder()
                .id(UUID.randomUUID()).orderId(ORDER_ID).domesticTracking(d).build()).toList();
        return new ReadyGroup(numero, compras,
                new PackOrderRow(servicio, "CNCHASHAN", domestic, yts, false, false, true, nota));
    }

    private static ReadyOrder pedidoConGrupos(ReadyGroup... grupos) {
        Order order = Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber("YT1").build();
        return new ReadyOrder(order, List.of(), List.of(grupos));
    }

    private static PackOrderRegistrationEntity regDeGrupo(int grupo, PackOrderRegistrationStatus status,
            String domestic, String yts) {
        PackOrderRegistrationEntity r = reg(status);
        r.setGrupo(grupo);
        r.setDomesticNumbers(domestic);
        r.setYtNumber(yts);
        return r;
    }

    private void existentes(PackOrderRegistrationEntity... regs) {
        when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID)).thenReturn(List.of(regs));
    }

    @Test
    void elCronDetectaUnPendientePorCadaGrupoDelPedido() {
        listo(pedidoConGrupos(
                grupo(1, PackServiceType.SPLIT, List.of("SF1"), List.of("YT1", "YT2"), "YT1: A×1; YT2: A×2"),
                grupo(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));

        assertThat(service.runPending().detected()).isEqualTo(2);

        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository, org.mockito.Mockito.times(2)).saveAndFlush(saved.capture());
        assertThat(saved.getAllValues()).extracting(PackOrderRegistrationEntity::getGrupo).containsExactly(1, 2);
        assertThat(saved.getAllValues().get(0).getYtNumber()).isEqualTo("YT1,YT2");
        assertThat(saved.getAllValues().get(0).getServiceType()).isEqualTo("SPLIT");
        assertThat(saved.getAllValues().get(1).getYtNumber()).isEqualTo("YT3");
    }

    @Test
    void elCronNoConfundeLosGruposYRetiraSoloElPendienteQueYaNoEstaListo() {
        // Qué se rompería: comparar solo por pedido borraría o refrescaría el grupo equivocado.
        listo(pedidoConGrupos(grupo(1, PackServiceType.REPACKAGING, List.of("SF1"), List.of("YT1"), "")));
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(g1, g2));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING))).thenReturn(List.of(g1, g2));

        RunSummary resumen = service.runPending();

        assertThat(resumen.removed()).isEqualTo(1);
        verify(repository).delete(g2);
        verify(repository, never()).delete(g1);
    }

    @Test
    void enviarUnPedidoRepartidoCreaUnaOrdenPorGrupoConSuServicioSusGuiasYSuNota() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1,YT2");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);
        claimGanado(g1);
        claimGanado(g2);
        listo(pedidoConGrupos(
                grupo(1, PackServiceType.SPLIT, List.of("SF1"), List.of("YT1", "YT2"), "YT1: A×1; YT2: A×2"),
                grupo(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-1"), ok("OC-2"));

        service.send(ORDER_ID);

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client, org.mockito.Mockito.times(2)).createConsolidationOrder(sent.capture());
        CreateRequest primera = sent.getAllValues().get(0);
        assertThat(primera.serviceTypeName()).isEqualTo("一个快递多个YT单");
        assertThat(primera.trackingNumbers()).containsExactly("YT1", "YT2");
        assertThat(primera.domesticNumbers()).containsExactly("SF1");
        assertThat(primera.comment()).isEqualTo("YT1: A×1; YT2: A×2");
        CreateRequest segunda = sent.getAllValues().get(1);
        assertThat(segunda.serviceTypeName()).isEqualTo("更换包装");
        assertThat(segunda.trackingNumbers()).containsExactly("YT3");
        // Cada orden anota SOLO las compras de su grupo.
        verify(purchaseService).markRegisteredByApi(ORDER_ID, java.util.Set.of("SF1"), "OC-1", "SPLIT");
        verify(purchaseService).markRegisteredByApi(ORDER_ID, java.util.Set.of("JT2"), "OC-2", "REPACKAGING");
    }

    @Test
    void siUnGrupoFallaElOtroSeEnviaYElPedidoMuestraElFallo() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1,YT2");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);
        claimGanado(g1);
        claimGanado(g2);
        listo(pedidoConGrupos(grupo(1, PackServiceType.SPLIT, List.of("SF1"), List.of("YT1", "YT2"), "n"),
                grupo(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(false, null, "dup", "40001", "repetido"),
                ok("OC-2"));

        PackOrderRegistrationEntity visto = service.send(ORDER_ID);

        assertThat(g1.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(g2.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        // El panel enseña el que pide atención: un grupo fallido no puede quedar escondido tras uno bueno.
        assertThat(visto).isSameAs(g1);
    }

    @Test
    void enviarNoLlamaAlAlmacenSiAlgunGrupoYaNoEstaListo() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.PENDING, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);
        listo(pedidoConGrupos(grupo(1, PackServiceType.REPACKAGING, List.of("SF1"), List.of("YT1"), "")));
        when(exportService.plan()).thenReturn(new PackOrderExportService.PackOrderPlan(List.of(), List.of(), List.of(),
                List.of(new PackOrderIssue(ORDER_ID, "NX-100", "Falta el seguimiento nacional"))));

        assertThatThrownBy(() -> service.send(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_READY.name()));
        verifyNoInteractions(client);
    }

    @Test
    void enviarSoloEnviaLosGruposPendientesYDejaElRegistrado() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        g1.setOrderCode("OC-1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.FAILED, "JT2", "YT3");
        existentes(g1, g2);
        claimGanado(g2);
        listo(pedidoConGrupos(grupo(2, PackServiceType.REPACKAGING, List.of("JT2"), List.of("YT3"), "")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-2"));

        service.send(ORDER_ID);

        verify(client, org.mockito.Mockito.times(1)).createConsolidationOrder(any());
        assertThat(g1.getOrderCode()).isEqualTo("OC-1");
    }

    @Test
    void cancelarUnPedidoRepartidoAnulaCadaGrupoEnElAlmacenYLimpiaSoloSusCompras() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1,YT2");
        g1.setOrderCode("OC-1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.REGISTERED, "JT2", "YT3");
        g2.setOrderCode("OC-2");
        PackOrderRegistrationEntity g3 = regDeGrupo(3, PackOrderRegistrationStatus.PENDING, "ZT3", "YT4");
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
    void cancelarConUnGrupoEnCursoNoToculaNingunoDeLosDemas() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        g1.setOrderCode("OC-1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.UNCERTAIN, "JT2", "YT3");
        existentes(g1, g2);

        assertThatThrownBy(() -> service.cancel(ORDER_ID, "motivo")).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
        verifyNoInteractions(client);
        assertThat(g1.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    void cancelarSaltaLosGruposYaCancelados() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.CANCELLED, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.PENDING, "JT2", "YT3");
        existentes(g1, g2);

        service.cancel(ORDER_ID, "motivo");

        assertThat(g2.getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verify(repository, never()).save(g1);
    }

    @Test
    void borrarSoloQuitaLosGruposCanceladosYDejaLosVivos() {
        PackOrderRegistrationEntity g1 = regDeGrupo(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        PackOrderRegistrationEntity g2 = regDeGrupo(2, PackOrderRegistrationStatus.CANCELLED, "JT2", "YT3");
        existentes(g1, g2);

        service.reset(ORDER_ID);

        verify(repository).deleteAll(List.of(g2));
    }

    @Test
    void elRegistroQueSeEnseñaDeUnPedidoEsElQueMasAtencionPide() {
        PackOrderRegistrationEntity ok = regDeGrupo(1, PackOrderRegistrationStatus.REGISTERED, "SF1", "YT1");
        PackOrderRegistrationEntity fallido = regDeGrupo(2, PackOrderRegistrationStatus.FAILED, "JT2", "YT3");
        PackOrderRegistrationEntity dudoso = regDeGrupo(3, PackOrderRegistrationStatus.UNCERTAIN, "ZT3", "YT4");
        existentes(ok, fallido);
        assertThat(service.find(ORDER_ID)).containsSame(fallido);
        existentes(ok, fallido, dudoso);
        assertThat(service.find(ORDER_ID)).containsSame(dudoso);
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(ok, fallido));
        assertThat(service.findAll(List.of(ORDER_ID))).containsEntry(ORDER_ID, fallido);
    }

    @Test
    void laAclaracionComparaConjuntosDeGuiasYNoElTextoConComas() {
        // Qué se rompería: el almacén devuelve las YT en el orden que quiere. Comparar «YT1,YT2» con el texto
        // daba por inexistente una orden que sí se creó y el reintento la duplicaba.
        PackOrderRegistrationEntity r = regDeGrupo(1, PackOrderRegistrationStatus.UNCERTAIN, "SF1", "YT1,YT2");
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
    void laAclaracionNoAdoptaLaOrdenDeOtroGrupoQueSoloComparteUnaGuia() {
        PackOrderRegistrationEntity r = regDeGrupo(2, PackOrderRegistrationStatus.UNCERTAIN, "JT2", "YT3");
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
