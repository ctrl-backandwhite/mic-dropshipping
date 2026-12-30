package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Todas las guías de un pedido.
 *
 * <p>Desde que cada bulto de 2 kg lleva SU guía, el pedido ({@code orders.tracking_number}) solo guarda la
 * del bulto 1. Quien opera —la vista de compras, el aviso al admin— las ve todas; el comprador, una sola
 * ({@link #forBuyer(Order)}).
 */
@Component
@RequiredArgsConstructor
public class OrderWaybills {

    private final OrderShipmentRepository shipmentRepository;

    /**
     * Las guías de los bultos del pedido, en el orden de los bultos. Si no hay bultos guardados (pedido
     * anterior al reparto) o ninguno trae guía, la que tenga el pedido.
     */
    public List<String> de(Order order) {
        return de(order.getId(), order.getTrackingNumber());
    }

    /**
     * La guía que ve el comprador. Para él es una sola compra (30-dic-2026), así que se le da una: la del paquete que va
     * más retrasado, para que el enlace del transportista no diga «entregado» antes de tiempo.
     */
    public String forBuyer(Order order) {
        OrderShipmentEntity slowest = order.getId() == null
                ? null
                : slowest(shipmentRepository.findByOrderIdOrderBySequenceNoAsc(order.getId()));
        return slowest != null ? slowest.getTrackingNumber() : order.getTrackingNumber();
    }

    /** El paquete con guía que va más retrasado; a igual fase, el primero. {@code null} si ninguno tiene guía. */
    public static OrderShipmentEntity slowest(List<OrderShipmentEntity> shipments) {
        return shipments.stream().filter(s -> s.getTrackingNumber() != null && !s.getTrackingNumber().isBlank())
                .min(Comparator.comparingInt(s -> ShipmentPhase.progressOf(ShipmentPhase.fromName(s.getPhase()))))
                .orElse(null);
    }

    public List<String> de(UUID orderId, String orderWaybill) {
        List<String> waybills = orderId == null
                ? List.of()
                : shipmentRepository.findByOrderIdOrderBySequenceNoAsc(orderId).stream()
                        .map(OrderShipmentEntity::getTrackingNumber).filter(g -> g != null && !g.isBlank()).toList();
        if (!waybills.isEmpty()) {
            return waybills;
        }
        return orderWaybill == null || orderWaybill.isBlank() ? List.of() : List.of(orderWaybill);
    }
}
