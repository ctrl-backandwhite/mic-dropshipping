package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Lo que el panel necesita saber del canal de un pedido, calculado con la MISMA función que cotiza y emite
 * ({@link ShipmentChannel}): quién lo lleva, por qué línea, qué bultos salieron por qué canal y si hoy
 * podría salir.
 *
 * <p>Antes la ficha enseñaba el nombre O el código del canal, nunca los dos, no enseñaba el canal real de
 * cada bulto, y la fila desaparecía justo cuando faltaba el canal: el único caso que había que ver. Y no
 * había forma de listar los pedidos que no iban a poder salir.
 */
@Service
@RequiredArgsConstructor
public class AdminOrderCanalService {

    /**
     * El canal de un pedido tal como se le enseña al panel.
     *
     * @param tipoDeLinea clase de línea del canal; {@code DESCONOCIDA} si el pedido no lo anota o el
     *                    contrato no lo conoce
     * @param admisible   si el pedido saldría hoy por su canal
     * @param motivo      por qué no, o nulo si es admisible
     * @param detalle     el motivo escrito para una persona
     */
    public record OrderChannel(LineType lineType, boolean admissible, InadmissibleChannelReason reason, String detail) {
    }

    /**
     * Un bulto emitido, con el canal por el que REALMENTE salió.
     *
     * @param coincideConElCanal el canal del bulto es el del pedido; falso es lo que hay que ver
     */
    public record OrderParcel(int sequenceNo, String carrier, String productCode, String trackingNumber,
            String waybillNumber, String status, int weightGrams, int declaredValueCents, boolean matchesChannel) {
    }

    private final ShipmentChannel canal;
    private final OrderShipmentRepository parcels;
    private final com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository contents;

    /** El canal del pedido y si hoy podría salir por él. */
    public OrderChannel de(Order order) {
        ShipmentChannel.Verification verificacion = canal.verifyOrder(order);
        return new OrderChannel(canal.lineType(order), verificacion.admissible(), verificacion.reason(),
                verificacion.detail());
    }

    /** Los bultos emitidos del pedido, en orden, cada uno con su canal real. */
    @Transactional(readOnly = true)
    public List<OrderParcel> parcelsOf(Order order) {
        return parcels.findByOrderIdOrderBySequenceNoAsc(order.getId()).stream()
                .map(b -> new OrderParcel(b.getSequenceNo(), b.getCarrier(), b.getProductCode(), b.getTrackingNumber(),
                        b.getWaybillNumber(), b.getStatus(), b.getWeightGrams(), b.getDeclaredValueCents(),
                        sameChannel(order, b, classOf(order, b))))
                .toList();
    }

    /**
     * ¿Es un pedido que hay que rescatar? Vivo, sin guía emitida, y con un canal que no podría salir.
     *
     * <p>Lo cancelado, lo reembolsado y lo que ya tiene guía es historia: avisar de un pedido entregado
     * por un canal que hoy no admitiría su mercancía llenaría el filtro de ruido y taparía lo que sí se
     * puede arreglar.
     */
    public boolean hasChannelProblem(Order order) {
        if (order.getStatus() == OrderStatus.CANCELLED || order.getStatus() == OrderStatus.REFUNDED
                || (order.getTrackingNumber() != null && !order.getTrackingNumber().isBlank())) {
            return false;
        }
        return !canal.verifyOrder(order).admissible();
    }

    /** La clase del bulto según lo que lleva; nula si el pedido no es dividido o no se puede saber. */
    private ParcelClass classOf(Order order, OrderShipmentEntity parcel) {
        if (order.getShippingGroups() == null || order.getShippingGroups().isEmpty() || parcel.getId() == null) {
            return null;
        }
        List<UUID> lineas = contents.findByShipmentId(parcel.getId()).stream()
                .map(OrderShipmentItemEntity::getOrderItemId).toList();
        return lineas.isEmpty() ? null : canal.classOfLines(order, lineas);
    }

    /**
     * ¿Salió el bulto por el canal cobrado? En un pedido dividido por clase, por el del grupo de SU clase: que el bulto de
     * bolsos salga por la línea de batería es una discrepancia aunque esa línea sea un canal del pedido. Si la clase no
     * se puede saber, vale el canal de cualquiera de los grupos.
     */
    private static boolean sameChannel(Order order, OrderShipmentEntity parcel, ParcelClass itemClass) {
        if (parcel.getProductCode() == null) {
            return false;
        }
        String emitido = parcel.getProductCode().trim();
        if (order.getShippingGroups() != null && !order.getShippingGroups().isEmpty()) {
            return order.getShippingGroups().stream().filter(g -> itemClass == null || g.itemClass() == itemClass)
                    .anyMatch(g -> g.channelCode() != null && g.channelCode().trim().equalsIgnoreCase(emitido));
        }
        return order.getShippingChannelCode() != null
                && order.getShippingChannelCode().trim().equalsIgnoreCase(emitido);
    }
}
