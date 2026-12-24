package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cada 20 minutos (configurable con {@code YUNFULFILLMENT_TRACK_CRON}) pregunta al almacén de Yunfulfillment
 * por el estado de las órdenes registradas que aún no han salido, y hace avanzar la llegada, el reempaquetado
 * y la salida. Yunfulfillment no tiene webhook: hay que consultar. Solo LEE del almacén.
 *
 * <p>Con el cliente apagado ({@code nexadrop.yunfulfillment.enabled=false}) la pasada no hace nada: lo
 * comprueba el propio servicio, igual que el cron de registro.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WarehouseTrackingScheduler {

    private final YunfulfillmentPackOrderService service;

    /*-
     * Marcar una llegada o una salida avisa al comprador y fuerza la guía del transportista; seis réplicas a
     * la vez harían seis consultas por orden. El cerrojo deja pasar a una. lockAtLeastFor evita que una réplica
     * con el reloj adelantado repita la pasada a los pocos segundos.
     */
    @Scheduled(cron = "${nexadrop.yunfulfillment.track-cron:0 */20 * * * *}")
    @SchedulerLock(name = "seguir-ordenes-del-almacen", lockAtMostFor = "PT15M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            int consultadas = service.trackOrders();
            if (consultadas > 0) {
                log.info("Yunfulfillment: seguimiento de {} orden(es) del almacén", consultadas);
            }
        } catch (RuntimeException e) {
            log.error("Yunfulfillment: la pasada de seguimiento del almacén falló", e);
        }
    }
}
