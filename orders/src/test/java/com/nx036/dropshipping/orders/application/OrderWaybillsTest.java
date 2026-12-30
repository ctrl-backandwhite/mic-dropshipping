package com.nx036.dropshipping.orders.application;

import com.nx036.dropshipping.orders.application.service.OrderWaybills;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderWaybillsTest {

    private static final UUID ORDER_ID = UUID.randomUUID();

    @Mock
    OrderShipmentRepository shipmentRepository;
    @InjectMocks
    OrderWaybills waybills;

    private static OrderShipmentEntity parcel(int n, String waybill) {
        return OrderShipmentEntity.builder().orderId(ORDER_ID).sequenceNo(n).trackingNumber(waybill).build();
    }

    @Test
    void returnsParcelWaybillsInParcelOrder() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID))
                .thenReturn(List.of(parcel(1, "YT1"), parcel(2, "YT2"), parcel(3, "YT3")));
        Order order = Order.builder().id(ORDER_ID).trackingNumber("YT1").build();

        assertThat(waybills.de(order)).containsExactly("YT1", "YT2", "YT3");
    }

    @Test
    void withoutStoredParcelsTheOrderWaybillIsUsed() {
        // Pedidos anteriores al reparto en bultos: solo tienen la guía en el propio pedido.
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of());

        assertThat(waybills.de(ORDER_ID, "YT9")).containsExactly("YT9");
    }

    @Test
    void parcelsWithoutWaybillAreSkippedAndIfNoneHasOneTheOrdersIsUsed() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID))
                .thenReturn(List.of(parcel(1, null), parcel(2, " ")));

        assertThat(waybills.de(ORDER_ID, "YT9")).containsExactly("YT9");
    }

    @Test
    void noWaybillReturnsAnEmptyList() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of());

        assertThat(waybills.de(ORDER_ID, " ")).isEmpty();
        assertThat(waybills.de(ORDER_ID, null)).isEmpty();
        assertThat(waybills.de(null, null)).isEmpty();
    }

    /** El comprador recibe una sola guía: la que va más retrasada, para que no lea «entregado» antes de tiempo. */
    @Test
    void theBuyerGetsTheWaybillOfTheSlowestParcel() {
        OrderShipmentEntity delivered = parcel(1, "YT1");
        delivered.setPhase("ENTREGADO");
        OrderShipmentEntity moving = parcel(2, "YT2");
        moving.setPhase("EN_TRANSITO");
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of(delivered, moving));

        assertThat(waybills.forBuyer(Order.builder().id(ORDER_ID).trackingNumber("YT1").build())).isEqualTo("YT2");
    }

    @Test
    void withoutStoredParcelsTheBuyerGetsTheOrderWaybill() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of());

        assertThat(waybills.forBuyer(Order.builder().id(ORDER_ID).trackingNumber("YT1").build())).isEqualTo("YT1");
    }
}
