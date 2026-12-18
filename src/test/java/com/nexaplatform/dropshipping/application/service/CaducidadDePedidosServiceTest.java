package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.OrderUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La caducidad de pedidos sin pagar.
 *
 * <p>Qué se rompía (PRO, 18-dic-2026): nada caducaba un pedido sin pagar; los intentos abandonados se
 * quedaban PENDING para siempre. La decisión de QUÉ pedidos caducan (solo sin pagar, solo los de más de
 * 24 h, nunca los de cripto en curso) vive en la consulta y en {@code cancelaSinCobro}; aquí se fija que el
 * servicio pide el corte correcto y que un pedido que falla no corta el lote.
 */
class CaducidadDePedidosServiceTest {

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final OrderUseCase orderUseCase = mock(OrderUseCase.class);
    private final CaducidadDePedidosService service = new CaducidadDePedidosService(orderRepository, orderUseCase);

    @Test
    void soloPideLosPedidosSinPagarCreadosAntesDelPlazoDe24Horas() {
        Instant antes = Instant.now();
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt())).thenReturn(List.of());

        service.caducarSinPagar();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<OrderStatus>> estados = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Instant> limite = ArgumentCaptor.forClass(Instant.class);
        verify(orderRepository).findIdsByStatusInAndCreatedAtBefore(estados.capture(), limite.capture(),
                eq(CaducidadDePedidosService.MAX_POR_PASADA));
        // Solo PENDING y AWAITING_PAYMENT: tocar un PAID cancelaría un pedido cobrado.
        assertThat(estados.getValue()).containsExactlyInAnyOrder(OrderStatus.PENDING, OrderStatus.AWAITING_PAYMENT);
        assertThat(limite.getValue()).isBetween(antes.minus(Duration.ofHours(24)).minusSeconds(1),
                Instant.now().minus(Duration.ofHours(24)).plusSeconds(1));
    }

    @Test
    void cancelaCadaCandidatoConElMotivoDeCaducidadYCuentaSoloLosCancelados() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID usdtEnCurso = UUID.randomUUID();
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt()))
                .thenReturn(List.of(a, usdtEnCurso, b));
        when(orderUseCase.cancelaSinCobro(a, "Caducado sin pago")).thenReturn(true);
        when(orderUseCase.cancelaSinCobro(b, "Caducado sin pago")).thenReturn(true);
        when(orderUseCase.cancelaSinCobro(usdtEnCurso, "Caducado sin pago")).thenReturn(false); // lo rehúsa

        assertThat(service.caducarSinPagar()).isEqualTo(2);
    }

    @Test
    void unPedidoQueFallaNoCortaElLote() {
        // Cada pedido va en su transacción y el fallo de uno (pasarela, base) no puede dejar sin caducar a
        // los demás: el atasco se repetiría en cada pasada y los pedidos viejos no caducarían nunca.
        UUID malo = UUID.randomUUID();
        UUID bueno = UUID.randomUUID();
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt()))
                .thenReturn(List.of(malo, bueno));
        when(orderUseCase.cancelaSinCobro(eq(malo), any())).thenThrow(new IllegalStateException("boom"));
        when(orderUseCase.cancelaSinCobro(eq(bueno), any())).thenReturn(true);

        assertThat(service.caducarSinPagar()).isEqualTo(1);

        verify(orderUseCase).cancelaSinCobro(eq(bueno), any());
    }

    @Test
    void sinCandidatosNoCancelaNada() {
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt())).thenReturn(List.of());

        assertThat(service.caducarSinPagar()).isZero();

        verify(orderUseCase, never()).cancelaSinCobro(any(), any());
    }
}
