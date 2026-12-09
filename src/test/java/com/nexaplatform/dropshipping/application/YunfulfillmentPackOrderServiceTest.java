package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BaseException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.AvisoDelAlmacenAlPersonal;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderIssue;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderRow;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.Readiness;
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
        lenient().when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.empty());
        lenient().when(repository.findByStatusIn(anyCollection())).thenReturn(List.of());
        lenient().when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of());
        lenient().when(purchaseService.forOrder(ORDER_ID)).thenReturn(List.of());
    }

    private static ReadyOrder ready(List<String> domestic) {
        Order order = Order.builder().id(ORDER_ID).orderNumber("NX-100").trackingNumber("YT999").build();
        PackServiceType type = PackServiceType.forIncomingParcels(domestic.size());
        PackOrderRow row = new PackOrderRow(type, "CNCHASHAN", domestic, List.of("YT999"), false, false, true,
                type.allowsRemarks() ? "Consolidar en un solo envío" : "");
        return new ReadyOrder(order, List.of(new SupplierPurchaseEntity()), row);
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
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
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
        verify(purchaseService, never()).markRegisteredByApi(any(), anyString(), anyString());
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
        ReadyOrder segundo = new ReadyOrder(order2, List.of(new SupplierPurchaseEntity()), new PackOrderRow(
                PackServiceType.REPACKAGING, "CNCHASHAN", List.of("ZT1"), List.of("YT888"), false, false, true, ""));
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
        verify(purchaseService).markRegisteredByApi(ORDER_ID, "000094251202000004", "REPACKAGING");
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
        verify(purchaseService, never()).markRegisteredByApi(any(), anyString(), anyString());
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
        verify(purchaseService, never()).markRegisteredByApi(any(), anyString(), anyString());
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
        when(exportService.plan()).thenReturn(new PackOrderExportService.PackOrderPlan(List.of(), List.of(),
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
        verify(purchaseService).clearRegistrationByApi(ORDER_ID);
    }

    @Test
    void cancelarUnBorradorLaAnulaPeroNoTocaLasCompras() {
        PackOrderRegistrationEntity r = reg(PackOrderRegistrationStatus.DRAFT);
        r.setOrderCode("OC-3");
        existente(r);
        when(client.cancelConsolidationOrder("OC-3", "prueba")).thenReturn(ok("OC-3"));

        assertThat(service.cancel(ORDER_ID, "prueba").getStatus()).isEqualTo(PackOrderRegistrationStatus.CANCELLED);
        verify(purchaseService, never()).clearRegistrationByApi(any());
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
        verify(purchaseService, never()).clearRegistrationByApi(any());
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
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.empty());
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
        verify(repository).delete(cancelado);

        for (PackOrderRegistrationStatus st : EnumSet.complementOf(EnumSet.of(PackOrderRegistrationStatus.CANCELLED))) {
            PackOrderRegistrationEntity otro = reg(st);
            existente(otro);
            assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                    e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_PENDING.name()));
            verify(repository, never()).delete(otro);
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
}
