package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cron que DETECTA los pedidos de consolidación/reempaquetado listos (todos sus bultos con seguimiento
 * nacional y el pedido con su YT) y los deja PENDIENTES en el panel. NUNCA envía nada al almacén: el
 * envío es un botón del administrador.
 *
 * <p>El interruptor es {@code nexadrop.yunfulfillment.enabled}, que mira el propio servicio: apagado, la
 * pasada no hace nada ni llama a nadie.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackOrderRegistrationScheduler {

    private final YunfulfillmentPackOrderService service;

    /*-
     * Solo escribe en nuestra base y LEE del almacén. El índice único por pedido ya impide duplicados entre
     * réplicas; el cerrojo evita además que las seis hagan la misma pasada de consultas.
     */
    @Scheduled(fixedDelayString = "${nexadrop.yunfulfillment.sync-interval-ms:300000}", initialDelayString = "${nexadrop.yunfulfillment.sync-initial-delay-ms:60000}")
    @SchedulerLock(name = "registrar-pedidos-yunfulfillment", lockAtMostFor = "PT10M", lockAtLeastFor = "PT10S")
    public void run() {
        try {
            service.runPending();
        } catch (RuntimeException e) {
            log.error("Yunfulfillment: la pasada de registro falló", e);
        }
    }
}
