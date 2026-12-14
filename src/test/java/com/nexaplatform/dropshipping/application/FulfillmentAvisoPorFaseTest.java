package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.api.mapper.TrackingViewMapper;
import com.nexaplatform.dropshipping.application.service.FulfillmentService;
import com.nexaplatform.dropshipping.application.service.OpsAlertService;
import com.nexaplatform.dropshipping.application.service.OrderEmailService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService;
import com.nexaplatform.dropshipping.application.service.ShipmentPhaseNotifier;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingStep;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderTrackingEventEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.nexaplatform.dropshipping.config.FulfillmentTestUtil.unSoloTransportista;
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
class FulfillmentAvisoPorFaseTest {

    private static final String PAIS = "ES";
    private static final String GUIA = "WB-1";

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
    private OrderShipmentEntity bulto;

    @BeforeEach
    void prepararEscenario() {
        orderRepository = mock(OrderRepository.class);
        trackingRepository = mock(OrderTrackingEventRepository.class);
        provider = mock(FulfillmentProvider.class);
        shipmentRepository = mock(OrderShipmentRepository.class);
        notifier = mock(ShipmentPhaseNotifier.class);
        incidents = mock(ShipmentIncidentService.class);
        OrderEmailService orderEmailService = mock(OrderEmailService.class);

        SupplierPurchaseService compras = mock(SupplierPurchaseService.class);
        lenient().when(compras.readyForInternationalShipment(any())).thenReturn(true);

        service = new FulfillmentService(orderRepository, trackingRepository, unSoloTransportista(provider),
                mock(UserRepository.class), orderEmailService, new ObjectMapper(), mock(YunExpressEventCipher.class),
                mock(OpsAlertService.class), shipmentRepository, mock(OrderShipmentItemRepository.class),
                mock(TrackingViewMapper.class), compras, notifier, incidents);

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-AVISOS-1");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingCountry(PAIS);
        order.setUserId(UUID.randomUUID());
        order.setTrackingNumber("YT-1");
        order.setForwardedAt(Instant.parse("2026-07-01T08:00:00Z"));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        bulto = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(1).waybillNumber(GUIA)
                .trackingNumber("YT-1").build();
        bulto.setId(UUID.randomUUID());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(bulto));

