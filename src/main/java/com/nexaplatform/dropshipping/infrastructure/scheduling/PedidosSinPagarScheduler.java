package com.nexaplatform.dropshipping.infrastructure.scheduling;

import com.nexaplatform.dropshipping.application.service.CaducidadDePedidosService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cada 15 minutos (configurable con {@code ORDERS_UNPAID_EXPIRY_CRON}) cancela los pedidos que llevan más de
 * 24 h ({@code ORDERS_UNPAID_EXPIRY}) sin pagarse. Delega en {@link CaducidadDePedidosService}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PedidosSinPagarScheduler {

    private final CaducidadDePedidosService service;

    /*-
     * Cancelar anula el cobro en la pasarela y libera el cupón; seis réplicas a la vez repetirían las
     * llamadas a Stripe sobre los mismos pedidos. El cerrojo deja pasar a una. lockAtLeastFor evita que una
     * réplica con el reloj adelantado repita la pasada a los pocos segundos.
     */
    @Scheduled(cron = "${nexadrop.orders.unpaid-expiry-cron:0 */15 * * * *}")
    @SchedulerLock(name = "caducar-pedidos-sin-pagar", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            service.caducarSinPagar();
        } catch (RuntimeException e) {
            log.error("Caducidad de pedidos sin pagar: la pasada falló", e);
        }
    }
}
