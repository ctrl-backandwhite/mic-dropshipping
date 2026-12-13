package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.GuiasDelPedido;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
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
class GuiasDelPedidoTest {

    private static final UUID ORDER_ID = UUID.randomUUID();

    @Mock
    OrderShipmentRepository shipmentRepository;
    @InjectMocks
    GuiasDelPedido guias;

    private static OrderShipmentEntity bulto(int n, String guia) {
        return OrderShipmentEntity.builder().orderId(ORDER_ID).sequenceNo(n).trackingNumber(guia).build();
    }

    @Test
    void devuelveLasGuiasDeLosBultosEnElOrdenDeLosBultos() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID))
                .thenReturn(List.of(bulto(1, "YT1"), bulto(2, "YT2"), bulto(3, "YT3")));
        Order pedido = Order.builder().id(ORDER_ID).trackingNumber("YT1").build();

        assertThat(guias.de(pedido)).containsExactly("YT1", "YT2", "YT3");
    }

    @Test
    void sinBultosGuardadosSeUsaLaGuiaDelPedido() {
        // Pedidos anteriores al reparto en bultos: solo tienen la guía en el propio pedido.
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of());

        assertThat(guias.de(ORDER_ID, "YT9")).containsExactly("YT9");
    }

    @Test
    void unBultoSinGuiaSeSaltaYSiNingunoLaTieneVaLaDelPedido() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID))
                .thenReturn(List.of(bulto(1, null), bulto(2, " ")));

        assertThat(guias.de(ORDER_ID, "YT9")).containsExactly("YT9");
    }

    @Test
    void sinNingunaGuiaDevuelveUnaListaVacia() {
        when(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(ORDER_ID)).thenReturn(List.of());

        assertThat(guias.de(ORDER_ID, " ")).isEmpty();
        assertThat(guias.de(ORDER_ID, null)).isEmpty();
        assertThat(guias.de(null, null)).isEmpty();
    }
}
