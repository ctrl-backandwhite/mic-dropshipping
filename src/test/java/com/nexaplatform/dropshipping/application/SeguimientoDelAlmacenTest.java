package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.AvisoDelAlmacenAlPersonal;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService;
import com.nexaplatform.dropshipping.application.service.SourcingStageNotifier;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService;
import com.nexaplatform.dropshipping.domain.enums.EstadoDelAlmacen;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.AlmacenNoResponde;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.EstadoDeOrdenDelAlmacen;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PackOrderRegistrationRepository;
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
class SeguimientoDelAlmacenTest {

    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final Instant LLEGO = Instant.parse("2026-12-08T03:00:00Z");
    private static final Instant EMPAQUETO = Instant.parse("2026-12-09T03:00:00Z");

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
    PackOrderRegistrationEntity reg;
    List<SupplierPurchaseEntity> compras;

    @BeforeEach
    void setUp() {
        service = new YunfulfillmentPackOrderService(client, exportService, purchaseService, repository,
                orderRepository, stageNotifier, fulfillmentSync, staffNotice);
        ReflectionTestUtils.setField(service, "enabled", true);
        Instant now = Instant.now();
        reg = PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).orderCode("000094251202000004")
                .serviceType("CONSOLIDATE").ytNumber("YT1").createdAt(now).updatedAt(now).build();
        compras = List.of(compra("SF1", SupplierPurchaseStatus.IN_TRANSIT));
        lenient().when(purchaseService.forOrder(ORDER_ID)).thenAnswer(i -> compras);
        lenient().when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(purchaseService.markReceived(any())).thenAnswer(i -> {
            SupplierPurchaseEntity p = porId(i.getArgument(0));
            p.setStatus(SupplierPurchaseStatus.AT_WAREHOUSE);
            return p;
        });
        lenient().when(purchaseService.markPacked(any(), anyString(), anyString())).thenAnswer(i -> {
            SupplierPurchaseEntity p = porId(i.getArgument(0));
            p.setStatus(SupplierPurchaseStatus.PACKED);
            return p;
        });
    }

    private SupplierPurchaseEntity porId(UUID id) {
        return compras.stream().filter(p -> p.getId().equals(id)).findFirst().orElseThrow();
    }

    private static SupplierPurchaseEntity compra(String domestic, SupplierPurchaseStatus status) {
        return SupplierPurchaseEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).domesticTracking(domestic)
                .status(status).build();
    }

    private static EstadoDeOrdenDelAlmacen estado(EstadoDelAlmacen e, Map<String, Instant> llegadas, Instant packed,
            Instant outbound, List<String> incidencias) {
        return new EstadoDeOrdenDelAlmacen(e, e == null ? "9" : e.codigo(), llegadas, packed, outbound, incidencias,
                1750L);
    }

    private static Map<String, Instant> llegadas(Object... pares) {
        Map<String, Instant> m = new LinkedHashMap<>();
        for (int i = 0; i < pares.length; i += 2) {
            m.put((String) pares[i], (Instant) pares[i + 1]);
        }
        return m;
    }

    private void respondeElAlmacen(EstadoDeOrdenDelAlmacen e) {
        when(client.consultarOrden(reg.getOrderCode())).thenReturn(e);
    }

    @Test
    void cuandoElAlmacenRecibeUnBultoLaCompraPasaAEnElAlmacenYSeAvisaAlCompradorUnaSolaVez() {
        respondeElAlmacen(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", LLEGO), null, null, List.of()));

        service.seguirOrden(reg);
        service.seguirOrden(reg);

        assertThat(compras.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.AT_WAREHOUSE);
        // Qué se rompe: la segunda pasada (20 min después) volvería a marcar la llegada y a avisar al comprador.
        verify(purchaseService, times(1)).markReceived(compras.get(0).getId());
        verify(stageNotifier, times(1)).avisaSiAvanza(ORDER_ID);
        assertThat(reg.getArrivedCount()).isEqualTo(1);
        assertThat(reg.getExpectedCount()).isEqualTo(1);
        assertThat(reg.getWarehouseStatus()).isEqualTo(EstadoDelAlmacen.PENDIENTE_DE_ENVIO);
        assertThat(reg.getWarehouseFeeCnyCents()).isEqualTo(1750L);
        assertThat(reg.getCheckedAt()).isNotNull();
    }

    @Test
    void conVariosBultosSoloSeMarcaElQueHaLlegado() {
        compras = List.of(compra("SF1", SupplierPurchaseStatus.IN_TRANSIT),
                compra("SF2", SupplierPurchaseStatus.IN_TRANSIT));
        respondeElAlmacen(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", LLEGO, "SF2", null), null, null,
                List.of()));

        service.seguirOrden(reg);

        assertThat(compras.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.AT_WAREHOUSE);
        assertThat(compras.get(1).getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        assertThat(reg.getArrivedCount()).isEqualTo(1);
        assertThat(reg.getExpectedCount()).isEqualTo(2);
    }

    @Test
    void unaCompraQueElAdminYaMarcoNoRetrocedeNiSeTocaDeNuevo() {
        compras = List.of(compra("SF1", SupplierPurchaseStatus.PACKED),
                compra("SF2", SupplierPurchaseStatus.AT_WAREHOUSE));
        respondeElAlmacen(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", LLEGO, "SF2", LLEGO), null, null,
                List.of()));

        service.seguirOrden(reg);

        // Qué se rompe: el cron devolvería a «en el almacén» un bulto que el admin ya dio por reempaquetado.
        verify(purchaseService, never()).markReceived(any());
        verify(purchaseService, never()).markPacked(any(), anyString(), anyString());
        assertThat(compras.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.PACKED);
    }

    @Test
    void unaCompraCanceladaNoSeTocaAunqueElAlmacenDigaQueLlego() {
        compras = List.of(compra("SF1", SupplierPurchaseStatus.CANCELLED));
        respondeElAlmacen(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", LLEGO), null, null, List.of()));

        service.seguirOrden(reg);

        verify(purchaseService, never()).markReceived(any());
    }

    @Test
    void cuandoElAlmacenReempaquetaLasComprasPasanAReempaquetadasAunqueNoConstaraLaLlegada() {
        compras = List.of(compra("SF1", SupplierPurchaseStatus.IN_TRANSIT),
                compra("SF2", SupplierPurchaseStatus.AT_WAREHOUSE), compra("SF3", SupplierPurchaseStatus.CANCELLED));
        respondeElAlmacen(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", null, "SF2", LLEGO), EMPAQUETO,
                null, List.of()));

        service.seguirOrden(reg);

        // Si el almacén reempaquetó, el bulto llegó: pasa antes por AT_WAREHOUSE para no saltarse el hito.
        verify(purchaseService).markReceived(compras.get(0).getId());
        verify(purchaseService, never()).markReceived(compras.get(1).getId());
        verify(purchaseService).markPacked(compras.get(0).getId(), "000094251202000004", "CONSOLIDATE");
        verify(purchaseService).markPacked(compras.get(1).getId(), "000094251202000004", "CONSOLIDATE");
        verify(purchaseService, never()).markPacked(eq(compras.get(2).getId()), anyString(), anyString());
        assertThat(reg.getPackedAt()).isEqualTo(EMPAQUETO);
    }

    @Test
    void laSalidaDelAlmacenDejaDeConsultarYForzaElSondeoDeLaGuiaDeEsePedido() {
        Instant salio = Instant.parse("2026-12-10T10:00:00Z");
        respondeElAlmacen(estado(EstadoDelAlmacen.ENVIADA, llegadas("SF1", LLEGO), EMPAQUETO, salio, List.of()));

        service.seguirOrden(reg);

        assertThat(reg.getOutboundAt()).isEqualTo(salio);
        // Qué se rompe: el pedido tardaría hasta el siguiente ciclo en pasar a «enviado» y el comprador no sabría que salió.
        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void unEstadoEnviadoSinFechaDeSalidaTambienCierraElSeguimiento() {
        respondeElAlmacen(estado(EstadoDelAlmacen.ENVIADA, llegadas("SF1", LLEGO), null, null, List.of()));

        service.seguirOrden(reg);

        assertThat(reg.getOutboundAt()).isNotNull();
        assertThat(compras.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.PACKED);
        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void unFalloAlForzarElSondeoDeLaGuiaNoDeshaceLaSalidaAnotada() {
        respondeElAlmacen(estado(EstadoDelAlmacen.ENVIADA, llegadas("SF1", LLEGO), EMPAQUETO, EMPAQUETO, List.of()));
        doAnswer(i -> {
            throw new IllegalStateException("transportista caído");
        }).when(fulfillmentSync).syncOrderById(ORDER_ID, true);

        service.seguirOrden(reg);

        assertThat(reg.getOutboundAt()).isNotNull();
        verify(repository).save(reg);
    }

    @Test
    void unaIncidenciaAvisaAlPersonalUnaSolaVezMientrasNoCambie() {
        respondeElAlmacen(estado(EstadoDelAlmacen.INCIDENCIA, llegadas("SF1", null), null, null,
                List.of("Sin pedido: no coincide")));

        service.seguirOrden(reg);
        service.seguirOrden(reg);

        assertThat(reg.getExceptionInfo()).isEqualTo("Sin pedido: no coincide");
        // Qué se rompe: un correo al admin cada 20 minutos mientras la incidencia siga abierta.
        verify(staffNotice, times(1)).avisa(anyString(), anyString());
    }

    @Test
    void unaIncidenciaDistintaVuelveAAvisarYUnaResueltaLimpiaElAviso() {
        respondeElAlmacen(estado(EstadoDelAlmacen.INCIDENCIA, llegadas("SF1", null), null, null, List.of("A")));
        service.seguirOrden(reg);
        respondeElAlmacen(estado(EstadoDelAlmacen.INCIDENCIA, llegadas("SF1", null), null, null, List.of("B")));
        service.seguirOrden(reg);
        verify(staffNotice, times(2)).avisa(anyString(), anyString());

        respondeElAlmacen(estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", null), null, null, List.of()));
        service.seguirOrden(reg);

        assertThat(reg.getExceptionInfo()).isNull();
    }

    @Test
    void unaOrdenAnuladaEnElAlmacenAvisaAlPersonalPeroNoCancelaNada() {
        respondeElAlmacen(estado(EstadoDelAlmacen.ANULADA, llegadas("SF1", null), null, null, List.of()));

        service.seguirOrden(reg);
        service.seguirOrden(reg);

        verify(staffNotice, times(1)).avisa(anyString(), anyString());
        // Qué se rompe: cancelar solos el pedido o su registro por un descarte del almacén que puede ser un error.
        verify(client, never()).cancelConsolidationOrder(anyString(), anyString());
        verify(purchaseService, never()).clearRegistrationByApi(any(), any());
        assertThat(reg.getStatus()).isEqualTo(PackOrderRegistrationStatus.REGISTERED);
        assertThat(reg.getWarehouseStatus()).isEqualTo(EstadoDelAlmacen.ANULADA);
    }

    @Test
    void siElAlmacenNoRespondeNoCambiaNingunEstadoYAnotaDesdeCuando() {
        when(client.consultarOrden(any())).thenThrow(new AlmacenNoResponde("Allowed memory size exhausted", null));

        service.seguirOrden(reg);
        Instant primera = reg.getCheckFailingSince();
        service.seguirOrden(reg);

        assertThat(compras.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        verifyNoInteractions(stageNotifier, staffNotice, fulfillmentSync);
        verify(purchaseService, never()).markReceived(any());
        assertThat(reg.getCheckError()).contains("Allowed memory size");
        assertThat(primera).isNotNull();
        // La fecha es la de la PRIMERA vez: es lo que mide cuánto lleva el almacén sin contestar.
        assertThat(reg.getCheckFailingSince()).isEqualTo(primera);
        assertThat(reg.getCheckedAt()).isNull();
    }

    @Test
    void unaConsultaConExitoLimpiaElErrorYLaMarcaDeDesde() {
        reg.setCheckError("fallo");
        reg.setCheckFailingSince(Instant.now().minus(Duration.ofHours(8)));
        respondeElAlmacen(estado(EstadoDelAlmacen.EN_REVISION, llegadas("SF1", null), null, null, List.of()));

        service.seguirOrden(reg);

        assertThat(reg.getCheckError()).isNull();
        assertThat(reg.getCheckFailingSince()).isNull();
    }

    @Test
    void unEstadoDesconocidoNoRompeNiCambiaLaCompra() {
        respondeElAlmacen(estado(null, llegadas("SF1", null), null, null, List.of()));

        service.seguirOrden(reg);

        assertThat(reg.getWarehouseStatus()).isNull();
        assertThat(compras.get(0).getStatus()).isEqualTo(SupplierPurchaseStatus.IN_TRANSIT);
        assertThat(reg.getCheckedAt()).isNotNull();
    }

    @Test
    void unaOrdenQueFallaNoCortaLasDemasEnLaPasada() {
        PackOrderRegistrationEntity otra = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED).orderCode("OTRA")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED))
                .thenReturn(List.of(otra, reg));
        when(client.consultarOrden("OTRA")).thenThrow(new IllegalStateException("bug inesperado"));
        respondeElAlmacen(estado(EstadoDelAlmacen.EN_REVISION, llegadas("SF1", null), null, null, List.of()));

        int vistas = service.seguirOrdenes();

        assertThat(vistas).isEqualTo(1);
        assertThat(reg.getCheckedAt()).isNotNull();
    }

    @Test
    void apagadoElSeguimientoNoLlamaANadie() {
        ReflectionTestUtils.setField(service, "enabled", false);

        assertThat(service.seguirOrdenes()).isZero();

        verifyNoInteractions(client);
    }

    @Test
    void lasOrdenesSinCodigoDeAlmacenNoSeConsultan() {
        reg.setOrderCode(null);
        when(repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED))
                .thenReturn(List.of(reg));

        assertThat(service.seguirOrdenes()).isZero();

        verifyNoInteractions(client);
    }

    @Test
    void lasOrdenesSinRespuestaDesdeHaceMasDeSeisHorasSeListanParaElAvisoDiario() {
        PackOrderRegistrationEntity sin = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED)
                .checkFailingSince(Instant.now().minus(Duration.ofHours(7))).createdAt(Instant.now())
                .updatedAt(Instant.now()).build();
        PackOrderRegistrationEntity reciente = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED)
                .checkFailingSince(Instant.now().minus(Duration.ofHours(1))).createdAt(Instant.now())
                .updatedAt(Instant.now()).build();
        PackOrderRegistrationEntity conIncidencia = PackOrderRegistrationEntity.builder().id(UUID.randomUUID())
                .orderId(UUID.randomUUID()).status(PackOrderRegistrationStatus.REGISTERED).exceptionInfo("roto")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED))
                .thenReturn(List.of(sin, reciente, conIncidencia));

        assertThat(service.sinRespuestaDelAlmacen()).containsExactly(sin);
        assertThat(service.conIncidenciaEnElAlmacen()).containsExactly(conIncidencia);
    }

    // ---------------------------------------------------------------- pedidos repartidos en varios grupos

    private PackOrderRegistrationEntity otroGrupo(int grupo, PackOrderRegistrationStatus status, Instant salio) {
        return PackOrderRegistrationEntity.builder().id(UUID.randomUUID()).orderId(ORDER_ID).grupo(grupo).status(status)
                .orderCode("OTRO" + grupo).outboundAt(salio).createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    @Test
    void elPedidoNoSeDaPorSalidoMientrasOtroGrupoSigaEnElAlmacen() {
        // Qué se rompería: con un solo grupo fuera se forzaba la guía del pedido y el comprador recibía el
        // aviso de «en camino» con otro paquete todavía en Dongguan.
        reg.setGrupo(1);
        when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID))
                .thenReturn(List.of(reg, otroGrupo(2, PackOrderRegistrationStatus.REGISTERED, null)));
        respondeElAlmacen(estado(EstadoDelAlmacen.ENVIADA, llegadas("SF1", LLEGO), EMPAQUETO, EMPAQUETO, List.of()));

        service.seguirOrden(reg);

        assertThat(reg.getOutboundAt()).isNotNull();
        verify(fulfillmentSync, never()).syncOrderById(any(), anyBoolean());
    }

    @Test
    void cuandoSaleElUltimoGrupoSiSeForzaLaGuiaDelPedido() {
        reg.setGrupo(2);
        when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID))
                .thenReturn(List.of(otroGrupo(1, PackOrderRegistrationStatus.REGISTERED, EMPAQUETO), reg));
        respondeElAlmacen(estado(EstadoDelAlmacen.ENVIADA, llegadas("SF1", LLEGO), EMPAQUETO, EMPAQUETO, List.of()));

        service.seguirOrden(reg);

        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void unGrupoCanceladoNoImpideQueElPedidoSeDeSalido() {
        when(repository.findByOrderIdOrderByGrupoAsc(ORDER_ID))
                .thenReturn(List.of(otroGrupo(1, PackOrderRegistrationStatus.CANCELLED, null), reg));
        respondeElAlmacen(estado(EstadoDelAlmacen.ENVIADA, llegadas("SF1", LLEGO), EMPAQUETO, EMPAQUETO, List.of()));

        service.seguirOrden(reg);

        verify(fulfillmentSync).syncOrderById(ORDER_ID, true);
    }

    @Test
    void elReempaquetadoDeUnGrupoSoloMarcaLasComprasDeEseGrupo() {
        // Qué se rompería: el primer grupo reempaquetado daba por empaquetado el pedido entero y el comprador
        // recibía el aviso de «preparado» con mercancía del otro grupo sin haber llegado.
        compras = List.of(compra("SF1", SupplierPurchaseStatus.AT_WAREHOUSE),
                compra("JT2", SupplierPurchaseStatus.IN_TRANSIT));
        reg.setDomesticNumbers("SF1");
        respondeElAlmacen(
                estado(EstadoDelAlmacen.PENDIENTE_DE_ENVIO, llegadas("SF1", LLEGO), EMPAQUETO, null, List.of()));

        service.seguirOrden(reg);

        verify(purchaseService).markPacked(compras.get(0).getId(), "000094251202000004", "CONSOLIDATE");
        verify(purchaseService, never()).markPacked(eq(compras.get(1).getId()), anyString(), anyString());
    }
}
