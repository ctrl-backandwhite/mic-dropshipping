package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.ShipmentPhaseNoticeRepository;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.orders.application.port.OrderCompanions;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Avisa al comprador de que un bulto llegó a una fase del viaje: <b>un aviso por (bulto, fase)</b>, no uno
 * por hito del transportista. Tres canales con el mismo disparador y el mismo texto: correo, buzón de la
 * aplicación y —por el evento del buzón— push al teléfono.
 *
 * <p>La idempotencia está en la base ({@code shipment_phase_notice}, clave primaria
 * {@code (shipment_id, phase)}) y no en la memoria: hay dos réplicas y reinicios. La fase se RESERVA antes
 * de avisar, así que si un canal falla no se reintenta: es preferible perder un aviso a mandar dos.
 *
 * <p>Las fases {@code EN_ALMACEN}, {@code EN_TRANSITO} y {@code ENTREGADO} no pasan por aquí: las dos
 * últimas las avisa el cambio de estado del pedido (correo de «en camino» / «entregado» y
 * {@code ORDER_SHIPPED} / {@code ORDER_DELIVERED} del buzón) y no deben salir dos veces.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShipmentPhaseNotifier {

    private final ShipmentPhaseNoticeRepository notices;
    private final ShipmentIncidentService incidents;
    private final UserRepository userRepository;
    private final OrderEmailService orderEmailService;
    private final NotificationUseCase notificationUseCase;

    /** Con qué pedidos viaja uno. Sin ese servicio, cada pedido viaja solo. */
    private OrderCompanions companions = OrderCompanions.NONE;

    @Autowired(required = false)
    void setCompanions(OrderCompanions companions) {
        this.companions = companions;
    }

    /**
     * @return {@code true} si este bulto acaba de reservar el aviso de esa fase y se ha intentado enviarlo
     */
    @Transactional
    public boolean notifyBuyer(Order requested, OrderShipmentEntity shipment, ShipmentPhase phase, int totalParcels,
            boolean taxesOnDelivery) {
        Order order = named(requested);
        if (phase == null || !phase.notifiesBuyer() || order.getUserId() == null) {
            return false;
        }
        // Una incidencia de NUESTROS datos (marca ajena, partida incompleta) la ve el equipo, no el
        // comprador: «la aduana ha retenido tu pedido por infracción de marca» no es un aviso de envío.
        if (phase == ShipmentPhase.INCIDENCIA && !incidents.hasTransitIncident(shipment.getId())) {
            return false;
        }
        if (notices.reserve(shipment.getId(), phase.name()) == 0) {
            return false;
        }
        User user = userRepository.getById(order.getUserId());
        if (user == null) {
            return false;
        }
        String parcel = totalParcels > 1
                ? ShipmentPhaseMessage.parcel(shortLang(user.getLanguage()), shipment.getSequenceNo(), totalParcels)
                : null;
        try {
            orderEmailService.shipmentPhase(order, user.getEmail(), user.getLanguage(), phase,
                    shipment.getTrackingNumber(), parcel, taxesOnDelivery);
        } catch (RuntimeException e) {
            log.warn("No se pudo mandar el correo de {} del pedido {}: {}", phase, order.getOrderNumber(),
                    e.getMessage());
        }
        try {
            notificationUseCase.orderShipmentPhase(order.getUserId(), order.getId(), order.getOrderNumber(), phase,
                    user.getLanguage(), taxesOnDelivery);
        } catch (RuntimeException e) {
            log.warn("No se pudo dejar el aviso {} del pedido {} en el buzón: {}", phase.eventType(),
                    order.getOrderNumber(), e.getMessage());
        }
        return true;
    }

    /**
     * Uno de los bultos de un pedido que viaja en varios ya está entregado y quedan otros en camino: correo y
     * buzón con «Paquete 2 de 3». Se reserva con la fase {@code ENTREGADO} del bulto, que por la vía de las fases
     * no se avisa nunca (el «entregado» es del pedido entero), así que no choca con ningún otro aviso.
     *
     * <p>Quien llama decide que NO es el último: con todos entregados sale el «entregado» del pedido y este
     * diría que el resto sigue en camino.
     *
     * @return {@code true} si se acaba de reservar el aviso y se ha intentado enviarlo
     */
    @Transactional
    public boolean notifyParcelDelivered(Order requested, OrderShipmentEntity shipment, int totalParcels) {
        Order order = named(requested);
        if (totalParcels <= 1 || order.getUserId() == null) {
            return false;
        }
        if (notices.reserve(shipment.getId(), ShipmentPhase.ENTREGADO.name()) == 0) {
            return false;
        }
        User user = userRepository.getById(order.getUserId());
        if (user == null) {
            return false;
        }
        String parcel = ShipmentPhaseMessage.parcel(shortLang(user.getLanguage()), shipment.getSequenceNo(),
                totalParcels);
        try {
            orderEmailService.parcelDelivered(order, user.getEmail(), user.getLanguage(), parcel,
                    shipment.getTrackingNumber());
        } catch (RuntimeException e) {
            log.warn("No se pudo mandar el correo del paquete {} entregado del pedido {}: {}", shipment.getSequenceNo(),
                    order.getOrderNumber(), e.getMessage());
        }
        try {
            notificationUseCase.orderParcelDelivered(order.getUserId(), order.getId(), order.getOrderNumber(),
                    shipment.getSequenceNo(), totalParcels, user.getLanguage());
        } catch (RuntimeException e) {
            log.warn("No se pudo dejar en el buzón el paquete {} entregado del pedido {}: {}", shipment.getSequenceNo(),
                    order.getOrderNumber(), e.getMessage());
        }
        return true;
    }

    /** El pedido con el nombre del paquete: si lo comparte, un solo aviso nombra a todos. */
    private Order named(Order order) {
        OrderCompanions.Companions with = companions.of(order.getId());
        return with.orderNumbers().isEmpty() ? order : order.withOrderNumber(with.nameWith(order.getOrderNumber()));
    }

    private static String shortLang(String locale) {
        return locale == null || locale.isBlank() ? "es" : locale.trim().toLowerCase().split("[-_]")[0];
    }
}
