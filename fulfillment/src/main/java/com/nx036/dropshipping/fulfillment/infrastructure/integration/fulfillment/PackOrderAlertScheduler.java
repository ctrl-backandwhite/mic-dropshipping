package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.application.service.PackOrderAlertService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Una vez al día (09:00 de Madrid, configurable con {@code YUNFULFILLMENT_ALERT_CRON}) avisa por correo a
 * los administradores de lo que el almacén tiene pendiente o en riesgo. NUNCA envía nada al almacén.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackOrderAlertScheduler {

    private final PackOrderAlertService alerts;

    /*-
     * Con varias réplicas, sin cerrojo cada administrador recibiría el resumen varias veces. El
     * lockAtLeastFor evita además que una réplica con el reloj adelantado lo repita el mismo día.
     */
    @Scheduled(cron = "${nexadrop.yunfulfillment.alert-cron:0 0 9 * * *}", zone = "Europe/Madrid")
    @SchedulerLock(name = "aviso-almacen-yunfulfillment", lockAtMostFor = "PT30M", lockAtLeastFor = "PT10M")
    public void run() {
        try {
            alerts.sendDailySummary();
        } catch (RuntimeException e) {
            log.error("Yunfulfillment: el aviso diario falló", e);
        }
    }
}
