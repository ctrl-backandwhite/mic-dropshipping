package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.ErrorMessages;
import com.nexaplatform.dropshipping.application.usecase.OrderUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Cierra los pedidos que llevan demasiado tiempo esperando un pago que no llegó.
 *
 * <p>Qué se rompía (PRO, 18-dic-2026): nada caducaba un pedido sin pagar. Quien iba a PayPal y volvía sin
 * terminar dejaba un PENDING para siempre, y el mismo comprador acumuló cuatro pedidos de la misma cesta.
 * Con el pedido abierto, además, el enlace de pago de la pasarela seguía vivo: se podía pagar días después.
 *
 * <p>Cada pedido se cancela en SU propia transacción (la que abre {@code OrderUseCase.cancelaSinCobro}):
 * un pedido que falla —o cuya pasarela no responde— no deshace los demás del lote. Esta clase no es
 * transaccional a propósito: si lo fuera, todo el lote compartiría una y un solo fallo lo revertiría.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CaducidadDePedidosService {

    /** Motivo que queda en las notas del pedido. */
    static final String MOTIVO = "Caducado sin pago";

    /**
     * Pedidos como máximo por pasada. Acota el trabajo de un tick: si hay más atrasados, el resto cae en la
     * siguiente pasada (cada 15 min), empezando por los más antiguos.
     */
    static final int MAX_POR_PASADA = 200;

    private static final List<OrderStatus> SIN_PAGAR = List.of(OrderStatus.PENDING, OrderStatus.AWAITING_PAYMENT);

    private final OrderRepository orderRepository;
    private final OrderUseCase orderUseCase;

    /** Cuánto espera un pedido sin pagar antes de caducar (24 h por defecto). */
    @Value("${nexadrop.orders.unpaid-expiry:PT24H}")
    private Duration unpaidExpiry = Duration.ofHours(24);

    /**
     * Cancela los pedidos sin pagar con más de {@code unpaid-expiry} de antigüedad.
     *
     * @return cuántos se cancelaron en esta pasada
     */
    public int caducarSinPagar() {
        Instant limite = Instant.now().minus(unpaidExpiry);
        List<UUID> candidatos = orderRepository.findIdsByStatusInAndCreatedAtBefore(SIN_PAGAR, limite, MAX_POR_PASADA);
        int cancelados = 0;
        for (UUID id : candidatos) {
            try {
                if (orderUseCase.cancelaSinCobro(id, MOTIVO)) {
                    cancelados++;
                }
            } catch (RuntimeException e) {
                log.warn("Caducidad: el pedido {} no se pudo cancelar, se sigue con el resto: {}", id,
                        ErrorMessages.humanize(e), e);
            }
        }
        if (cancelados > 0) {
            log.info("Caducidad: {} pedido(s) sin pagar cancelados (más de {})", cancelados, unpaidExpiry);
        }
        return cancelados;
    }
}
