package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ConflictException;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.api.mapper.TrackingViewMapper;
import com.nexaplatform.dropshipping.application.notifications.NotificationsPublisher;
import com.nexaplatform.dropshipping.application.service.FulfillmentService;
import com.nexaplatform.dropshipping.application.service.FulfillmentService.TrackingView;
import com.nexaplatform.dropshipping.application.service.OpsAlertService;
import com.nexaplatform.dropshipping.application.service.OrderEmailService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService;
import com.nexaplatform.dropshipping.application.service.ShipmentPhaseNotifier;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.nexaplatform.dropshipping.config.FulfillmentTestUtil.unSoloTransportista;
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
class FulfillmentFasesYGuiasTest {

    private OrderRepository orderRepository;
    private OrderShipmentRepository shipmentRepository;
    private OrderTrackingEventRepository trackingRepository;
    private TrackingViewMapper mapper;
    private FulfillmentProvider provider;
    private FulfillmentService service;
    private Order order;
    private OrderShipmentEntity bulto;

    @BeforeEach
    void preparar() {
        orderRepository = mock(OrderRepository.class);
        shipmentRepository = mock(OrderShipmentRepository.class);
        trackingRepository = mock(OrderTrackingEventRepository.class);
        mapper = mock(TrackingViewMapper.class);
        provider = mock(FulfillmentProvider.class);
        SupplierPurchaseService compras = mock(SupplierPurchaseService.class);
        service = new FulfillmentService(orderRepository, trackingRepository, unSoloTransportista(provider),
                mock(UserRepository.class), mock(NotificationsPublisher.class), mock(OrderEmailService.class),
                new ObjectMapper(), mock(YunExpressEventCipher.class), mock(OpsAlertService.class),
                mock(NotificationUseCase.class), shipmentRepository, mock(OrderShipmentItemRepository.class), mapper,
                compras, mock(ShipmentPhaseNotifier.class), mock(ShipmentIncidentService.class));
        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-77");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingCountry("RS");
        order.setUserId(UUID.randomUUID());
        order.setTrackingNumber("TRK-1");
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        bulto = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(2).waybillNumber("WB").build();
        bulto.setId(UUID.randomUUID());
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(bulto));
        when(trackingRepository.findByOrderIdOrderByOccurredAtAsc(order.getId())).thenReturn(List.of());
        when(mapper.toEventViews(any())).thenReturn(List.of());
    }

    @Test
    void elSondeoDeEnviosActivosPreguntaPorEstadoYNoCargaTodosLosPedidos() {
        UUID id = UUID.randomUUID();
        when(orderRepository.findIdsByStatusIn(List.of(OrderStatus.FORWARDED, OrderStatus.SHIPPED)))
                .thenReturn(List.of(id));

        assertThat(service.activeOrderIds()).containsExactly(id);

        verify(orderRepository, never()).findAll();
    }

    @Test
    void laVistaLlevaLaFaseDelBultoMenosAvanzadoElEnlaceYElImpuestoEnDestino() {
        bulto.setPhase("EN_ADUANA");
        when(provider.taxModeFor("RS")).thenReturn(TaxMode.DDU);
        when(provider.trackingUrl("TRK-1")).thenReturn("https://track.example/TRK-1");

        TrackingView vista = service.myTrackingView(order.getUserId(), order.getId());

        assertThat(vista.phase()).isEqualTo("EN_ADUANA");
        assertThat(vista.trackingUrl()).isEqualTo("https://track.example/TRK-1");
        assertThat(vista.taxesOnDelivery()).isTrue();
    }

    @Test
    void enDdpNoSeAvisaDeImpuestoEnDestinoYUnPedidoSinFasesLaDejaNula() {
        when(provider.taxModeFor("RS")).thenReturn(TaxMode.DDP);

        TrackingView vista = service.adminTrackingView(order.getId());

        assertThat(vista.taxesOnDelivery()).isFalse();
        assertThat(vista.phase()).isNull();
        assertThat(vista.trackingUrl()).isNull();
    }

    @Test
    void laEtiquetaSePideAlTransportistaYSeGuarda() {
        when(provider.etiquetaDelEnvio("NX-77-2")).thenReturn(Optional.of("https://label/x.pdf"));

        assertThat(service.shipmentLabel(order.getId(), 2)).isEqualTo("https://label/x.pdf");

        assertThat(bulto.getLabelUrl()).isEqualTo("https://label/x.pdf");
        verify(shipmentRepository).save(bulto);
    }

    @Test
    void siElTransportistaNoDaEtiquetaEsUn422YNoUnSilencio() {
        when(provider.etiquetaDelEnvio(anyString())).thenReturn(Optional.empty());
        when(provider.nombre()).thenReturn("YUNEXPRESS");

        assertThatThrownBy(() -> service.shipmentLabel(order.getId(), 2)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("YUNEXPRESS");
        verify(shipmentRepository, never()).save(any());
    }

    @Test
    void unBultoQueNoExisteEsUn404() {
        assertThatThrownBy(() -> service.shipmentLabel(order.getId(), 9)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.cancelShipmentGuide(order.getId(), 9)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void anularLaGuiaLlamaAlTransportistaConSuReferenciaYLimpiaLaEtiqueta() {
        bulto.setLabelUrl("https://label/x.pdf");
        when(provider.anulaElEnvio(eq("NX-77-2"), anyString())).thenReturn(true);

        service.cancelShipmentGuide(order.getId(), 2);

        assertThat(bulto.getLabelUrl()).isNull();
        verify(shipmentRepository).save(bulto);
    }

    /** Si salió del almacén, 4PX no la anula: es un 409 y el bulto queda como estaba. */
    @Test
    void siNoSePuedeAnularEsUn409YElBultoNoSeToca() {
        bulto.setLabelUrl("https://label/x.pdf");
        when(provider.anulaElEnvio(anyString(), anyString())).thenReturn(false);

        assertThatThrownBy(() -> service.cancelShipmentGuide(order.getId(), 2)).isInstanceOf(ConflictException.class);

        assertThat(bulto.getLabelUrl()).isEqualTo("https://label/x.pdf");
        verify(shipmentRepository, never()).save(any());
    }
}
