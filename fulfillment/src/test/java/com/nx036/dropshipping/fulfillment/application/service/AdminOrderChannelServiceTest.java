package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.fulfillment.application.service.AdminOrderChannelService.OrderChannel;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Lo que el panel necesita saber del canal de un pedido: quién lo lleva, por qué línea, qué bultos salieron
 * por qué canal, y si hoy podría salir.
 *
 * <p>Antes la ficha enseñaba el nombre O el código del canal, nunca los dos, no enseñaba el canal real de
 * cada bulto y la fila desaparecía justo cuando faltaba el canal: el único caso que había que ver.
 */
class AdminOrderChannelServiceTest {

    private final ShipmentChannel channel = mock(ShipmentChannel.class);
    private final OrderShipmentRepository parcels = mock(OrderShipmentRepository.class);
    private final com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository contents = mock(
            com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository.class);
    private final AdminOrderChannelService service = new AdminOrderChannelService(channel, parcels, contents);

    private static Order placeOrder(String carrier, String codeText, OrderStatus status, String tracking) {
        Order o = new Order();
        o.setId(UUID.randomUUID());
        o.setShippingCarrier(carrier);
        o.setShippingChannelCode(codeText);
        o.setStatus(status);
        o.setTrackingNumber(tracking);
        return o;
    }

    @BeforeEach
    void ordersAdmissibleByDefault() {
        when(channel.verifyOrder(any())).thenReturn(new ShipmentChannel.Verification(true, null, null));
        when(channel.lineType(any())).thenReturn(LineType.ROPA);
    }

    @Test
    @DisplayName("un pedido admisible lo dice, con el tipo de línea de su canal")
    void anAdmissibleOrder() {
        OrderChannel view = service.de(placeOrder("YUNEXPRESS", "FZZXR", OrderStatus.PAID, null));

        assertThat(view.admissible()).isTrue();
        assertThat(view.reason()).isNull();
        assertThat(view.lineType()).isEqualTo(LineType.ROPA);
    }

    @Test
    @DisplayName("un pedido sin canal NO es admisible y dice por qué: la fila se pinta, no desaparece")
    void anOrderWithoutChannel() {
        when(channel.verifyOrder(any())).thenReturn(
                new ShipmentChannel.Verification(false, InadmissibleChannelReason.SIN_CANAL, "no anota canal"));
        when(channel.lineType(any())).thenReturn(LineType.DESCONOCIDA);

        OrderChannel view = service.de(placeOrder("YUNEXPRESS", null, OrderStatus.PAID, null));

        assertThat(view.admissible()).isFalse();
        assertThat(view.reason()).isEqualTo(InadmissibleChannelReason.SIN_CANAL);
        assertThat(view.detail()).isEqualTo("no anota canal");
        assertThat(view.lineType()).isEqualTo(LineType.DESCONOCIDA);
    }

    @Test
    @DisplayName("cada bulto enseña el canal con el que realmente se emitió, y si coincide con el del pedido")
    void parcelsShowTheirChannel() {
        OrderShipmentEntity first = OrderShipmentEntity.builder().sequenceNo(1).carrier("Standard Shipping")
                .productCode("FZZXR").trackingNumber("T1").build();
        OrderShipmentEntity second = OrderShipmentEntity.builder().sequenceNo(2).carrier("Standard Shipping")
                .productCode("THPHR").trackingNumber("T2").build();
        Order o = placeOrder("YUNEXPRESS", "fzzxr", OrderStatus.SHIPPED, "T1");
        when(parcels.findByOrderIdOrderBySequenceNoAsc(o.getId())).thenReturn(List.of(first, second));

        var views = service.parcelsOf(o);

        assertThat(views).extracting(AdminOrderChannelService.OrderParcel::productCode).containsExactly("FZZXR",
                "THPHR");
        assertThat(views).extracting(AdminOrderChannelService.OrderParcel::matchesChannel)
                .as("el segundo salió por otro canal que el cobrado: hay que verlo").containsExactly(true, false);
    }

    @Test
    @DisplayName("un pedido sin bultos emitidos devuelve una lista vacía, no nulo")
    void withoutParcels() {
        Order o = placeOrder("YUNEXPRESS", "FZZXR", OrderStatus.PAID, null);
        when(parcels.findByOrderIdOrderBySequenceNoAsc(o.getId())).thenReturn(List.of());

        assertThat(service.parcelsOf(o)).isEmpty();
    }

