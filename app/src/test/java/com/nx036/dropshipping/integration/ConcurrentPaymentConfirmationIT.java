package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * El webhook de Stripe y la pantalla de vuelta confirman el MISMO pago casi a la vez.
 *
 * <p>Qué se rompía en producción (PRO, 18-dic-2026, 14,32 € cobrados de verdad): las dos confirmaciones
 * leían el pago sin bloqueo, las dos lo veían pendiente, y la segunda repetía todo el asiento —compra al
 * proveedor, correo— hasta chocar con la restricción única de {@code supplier_purchase}. La
 * excepción dejaba su transacción en rollback-only y el comprador veía «No pudimos confirmar el pago»
 * con el dinero ya cobrado.
 *
 * <p>Para ensanchar la ventana igual que lo hacía el PDF de la factura (~5 s), la generación del correo
 * se demora; en el código ya corregido el correo sale tras el commit, así que ese retraso ya no sostiene
 * ningún cerrojo y la prueba termina igual de rápido.
 */
@Tag("orders")
class ConcurrentPaymentConfirmationIT extends OrderLifecycleSupport {

    @Autowired
    private PaymentUseCase paymentUseCase;

    @MockitoSpyBean
    private OrderEmailService orderEmailService;

    @Test
    @DisplayName("webhook y vuelta a la vez: un solo asiento (compra al proveedor, correo) y ninguna falla")
    void twoSimultaneousConfirmationsPostOnce() throws Exception {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = unpaidOrder(compradorId, productId, 2);
        // El pago externo (tarjeta, pasarela simulada) que el comprador abre al elegir pagar el pedido.
        UUID payoutId = paymentUseCase
                .initiateOrderPayment(orderId, compradorId, PaymentMethod.CARD, UUID.randomUUID().toString()).getId();

        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(inv -> {
            inside.countDown();
            release.await(1500, TimeUnit.MILLISECONDS); // el PDF tardaba segundos
            return inv.callRealMethod();
        }).when(orderEmailService).paymentConfirmed(any(), anyString(), any(), any(), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> webhook = pool.submit(() -> paymentUseCase.confirmSucceeded(payoutId,
                    Map.of("stripe_payment_intent", "pi_test_concurrente")));
            assertThat(inside.await(10, TimeUnit.SECONDS)).as("el webhook llegó a enviar el correo").isTrue();
            Future<?> round = pool.submit(() -> paymentUseCase.confirmOrderPayment(compradorId, orderId, payoutId));

            webhook.get(30, TimeUnit.SECONDS);
            release.countDown();
            // Si la vuelta falla, esto lanza ExecutionException: es lo que veía el comprador.
            round.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }

        assertThat(statusOf(orderId)).isEqualTo("PAID");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM payment WHERE id = ?", String.class, payoutId))
                .isEqualTo("SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM supplier_purchase WHERE order_id = ?",
                Integer.class, orderId)).as("una sola compra al proveedor").isEqualTo(1);
        verify(orderEmailService, times(1)).paymentConfirmed(any(), anyString(), any(), any(), any());
    }
}
