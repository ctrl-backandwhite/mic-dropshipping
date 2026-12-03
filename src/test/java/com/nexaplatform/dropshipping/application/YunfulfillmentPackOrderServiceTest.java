package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BaseException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderIssue;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderRow;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.Readiness;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.ReadyOrder;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService.RunSummary;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.domain.enums.PackServiceType;
import com.nexaplatform.dropshipping.domain.model.Order;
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

    YunfulfillmentPackOrderService service;

    @BeforeEach
    void setUp() {
        service = new YunfulfillmentPackOrderService(client, exportService, purchaseService, repository);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "verify", true);
        // El repositorio se comporta como una base de datos: lo guardado se devuelve tal cual.
        lenient().when(repository.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.empty());
        lenient().when(repository.findByStatusIn(anyCollection())).thenReturn(List.of());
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

    private static PackOrderRegistrationEntity existing(PackOrderRegistrationStatus status, int attempts) {
        Instant now = Instant.now();
        return PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).status(status)
                .ytNumber("YT999").attempts(attempts).claimedAt(now).createdAt(now).updatedAt(now).build();
    }

    private static Outcome ok(String code) {
        return new Outcome(true, code, "Success", null, null);
    }

    @Test
    void apagadoNoHaceNingunaLlamadaAlAlmacen() {
        ReflectionTestUtils.setField(service, "enabled", false);

        RunSummary summary = service.runPending();

        assertThat(summary).isEqualTo(new RunSummary(0, 0, 0, 0));
        verify(client, never()).createConsolidationOrder(any());
        verify(exportService, never()).readiness();
    }

    @Test
    void unPedidoListoDeUnBultoSeRegistraComoReempaquetadoYSeAnotaLaOrden() {
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("000094251202000004"));

        RunSummary summary = service.runPending();

        assertThat(summary.registered()).isEqualTo(1);
        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client).createConsolidationOrder(sent.capture());
        assertThat(sent.getValue().serviceTypeName()).isEqualTo("更换包装");
        assertThat(sent.getValue().warehouseCode()).isEqualTo("CNCHASHAN");
        assertThat(sent.getValue().domesticNumbers()).containsExactly("SF123");
        assertThat(sent.getValue().trackingNumbers()).containsExactly("YT999");
        assertThat(sent.getValue().verify()).isTrue();
        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(saved.getValue().getOrderCode()).isEqualTo("000094251202000004");
        assertThat(saved.getValue().getLastError()).isNull();
        // Las compras salen de la cola del .xls: sin esto el fichero manual repetiría el YT.
        verify(purchaseService).markRegisteredByApi(ORDER_ID, "000094251202000004", "REPACKAGING");
    }

    @Test
    void variosBultosSeConsolidanBajoUnYtConElServicioDeCincoYuanes() {
        listo(ready(List.of("SF123", "JT456")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-2"));

        service.runPending();

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client).createConsolidationOrder(sent.capture());
        assertThat(sent.getValue().serviceTypeName()).isEqualTo("多个快递一个YT单");
        assertThat(sent.getValue().domesticNumbers()).containsExactly("SF123", "JT456");
        assertThat(sent.getValue().comment()).isEqualTo("Consolidar en un solo envío");
    }

    @Test
    void conVerifyApagadoLaOrdenQuedaEnBorradorYLasComprasNoSeDanPorRegistradas() {
        // Es el modo de certificar: la orden existe en el almacén pero sin pasar a revisión, así que el
        // bulto sigue pendiente y no debe desaparecer de la cola de trabajo.
        ReflectionTestUtils.setField(service, "verify", false);
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-3"));

        service.runPending();

        ArgumentCaptor<CreateRequest> sent = ArgumentCaptor.forClass(CreateRequest.class);
        verify(client).createConsolidationOrder(sent.capture());
        assertThat(sent.getValue().verify()).isFalse();
        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PackOrderRegistrationStatus.DRAFT);
        assertThat(saved.getValue().isDraft()).isTrue();
        verify(purchaseService, never()).markRegisteredByApi(any(), anyString(), anyString());
    }

    @Test
    void unFailureDelAlmacenDejaElMotivoVisibleYProgramaUnReintento() {
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(false, null, "dup", "40001", "YT单号重复"));

        RunSummary summary = service.runPending();

        assertThat(summary.failed()).isEqualTo(1);
        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).save(saved.capture());
        PackOrderRegistrationEntity r = saved.getValue();
        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(r.getLastError()).isEqualTo("[40001] YT单号重复");
        assertThat(r.getNextAttemptAt()).isAfter(Instant.now().plus(Duration.ofMinutes(4)));
        verify(purchaseService, never()).markRegisteredByApi(any(), anyString(), anyString());
    }

    @Test
    void sinConexionSeReintentaSinSospecharDeUnaOrdenCreada() {
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any()))
                .thenThrow(new YunFulfillmentException("No se pudo conectar", false, null));

        service.runPending();

        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
    }

    @Test
    void unCorteTrasEnviarLaPeticionDejaLaOrdenEnDudaYNoSeRecreaAlInstante() {
        // Qué se rompería: tratar el timeout como «no se creó» y reintentar a ciegas duplica la orden (y
        // el almacén cobra dos veces por un mismo YT).
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any()))
                .thenThrow(new YunFulfillmentException("Se cortó la comunicación", true, null));

        service.runPending();

        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
        assertThat(saved.getValue().getNextAttemptAt()).isAfter(Instant.now());
    }

    @Test
    void successSinNumeroDeOrdenSeTrataComoDudosoNoComoRegistrado() {
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(true, null, "Success", null, null));

        service.runPending();

        ArgumentCaptor<PackOrderRegistrationEntity> saved = ArgumentCaptor.forClass(PackOrderRegistrationEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
        verify(purchaseService, never()).markRegisteredByApi(any(), anyString(), anyString());
    }

    @Test
    void trasAgotarLosIntentosAutomaticosSePideAyudaYNoSeMartillea() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.FAILED, 7);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenAnswer(i -> {
            r.setAttempts(r.getAttempts() + 1);
            r.setStatus(PackOrderRegistrationStatus.SUBMITTING);
            return 1;
        });
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(new Outcome(false, null, "x", "1", "malo"));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.GAVE_UP);
        assertThat(r.getNextAttemptAt()).isNull();
    }

    @Test
    void unRegistroYaHechoNoSeVuelveAEnviarNunca() {
        // La garantía de idempotencia: el almacén rechaza un YT duplicado, pero no se le pregunta.
        for (PackOrderRegistrationStatus st : EnumSet.of(PackOrderRegistrationStatus.REGISTERED,
                PackOrderRegistrationStatus.DRAFT, PackOrderRegistrationStatus.SUBMITTING,
                PackOrderRegistrationStatus.UNCERTAIN)) {
            when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(existing(st, 1)));
            listo(ready(List.of("SF123")));

            RunSummary summary = service.runPending();

            assertThat(summary.skipped()).as(st.name()).isEqualTo(1);
        }
        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void unFallidoNoSeReintentaAntesDeSuEspera() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.FAILED, 1);
        r.setNextAttemptAt(Instant.now().plus(Duration.ofMinutes(30)));
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
        listo(ready(List.of("SF123")));

        service.runPending();

        verify(client, never()).createConsolidationOrder(any());
        verify(repository, never()).claim(any(), anyCollection(), any());
    }

    @Test
    void unGaveUpNoSeReintentaSoloSoloLoReabreElAdmin() {
        when(repository.findByOrderId(ORDER_ID))
                .thenReturn(Optional.of(existing(PackOrderRegistrationStatus.GAVE_UP, 8)));
        listo(ready(List.of("SF123")));

        service.runPending();

        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void dosReplicasALaVezSoloUnaLlamaAlAlmacen() {
        // La otra réplica ya insertó la fila: el índice único de order_id rechaza la segunda.
        listo(ready(List.of("SF123")));
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq_order"));

        RunSummary summary = service.runPending();

        assertThat(summary.skipped()).isEqualTo(1);
        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void siPierdeLaReservaDeUnReintentoNoLlamaAlAlmacen() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.FAILED, 1);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenReturn(0);
        listo(ready(List.of("SF123")));

        service.runPending();

        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void unPedidoQueFallaNoImpideRegistrarLosDemas() {
        UUID otro = UUID.randomUUID();
        ReadyOrder primero = ready(List.of("SF123"));
        Order order2 = Order.builder().id(otro).orderNumber("NX-101").trackingNumber("YT888").build();
        ReadyOrder segundo = new ReadyOrder(order2, List.of(new SupplierPurchaseEntity()), new PackOrderRow(
                PackServiceType.REPACKAGING, "CNCHASHAN", List.of("ZT1"), List.of("YT888"), false, false, true, ""));
        when(repository.findByOrderId(otro)).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any())).thenThrow(new IllegalStateException("bd caída"))
                .thenAnswer(i -> i.getArgument(0));
        listo(primero, segundo);
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-9"));

        RunSummary summary = service.runPending();

        assertThat(summary.failed()).isEqualTo(1);
        assertThat(summary.registered()).isEqualTo(1);
    }

    @Test
    void unaCreacionDudosaQueSiExistiaSeAdoptaSinRecrearla() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.UNCERTAIN, 1);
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
        verify(purchaseService).markRegisteredByApi(eq(ORDER_ID), eq("OC-77"), any());
    }

    @Test
    void unaCreacionDudosaQueNoExisteVuelveAFallidaParaReintentar() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.UNCERTAIN, 1);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        // Existe una orden con OTRO YT y una descartada con el nuestro: ninguna cuenta.
        when(client.listOrdersCreatedSince(any()))
                .thenReturn(List.of(new RemoteOrder("OC-1", "更换包装", "0", List.of("A"), List.of("YT000")),
                        new RemoteOrder("OC-2", "更换包装", "4", List.of("B"), List.of("YT999"))));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.FAILED);
        assertThat(r.getLastError()).contains("no llegó a crearse");
    }

    @Test
    void siNoSePuedeConsultarLaListaLoDudosoSeQuedaComoEstabaSinDecidirNada() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.UNCERTAIN, 1);
        r.setNextAttemptAt(Instant.now().minusSeconds(1));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(client.listOrdersCreatedSince(any())).thenThrow(new YunFulfillmentException("caído", true, null));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
        assertThat(r.getLastError()).contains("No se pudo aclarar");
        assertThat(r.getNextAttemptAt()).isAfter(Instant.now());
    }

    @Test
    void lasDudosasSinEsperaVencidaNoSeConsultanTodavia() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.UNCERTAIN, 1);
        r.setNextAttemptAt(Instant.now().plus(Duration.ofMinutes(1)));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))).thenReturn(List.of(r));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        verify(client, never()).listOrdersCreatedSince(any());
    }

    @Test
    void unaLlamadaEnVueloMuyViejaSeTomaPorDudosaPorqueSuReplicaMurio() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.SUBMITTING, 1);
        r.setClaimedAt(Instant.now().minus(Duration.ofMinutes(30)));
        when(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.SUBMITTING))).thenReturn(List.of(r));
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));

        service.runPending();

        assertThat(r.getStatus()).isEqualTo(PackOrderRegistrationStatus.UNCERTAIN);
    }

    @Test
    void forzarConElInterruptorApagadoSeRechazaSinLlamar() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThatThrownBy(() -> service.registerNow(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_API_DISABLED.name()));
        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void forzarUnPedidoYaRegistradoSeRechazaParaNoDuplicar() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.REGISTERED, 1);
        r.setOrderCode("OC-5");
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));

        assertThatThrownBy(() -> service.registerNow(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name()));
        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void forzarUnPedidoConLlamadaEnCursoSeRechaza() {
        when(repository.findByOrderId(ORDER_ID))
                .thenReturn(Optional.of(existing(PackOrderRegistrationStatus.SUBMITTING, 1)));

        assertThatThrownBy(() -> service.registerNow(ORDER_ID)).isInstanceOfSatisfying(BaseException.class,
                e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_IN_PROGRESS.name()));
    }

    @Test
    void forzarUnPedidoNoListoExplicaPorQueFalta() {
        when(exportService.readiness()).thenReturn(new Readiness(List.of(), List.of()));
        when(exportService.plan()).thenReturn(new PackOrderExportService.PackOrderPlan(List.of(), List.of(),
                List.of(new PackOrderIssue(ORDER_ID, "NX-100", "El pedido no tiene número YT"))));

        assertThatThrownBy(() -> service.registerNow(ORDER_ID)).isInstanceOfSatisfying(BaseException.class, e -> {
            assertThat(e.getCode()).isEqualTo(ErrorCode.PACK_ORDER_NOT_READY.name());
            assertThat(e.getDetail()).containsExactly("El pedido no tiene número YT");
        });
    }

    @Test
    void forzarUnGaveUpSaltaLaEsperaYLoReabre() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.GAVE_UP, 8);
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenAnswer(i -> {
            r.setAttempts(9);
            r.setStatus(PackOrderRegistrationStatus.SUBMITTING);
            return 1;
        });
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-8"));

        PackOrderRegistrationEntity result = service.registerNow(ORDER_ID);

        assertThat(result.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(result.getOrderCode()).isEqualTo("OC-8");
    }

    @Test
    void forzarUnPedidoDudosoPrimeroAclaraSiExisteYNoCreaOtro() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.UNCERTAIN, 1);
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
        when(client.listOrdersCreatedSince(any()))
                .thenReturn(List.of(new RemoteOrder("OC-11", "更换包装", "0", List.of("SF123"), List.of("YT999"))));

        PackOrderRegistrationEntity result = service.registerNow(ORDER_ID);

        assertThat(result.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        verify(client, never()).createConsolidationOrder(any());
    }

    @Test
    void forzarUnPedidoDudosoQueNoExisteLoRecreaEnLaMismaLlamada() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.UNCERTAIN, 1);
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));
        when(client.listOrdersCreatedSince(any())).thenReturn(List.of());
        when(repository.claim(eq(r.getId()), anyCollection(), any())).thenAnswer(i -> {
            r.setAttempts(2);
            r.setStatus(PackOrderRegistrationStatus.SUBMITTING);
            return 1;
        });
        when(repository.findById(r.getId())).thenReturn(Optional.of(r));
        listo(ready(List.of("SF123")));
        when(client.createConsolidationOrder(any())).thenReturn(ok("OC-12"));

        assertThat(service.registerNow(ORDER_ID).getOrderCode()).isEqualTo("OC-12");
    }

    @Test
    void borrarElRegistroPermiteRepetirloPeroNoSiHayUnaLlamadaEnVuelo() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.REGISTERED, 1);
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(r));

        service.reset(ORDER_ID);

        verify(repository).delete(r);

        PackOrderRegistrationEntity enVuelo = existing(PackOrderRegistrationStatus.SUBMITTING, 1);
        when(repository.findByOrderId(ORDER_ID)).thenReturn(Optional.of(enVuelo));
        assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOf(BaseException.class);
        verify(repository, never()).delete(enVuelo);
    }

    @Test
    void borrarUnPedidoSinRegistroEsUn404() {
        assertThatThrownBy(() -> service.reset(ORDER_ID)).isInstanceOf(BaseException.class);
    }

    @Test
    void laEsperaDeReintentoCreceYTieneTope() {
        assertThat(YunfulfillmentPackOrderService.backoff(1)).isEqualTo(Duration.ofMinutes(5));
        assertThat(YunfulfillmentPackOrderService.backoff(2)).isEqualTo(Duration.ofMinutes(10));
        assertThat(YunfulfillmentPackOrderService.backoff(3)).isEqualTo(Duration.ofMinutes(20));
        assertThat(YunfulfillmentPackOrderService.backoff(40)).isEqualTo(Duration.ofHours(6));
        assertThat(YunfulfillmentPackOrderService.backoff(0)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void findAllConLaListaVaciaNoConsultaLaBaseDeDatos() {
        assertThat(service.findAll(List.of())).isEmpty();
        verify(repository, never()).findByOrderIdIn(anyCollection());
    }

    @Test
    void findAllIndexaLosRegistrosPorPedido() {
        PackOrderRegistrationEntity r = existing(PackOrderRegistrationStatus.REGISTERED, 1);
        when(repository.findByOrderIdIn(anyCollection())).thenReturn(List.of(r));

        assertThat(service.findAll(List.of(ORDER_ID))).containsEntry(ORDER_ID, r);
        assertThat(service.isEnabled()).isTrue();
        assertThat(service.find(ORDER_ID)).isEmpty();
    }
}