    // ------------------------------------------------------------------ el filtro «canal con problema»

    @Test
    @DisplayName("un pedido vivo y sin guía con el canal no admisible cuenta como problema")
    void aLiveOrderWithoutWaybillWithProblem() {
        when(channel.verifyOrder(any()))
                .thenReturn(new ShipmentChannel.Verification(false, InadmissibleChannelReason.SIN_CANAL, "x"));

        assertThat(service.hasChannelProblem(placeOrder("YUNEXPRESS", null, OrderStatus.PAID, null))).isTrue();
        assertThat(service.hasChannelProblem(placeOrder(null, null, OrderStatus.FORWARDED, null))).isTrue();
    }

    @Test
    @DisplayName("un pedido admisible no es problema")
    void anAdmissibleOrderIsNotAProblem() {
        assertThat(service.hasChannelProblem(placeOrder("YUNEXPRESS", "FZZXR", OrderStatus.PAID, null))).isFalse();
    }

    @Test
    @DisplayName("lo cancelado, reembolsado o ya con guía emitida es historia, no un pedido por rescatar")
    void whatWillNoLongerBeIssuedDoesNotCount() {
        when(channel.verifyOrder(any()))
                .thenReturn(new ShipmentChannel.Verification(false, InadmissibleChannelReason.SIN_CANAL, "x"));

        assertThat(service.hasChannelProblem(placeOrder(null, null, OrderStatus.CANCELLED, null))).isFalse();
        assertThat(service.hasChannelProblem(placeOrder(null, null, OrderStatus.REFUNDED, null))).isFalse();
        assertThat(service.hasChannelProblem(placeOrder(null, null, OrderStatus.SHIPPED, "T1"))).isFalse();
        assertThat(service.hasChannelProblem(placeOrder(null, null, OrderStatus.DELIVERED, "T1"))).isFalse();
    }

    // ------------------------------------------------------------------ pedido dividido: el canal de la CLASE del bulto

    @Test
    @DisplayName("en un pedido dividido cada bulto se compara con el canal del grupo de SU clase, no con cualquiera")
    void eachParcelIsComparedWithItsClassGroup() {
        Order o = placeOrder("YUNEXPRESS", "THPHR", OrderStatus.SHIPPED, "T1");
        o.setShippingGroups(new java.util.ArrayList<>(List.of(
                new com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup(
                        com.nx036.dropshipping.shipping.domain.enums.ParcelClass.GENERAL, "YUNEXPRESS", "THPHR", "g",
                        600),
                new com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup(
                        com.nx036.dropshipping.shipping.domain.enums.ParcelClass.BATERIA, "YUNEXPRESS", "THZXR", "b",
                        990))));
        UUID idGeneral = UUID.randomUUID();
        UUID batteryId = UUID.randomUUID();
        OrderShipmentEntity bagsGroup = OrderShipmentEntity.builder().id(idGeneral).sequenceNo(1).productCode("THZXR")
                .build();
        OrderShipmentEntity watchesGroup = OrderShipmentEntity.builder().id(batteryId).sequenceNo(2)
                .productCode("THZXR").build();
        when(parcels.findByOrderIdOrderBySequenceNoAsc(o.getId())).thenReturn(List.of(bagsGroup, watchesGroup));
        UUID bagLine = UUID.randomUUID();
        UUID watchLine = UUID.randomUUID();
        when(contents.findByShipmentId(idGeneral)).thenReturn(
                List.of(com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity
                        .builder().orderItemId(bagLine).quantity(2).build()));
        when(contents.findByShipmentId(batteryId)).thenReturn(
                List.of(com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity
                        .builder().orderItemId(watchLine).quantity(2).build()));
        when(channel.classOfLines(any(), org.mockito.ArgumentMatchers.argThat(c -> c != null && c.contains(bagLine))))
                .thenReturn(com.nx036.dropshipping.shipping.domain.enums.ParcelClass.GENERAL);
        when(channel.classOfLines(any(), org.mockito.ArgumentMatchers.argThat(c -> c != null && c.contains(watchLine))))
                .thenReturn(com.nx036.dropshipping.shipping.domain.enums.ParcelClass.BATERIA);

        var views = service.parcelsOf(o);

        // El bulto de bolsos salió por THZXR (línea de batería): NO es la de su clase, aunque THZXR sea un canal del pedido.
        assertThat(views).extracting(AdminOrderChannelService.OrderParcel::matchesChannel).containsExactly(false, true);
    }
}
