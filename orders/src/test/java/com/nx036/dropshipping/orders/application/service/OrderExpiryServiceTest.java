package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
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
class OrderExpiryServiceTest {

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final OrderUseCase orderUseCase = mock(OrderUseCase.class);
    private final OrderExpiryService service = new OrderExpiryService(orderRepository, orderUseCase);

    @Test
    void onlyFetchesUnpaidOrdersCreatedBeforeThe24HourDeadline() {
        Instant before = Instant.now();
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt())).thenReturn(List.of());

        service.expireUnpaid();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<OrderStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Instant> limit = ArgumentCaptor.forClass(Instant.class);
        verify(orderRepository).findIdsByStatusInAndCreatedAtBefore(statuses.capture(), limit.capture(),
                eq(OrderExpiryService.MAX_PER_PASS));
        // Solo PENDING y AWAITING_PAYMENT: tocar un PAID cancelaría un pedido cobrado.
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(OrderStatus.PENDING, OrderStatus.AWAITING_PAYMENT);
        assertThat(limit.getValue()).isBetween(before.minus(Duration.ofHours(24)).minusSeconds(1),
                Instant.now().minus(Duration.ofHours(24)).plusSeconds(1));
    }

    @Test
    void cancelsEachCandidateAsExpiredAndCountsOnlyCancelled() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID usdtInProgress = UUID.randomUUID();
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt()))
                .thenReturn(List.of(a, usdtInProgress, b));
        when(orderUseCase.cancelWithoutCharge(a, "Caducado sin pago")).thenReturn(true);
        when(orderUseCase.cancelWithoutCharge(b, "Caducado sin pago")).thenReturn(true);
        when(orderUseCase.cancelWithoutCharge(usdtInProgress, "Caducado sin pago")).thenReturn(false); // lo rehúsa

        assertThat(service.expireUnpaid()).isEqualTo(2);
    }

    @Test
    void aFailingOrderDoesNotStopTheBatch() {
        // Cada pedido va en su transacción y el fallo de uno (pasarela, base) no puede dejar sin caducar a
        // los demás: el atasco se repetiría en cada pasada y los pedidos viejos no caducarían nunca.
        UUID bad = UUID.randomUUID();
        UUID goodCode = UUID.randomUUID();
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt()))
                .thenReturn(List.of(bad, goodCode));
        when(orderUseCase.cancelWithoutCharge(eq(bad), any())).thenThrow(new IllegalStateException("boom"));
        when(orderUseCase.cancelWithoutCharge(eq(goodCode), any())).thenReturn(true);

        assertThat(service.expireUnpaid()).isEqualTo(1);

        verify(orderUseCase).cancelWithoutCharge(eq(goodCode), any());
    }

    @Test
    void withoutCandidatesCancelsNothing() {
        when(orderRepository.findIdsByStatusInAndCreatedAtBefore(any(), any(), anyInt())).thenReturn(List.of());

        assertThat(service.expireUnpaid()).isZero();

        verify(orderUseCase, never()).cancelWithoutCharge(any(), any());
    }
}
