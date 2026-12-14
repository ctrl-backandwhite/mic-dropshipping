package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.FulfillmentService;
import com.nexaplatform.dropshipping.application.service.FulfillmentService.AvisoPendiente;
import com.nexaplatform.dropshipping.application.service.FulfillmentService.TrackingProgress;
import com.nexaplatform.dropshipping.application.usecase.OrderUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Crear guías y seguirlas son dos cosas, y apagar la primera no puede apagar la segunda.
 *
 * <p>Lo que pasó (10-dic-2026): PRE tiene {@code FULFILLMENT_SYNC_ENABLED=false} desde agosto para no
 * emitir guías reales solas. Esa bandera apagaba el programador ENTERO, y con él el sondeo de las guías
 * que ya existían: la guía del primer envío real iba en tránsito en YunExpress con cuatro eventos y la
 * ficha del pedido seguía en «Envío registrado», sin que el registro dijera nada.
 */
@ExtendWith(MockitoExtension.class)
class SeguirGuiasSinCrearlasTest {

    private static final UUID PEDIDO = UUID.fromString("e0123331-315f-45ff-82b0-0582c082e842");
    private static final UUID OTRO = UUID.fromString("8abcb80d-ed3e-43b6-9438-28252624a343");

    @Mock
    FulfillmentService fulfillmentService;
    @Mock
    OrderUseCase orderUseCase;

    FulfillmentSyncScheduler programador;

    @BeforeEach
    void monta() {
        programador = new FulfillmentSyncScheduler(fulfillmentService, orderUseCase);
    }

    private void banderas(boolean crearGuias, boolean seguirGuias) {
        ReflectionTestUtils.setField(programador, "crearGuias", crearGuias);
        ReflectionTestUtils.setField(programador, "seguirGuias", seguirGuias);
    }

    @Test
    void conLaCreacionApagadaLasGuiasQueYaExistenSeSiguenYAvanzan() {
        banderas(false, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO));
        when(fulfillmentService.pollEvents(PEDIDO))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.SHIPPED));

        programador.run();

        verify(fulfillmentService).pollEvents(PEDIDO);
        verify(orderUseCase).shipOrder(PEDIDO);
        verify(fulfillmentService, never()).createShipment(any());
    }

    /**
     * El primer sondeo de un pedido puede traer de golpe la salida y la aduana. El aviso de aduana salía en el
     * sondeo y el «va en camino» después, en {@code shipOrder}: el comprador leía «está en la aduana» antes que
     * «ha salido».
     */
    @Test
    void losAvisosDeFaseDeUnPedidoQueAcabaDeSalirVanDespuesDelVaEnCamino() {
        banderas(false, true);
        List<AvisoPendiente> avisos = List
                .of(new AvisoPendiente(UUID.randomUUID(), ShipmentPhase.EN_ADUANA, 1, false, false));
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO));
        when(fulfillmentService.pollEvents(PEDIDO))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.SHIPPED, avisos));

        programador.run();

        InOrder orden = inOrder(orderUseCase, fulfillmentService);
        orden.verify(orderUseCase).shipOrder(PEDIDO);
        orden.verify(fulfillmentService).avisaPendientes(PEDIDO, avisos);
    }

    @Test
    void sinAvisosPendientesNoSeLlamaANada() {
        banderas(false, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO));
        when(fulfillmentService.pollEvents(PEDIDO))
                .thenReturn(new TrackingProgress(OrderStatus.SHIPPED, OrderStatus.SHIPPED));

        programador.run();

        verify(fulfillmentService, never()).avisaPendientes(any(), any());
    }

    @Test
    void conLaCreacionApagadaNoSeEmiteNingunaGuia() {
        banderas(false, true);
        // Un pedido despachado sin guía: el sondeo no tiene nada que leer y devuelve su estado tal cual.
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO));
        when(fulfillmentService.pollEvents(PEDIDO))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.FORWARDED));

        programador.run();

        verify(fulfillmentService, never()).createShipment(any());
        verify(orderUseCase, never()).shipOrder(any());
    }

    @Test
    void conTodoEncendidoSeCreaYSeSigueComoSiempre() {
        banderas(true, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO));
        when(fulfillmentService.pollEvents(PEDIDO))
                .thenReturn(new TrackingProgress(OrderStatus.SHIPPED, OrderStatus.DELIVERED));

        programador.run();

        verify(fulfillmentService).createShipment(PEDIDO);
        verify(orderUseCase).deliverOrder(PEDIDO);
    }

    @Test
    void conElSeguimientoApagadoSeCreanLasGuiasPeroNoSeSondean() {
        banderas(true, false);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO));

        programador.run();

        verify(fulfillmentService).createShipment(PEDIDO);
        verify(fulfillmentService, never()).pollEvents(any());
        verifyNoInteractions(orderUseCase);
    }

    @Test
    void conLasDosApagadasNoSeHaceNada() {
        banderas(false, false);

        programador.run();

        verifyNoInteractions(fulfillmentService, orderUseCase);
    }

    @Test
    void unPedidoQueFallaNoCortaElSeguimientoDelResto() {
        banderas(false, true);
        when(fulfillmentService.activeOrderIds()).thenReturn(List.of(PEDIDO, OTRO));
        when(fulfillmentService.pollEvents(PEDIDO)).thenThrow(new IllegalStateException("YunExpress caído"));
        when(fulfillmentService.pollEvents(OTRO))
                .thenReturn(new TrackingProgress(OrderStatus.FORWARDED, OrderStatus.SHIPPED));

        programador.run();

        verify(orderUseCase).shipOrder(OTRO);
    }
}
