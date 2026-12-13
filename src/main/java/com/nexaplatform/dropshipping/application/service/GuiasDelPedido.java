package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Todas las guías de un pedido.
 *
 * <p>Desde que cada bulto de 2 kg lleva SU guía, el pedido ({@code orders.tracking_number}) solo guarda la
 * del bulto 1. Quien le enseña las guías a una persona —el correo de «enviado», la vista de compras, el
 * aviso al admin— tiene que enseñarlas todas: con solo la primera, quien recibe el segundo paquete no sabe
 * a qué pedido ni a qué guía corresponde.
 */
@Component
@RequiredArgsConstructor
public class GuiasDelPedido {

    private final OrderShipmentRepository shipmentRepository;

    /**
     * Las guías de los bultos del pedido, en el orden de los bultos. Si no hay bultos guardados (pedido
     * anterior al reparto) o ninguno trae guía, la que tenga el pedido.
     */
    public List<String> de(Order order) {
        return de(order.getId(), order.getTrackingNumber());
    }

    public List<String> de(UUID orderId, String guiaDelPedido) {
        List<String> guias = orderId == null
                ? List.of()
                : shipmentRepository.findByOrderIdOrderBySequenceNoAsc(orderId).stream()
                        .map(OrderShipmentEntity::getTrackingNumber).filter(g -> g != null && !g.isBlank()).toList();
        if (!guias.isEmpty()) {
            return guias;
        }
        return guiaDelPedido == null || guiaDelPedido.isBlank() ? List.of() : List.of(guiaDelPedido);
    }
}