        doblarTimelineConMemoria();
    }

    @Test
    @DisplayName("al llegar a una fase nueva se avisa de esa fase, y no de cada hito")
    void avisaAlCambiarDeFaseYNoPorCadaHito() {
        // Tres hitos del mismo tramo (tránsito) y dos de aduana: dos fases, un solo aviso de aduana.
        cuandoElTransportistaCuenta(paso("a", ShipmentPhase.EN_TRANSITO, 0), paso("b", ShipmentPhase.EN_TRANSITO, 1),
                paso("c", ShipmentPhase.EN_ADUANA, 2), paso("d", ShipmentPhase.EN_ADUANA, 3));

        service.pollEvents(order.getId());

        verify(notifier, times(1)).avisa(eq(order), eq(bulto), eq(ShipmentPhase.EN_ADUANA), eq(1), eq(false));
        // Cuatro hitos y UNA sola llamada: la del cambio de fase. El tránsito que se atravesó por el camino
        // no se avisa, y los dos hitos de aduana no son dos avisos.
        verify(notifier, times(1)).avisa(any(), any(), any(), eq(1), eq(false));
    }

    @Test
    @DisplayName("volver a sondear lo mismo no vuelve a avisar de nada")
    void noRepiteElAvisoDeUnaFaseYaContada() {
        cuandoElTransportistaCuenta(paso("a", ShipmentPhase.EN_TRANSITO, 0), paso("c", ShipmentPhase.EN_ADUANA, 2));
        service.pollEvents(order.getId());
        verify(notifier, times(1)).avisa(any(), any(), any(), eq(1), eq(false));

        service.pollEvents(order.getId());

        verify(notifier, times(1)).avisa(any(), any(), any(), eq(1), eq(false));
    }

    @Test
    @DisplayName("un bulto anterior a las fases adopta la suya sin avisar: de esos ya salió el correo antiguo")
    void unBultoAnteriorALasFasesNoAvisaAlDesplegar() {
        // Hito guardado ANTES de que existieran las fases: sin fase.
        timeline.add(OrderTrackingEventEntity.builder().orderId(order.getId()).shipmentId(bulto.getId())
                .status("SHIPPED").description("a").build());
        cuandoElTransportistaCuenta(paso("a", ShipmentPhase.EN_TRANSITO, 0), paso("c", ShipmentPhase.EN_ADUANA, 2));

        service.pollEvents(order.getId());

        verifyNoInteractions(notifier);
        assertThat(bulto.getPhase()).isEqualTo("EN_ADUANA");
    }

    /**
     * Un sondeo sin datos (freno, error, AT014002) NO es un estado. Antes devolvía FORWARDED y el bulto
     * entregado volvía a «registrado».
     */
    @Test
    @DisplayName("un sondeo sin datos no toca el bulto ni el pedido")
    void unSondeoSinDatosNoTocaNada() {
        bulto.setStatus("DELIVERED");
        bulto.setPhase("ENTREGADO");
        order.setTrackingStatus("DELIVERED");
        when(provider.track(eq(GUIA), any(), eq(PAIS))).thenReturn(TrackingSnapshot.sinRespuesta());

        FulfillmentService.TrackingProgress progreso = service.pollEvents(order.getId());

        assertThat(bulto.getStatus()).isEqualTo("DELIVERED");
        assertThat(bulto.getPhase()).isEqualTo("ENTREGADO");
        assertThat(order.getTrackingStatus()).isEqualTo("DELIVERED");
        assertThat(progreso.target()).isEqualTo(progreso.current());
        verify(shipmentRepository, never()).save(any());
        verifyNoInteractions(notifier);
    }

    @Test
    @DisplayName("el estado y la fase del bulto solo avanzan aunque el transportista conteste con datos rezagados")
    void elBultoNoRetrocede() {
        bulto.setStatus("SHIPPED");
        bulto.setPhase("EN_REPARTO");
        timeline.add(OrderTrackingEventEntity.builder().orderId(order.getId()).shipmentId(bulto.getId())
                .status("SHIPPED").description("x").phase("EN_REPARTO").build());
        when(provider.track(eq(GUIA), any(), eq(PAIS))).thenReturn(new TrackingSnapshot(OrderStatus.FORWARDED,
                List.of(paso("a", ShipmentPhase.EN_ALMACEN, 0)), false, ShipmentPhase.EN_ALMACEN, List.of()));

        service.pollEvents(order.getId());

        assertThat(bulto.getStatus()).isEqualTo("SHIPPED");
        assertThat(bulto.getPhase()).isEqualTo("EN_REPARTO");
        verifyNoInteractions(notifier);
    }

    @Test
    @DisplayName("una incidencia del seguimiento se pasa al servicio de incidencias")
    void lasIncidenciasSeRegistran() {
        FulfillmentProvider.TrackingIncident incidencia = new FulfillmentProvider.TrackingIncident("FPX_Y_X",
                "destruido", false, "texto", Instant.parse("2026-07-05T09:00:00Z"));
        when(provider.track(eq(GUIA), any(), eq(PAIS))).thenReturn(new TrackingSnapshot(OrderStatus.SHIPPED, List.of(),
                false, ShipmentPhase.INCIDENCIA, List.of(incidencia)));

        service.pollEvents(order.getId());

        verify(incidents).registra(eq("NX-AVISOS-1"), eq(bulto), any(), eq(List.of(incidencia)));
        ArgumentCaptor<ShipmentPhase> fase = ArgumentCaptor.forClass(ShipmentPhase.class);
        verify(notifier).avisa(eq(order), eq(bulto), fase.capture(), eq(1), eq(false));
        assertThat(fase.getValue()).isEqualTo(ShipmentPhase.INCIDENCIA);
    }

    @Test
    @DisplayName("el botón del panel salta el freno de ritmo")
    void elAdminSaltaElFreno() {
        when(provider.trackSinFreno(eq(GUIA), any(), eq(PAIS))).thenReturn(TrackingSnapshot.sinRespuesta());

        service.pollEvents(order.getId(), true);

        verify(provider).trackSinFreno(eq(GUIA), any(), eq(PAIS));
        verify(provider, never()).track(any(), any(), any());
    }

    @Test
    @DisplayName("si el pedido aún no ha salido, el aviso de fase espera a que salga «va en camino»")
    void elAvisoDeFaseDeUnPedidoQueNoHaSalidoSeDevuelveYNoSeManda() {
        order.setStatus(OrderStatus.FORWARDED);
        cuandoElTransportistaCuenta(paso("a", ShipmentPhase.EN_TRANSITO, 0), paso("c", ShipmentPhase.EN_ADUANA, 2));

        FulfillmentService.TrackingProgress progreso = service.pollEvents(order.getId());

        verifyNoInteractions(notifier);
        assertThat(progreso.avisos()).containsExactly(
                new FulfillmentService.AvisoPendiente(bulto.getId(), ShipmentPhase.EN_ADUANA, 1, false, false));

        service.avisaPendientes(order.getId(), progreso.avisos());

        verify(notifier).avisa(eq(order), eq(bulto), eq(ShipmentPhase.EN_ADUANA), eq(1), eq(false));
    }

    @Test
    @DisplayName("un pedido que ya había salido avisa en el mismo sondeo y no deja nada pendiente")
    void unPedidoYaEnviadoAvisaEnElSondeo() {
        cuandoElTransportistaCuenta(paso("c", ShipmentPhase.EN_ADUANA, 2));

        FulfillmentService.TrackingProgress progreso = service.pollEvents(order.getId());

        verify(notifier).avisa(eq(order), eq(bulto), eq(ShipmentPhase.EN_ADUANA), eq(1), eq(false));
        assertThat(progreso.avisos()).isEmpty();
    }

    private TrackingStep paso(String descripcion, ShipmentPhase fase, int hora) {
        return new TrackingStep(OrderStatus.SHIPPED, descripcion, "Madrid, ES",
                Instant.parse("2026-07-05T09:00:00Z").plusSeconds(hora * 3600L), fase, descripcion);
    }

    /** Lo que el transportista responde al consultar la guía, en el orden en que ocurrió. */
    private void cuandoElTransportistaCuenta(TrackingStep... pasos) {
        ShipmentPhase ultima = pasos[pasos.length - 1].phase();
        when(provider.track(eq(GUIA), any(), eq(PAIS)))
                .thenReturn(new TrackingSnapshot(OrderStatus.SHIPPED, List.of(pasos), false, ultima, List.of()));
    }

    private void doblarTimelineConMemoria() {
        when(trackingRepository.save(any())).thenAnswer(invocacion -> {
            OrderTrackingEventEntity evento = invocacion.getArgument(0);
            timeline.add(evento);
            return evento;
        });
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId()))
                .thenAnswer(invocacion -> List.copyOf(timeline));
        when(trackingRepository.findByShipmentIdOrderByOccurredAtAsc(bulto.getId())).thenAnswer(
                invocacion -> timeline.stream().filter(e -> bulto.getId().equals(e.getShipmentId())).toList());
    }
}
