package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Seguimiento <b>semiautomático</b> del envío con el transportista activo. Periódicamente:
 * <ol>
 *   <li>crea el envío para los pedidos despachados (FORWARDED) que aún no tienen tracking,</li>
 *   <li>sondea el tracking y, según el estado del transportista, avanza el pedido
 *       FORWARDED→SHIPPED→DELIVERED <b>a través de las transiciones del use case</b> (para que se
 *       disparen los emails «en camino»/«entregado» y los webhooks).</li>
 * </ol>
 * El admin puede forzar la sincronización de un pedido o cambiar el estado a mano en cualquier momento.
 *
 * <p><b>Son dos interruptores, no uno</b> (10-dic-2026). {@code FULFILLMENT_SYNC_ENABLED} decide si se
 * CREAN guías solas —lo caro: cada guía es real y se cobra— y {@code FULFILLMENT_TRACK_ENABLED} si se
 * SIGUEN las que ya existen —lo inofensivo: solo se lee del transportista—. Antes eran el mismo: PRE lo
 * tenía apagado desde agosto para no emitir guías reales, y con eso dejó de seguir también la del primer
 * envío real, que iba en tránsito con cuatro eventos mientras la ficha seguía en «Envío registrado».
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FulfillmentSyncScheduler {

    private final FulfillmentService fulfillmentService;
    private final OrderUseCase orderUseCase;

    /** Crear solas las guías de los pedidos despachados. Cada guía es real y se cobra. */
    @Value("${nexadrop.fulfillment.sync-enabled:true}")
    private boolean createWaybills;

    /** Seguir las guías que ya existen: solo lee del transportista y avanza el pedido. */
    @Value("${nexadrop.fulfillment.track-enabled:true}")
    private boolean trackWaybills;

    /** Una línea al arrancar con lo que está encendido: apagado no deja otro rastro. */
    @EventListener(ApplicationReadyEvent.class)
    public void announceEnabledFeatures() {
        log.info("Envíos: crear guías solas: {} · seguir guías: {}", createWaybills ? "sí" : "no",
                trackWaybills ? "sí" : "no");
    }

    @Scheduled(fixedDelayString = "${nexadrop.fulfillment.sync-interval-ms:60000}")
    /*-
     * CREA GUÍAS con el transportista y avanza el estado del pedido, lo que dispara los correos «en
     * camino»/«entregado» y los webhooks. Dos réplicas a la vez son dos guías y dos correos para el
     * mismo pedido.
     */
    @SchedulerLock(name = "sincronizar-envios", lockAtMostFor = "PT5M", lockAtLeastFor = "PT5S")
    public void run() {
        if (!createWaybills && !trackWaybills) {
            return;
        }
        try {
            fulfillmentService.reviewJointShipments();
        } catch (RuntimeException e) {
            // Una unión que no se puede revisar no puede dejar sin guía ni seguimiento a los demás pedidos.
            log.warn("No se pudieron revisar los pedidos juntados: {}", e.getMessage());
        }
        for (UUID id : fulfillmentService.activeOrderIds()) {
            try {
                if (createWaybills) {
                    fulfillmentService.createShipment(id); // no-op si ya tiene envío o no está despachado
                }
                if (trackWaybills) {
                    advanceFromCarrier(id, false);
                }
            } catch (RuntimeException e) {
                log.warn("Fulfillment sync falló para pedido {}: {}", id, e.getMessage());
            }
        }
    }

    /**
     * Sincroniza un pedido por id: crea el envío si falta, sondea eventos y avanza el estado
     * semiautomáticamente vía las transiciones del use case (para disparar emails/webhooks). Cada paso se
     * hace en su propia transacción (el use case re-busca el pedido), evitando colecciones desligadas.
     */
    public void syncOrderById(UUID orderId) {
        syncOrderById(orderId, false);
    }

    /**
     * Lo mismo, y con {@code sinFreno} un administrador salta el freno de ritmo del transportista: el
     * botón «sincronizar» no puede contestar «sin novedad» por una consulta de hace dos minutos.
     */
    public void syncOrderById(UUID orderId, boolean unthrottled) {
        fulfillmentService.createShipment(orderId); // no-op si ya tiene envío o no está despachado
        advanceFromCarrier(orderId, unthrottled);
    }

    /**
     * Sondea la guía que ya existe y avanza el pedido por las transiciones del use case. No crea nada:
     * un pedido sin guía devuelve su estado tal cual y no se mueve.
     */
    private void advanceFromCarrier(UUID orderId, boolean unthrottled) {
        FulfillmentService.TrackingProgress p = unthrottled
                ? fulfillmentService.pollEvents(orderId, true)
                : fulfillmentService.pollEvents(orderId);
        OrderStatus cur = p.current();
        OrderStatus target = p.target();
        try {
            if (cur == OrderStatus.FORWARDED && (target == OrderStatus.SHIPPED || target == OrderStatus.DELIVERED)) {
                orderUseCase.shipOrder(orderId);
                cur = OrderStatus.SHIPPED;
            }
            if (cur == OrderStatus.SHIPPED && target == OrderStatus.DELIVERED) {
                orderUseCase.deliverOrder(orderId);
            }
        } finally {
            // Los avisos de fase de un pedido que acaba de salir van DESPUÉS del «va en camino» que manda
            // shipOrder. Y salen aunque shipOrder falle: el bulto ya está en esa fase y no se volverían a decidir.
            if (!p.notices().isEmpty()) {
                fulfillmentService.notifyPending(orderId, p.notices());
            }
        }
    }
}
