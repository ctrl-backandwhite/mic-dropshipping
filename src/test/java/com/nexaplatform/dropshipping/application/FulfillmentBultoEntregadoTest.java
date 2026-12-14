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
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.nexaplatform.dropshipping.config.FulfillmentTestUtil.unSoloTransportista;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Con los bultos de 2 kg un pedido llega en varios paquetes, días aparte. El «entregado» del pedido solo sale
 * con el último; sin un aviso por paquete, quien recibe uno de tres cree que falta el resto y escribe.
 *
 * <p><b>Lo que pasaba hasta el 14-dic-2026:</b> el aviso existía, pero se publicaba sin título y el despachador
 * de correo lo descartaba. No le llegaba a nadie.
 */
class FulfillmentBultoEntregadoTest {

    private static final String PAIS = "ES";

    private FulfillmentProvider provider;
    private ShipmentPhaseNotifier notifier;
    private FulfillmentService service;
    private Order order;
    private OrderShipmentEntity primero;
    private OrderShipmentEntity segundo;

    @BeforeEach
    void prepararEscenario() {
        OrderRepository orderRepository = mock(OrderRepository.class);
        OrderTrackingEventRepository trackingRepository = mock(OrderTrackingEventRepository.class);
        OrderShipmentRepository shipmentRepository = mock(OrderShipmentRepository.class);
        provider = mock(FulfillmentProvider.class);
        notifier = mock(ShipmentPhaseNotifier.class);
        SupplierPurchaseService compras = mock(SupplierPurchaseService.class);
        lenient().when(compras.readyForInternationalShipment(any())).thenReturn(true);

        service = new FulfillmentService(orderRepository, trackingRepository, unSoloTransportista(provider),
                mock(UserRepository.class), mock(OrderEmailService.class), new ObjectMapper(),
                mock(YunExpressEventCipher.class), mock(OpsAlertService.class), shipmentRepository,
                mock(OrderShipmentItemRepository.class), mock(TrackingViewMapper.class), compras, notifier,
                mock(ShipmentIncidentService.class));

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-DOS-BULTOS");
        order.setStatus(OrderStatus.SHIPPED);
        order.setShippingCountry(PAIS);
        order.setUserId(UUID.randomUUID());
        order.setTrackingNumber("YT-1");
        order.setForwardedAt(Instant.parse("2026-12-01T08:00:00Z"));
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));

        primero = bulto(1, "WB-1");
        segundo = bulto(2, "WB-2");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId())).thenReturn(List.of(primero, segundo));
    }

    @Test
    void elPrimerPaqueteEntregadoAvisaConSuNumeroYElQueSigueEnCaminoNo() {
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO);

        service.pollEvents(order.getId());

        verify(notifier).avisaBultoEntregado(order, primero, 2);
        verify(notifier, never()).avisaBultoEntregado(any(), eq(segundo), anyInt());
    }

    @Test
    void unPaqueteQueYaEstabaEntregadoNoVuelveAAvisar() {
        primero.setStatus("DELIVERED");
        primero.setPhase("ENTREGADO");
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.SHIPPED, ShipmentPhase.EN_TRANSITO);

        service.pollEvents(order.getId());

        verify(notifier, never()).avisaBultoEntregado(any(), any(), anyInt());
    }

    /** Con el último ya sale «Tu pedido ha sido entregado»: «el resto sigue en camino» sería falso. */
    @Test
    void conElUltimoPaqueteSoloSaleElEntregadoDelPedido() {
        primero.setStatus("DELIVERED");
        primero.setPhase("ENTREGADO");
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);

        service.pollEvents(order.getId());

        verify(notifier, never()).avisaBultoEntregado(any(), any(), anyInt());
    }

    @Test
    void siLleganLosDosEnElMismoSondeoNoSaleNingunAvisoPorPaquete() {
        cuenta("WB-1", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);
        cuenta("WB-2", OrderStatus.DELIVERED, ShipmentPhase.ENTREGADO);

        service.pollEvents(order.getId());

        verify(notifier, never()).avisaBultoEntregado(any(), any(), anyInt());
    }

    private OrderShipmentEntity bulto(int n, String guia) {
        OrderShipmentEntity s = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(n).waybillNumber(guia)
                .trackingNumber("YT-" + n).status("SHIPPED").phase("EN_TRANSITO").build();
        s.setId(UUID.randomUUID());
        return s;
    }

    private void cuenta(String guia, OrderStatus estado, ShipmentPhase fase) {
        TrackingStep paso = new TrackingStep(estado, "hito", "Madrid, ES", Instant.parse("2026-12-10T09:00:00Z"), fase,
                "X");
        when(provider.track(eq(guia), any(), eq(PAIS)))
                .thenReturn(new TrackingSnapshot(estado, List.of(paso), false, fase, List.of()));
    }
}
