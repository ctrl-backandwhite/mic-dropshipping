package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.fulfillment.application.port.ParcelPlanner;
import com.nx036.dropshipping.fulfillment.domain.enums.SplitReason;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Lo que el panel necesita saber del canal de un pedido, calculado con la MISMA función que cotiza y emite
 * ({@link ShipmentChannel}): quién lo lleva, por qué línea, qué bultos salieron por qué canal y si hoy
 * podría salir.
 *
 * <p>Antes la ficha enseñaba el nombre O el código del canal, nunca los dos, no enseñaba el canal real de
 * cada bulto, y la fila desaparecía justo cuando faltaba el canal: el único caso que había que ver. Y no
 * había forma de listar los pedidos que no iban a poder salir.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminOrderChannelService {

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
     * Un envío del pedido: emitido, con el canal por el que REALMENTE salió, o previsto si aún no tiene guía.
     *
     * @param coincideConElCanal el canal del bulto es el del pedido; falso es lo que hay que ver
     */
    public record OrderParcel(int sequenceNo, String carrier, String productCode, String trackingNumber,
            String waybillNumber, String status, int weightGrams, int declaredValueCents, boolean matchesChannel,
            boolean planned, List<ParcelItem> items) {
    }

    /** Un artículo dentro de un envío. */
    public record ParcelItem(String title, String variantName, String imageUrl, int quantity) {
    }

    /** Estados en los que se enseña el reparto previsto: ya se ha cobrado y todavía puede salir. */
    private static final Set<OrderStatus> TO_SHIP = EnumSet.of(OrderStatus.PAID, OrderStatus.FORWARDED);

    private final ShipmentChannel channel;
    private final OrderShipmentRepository parcels;
    private final OrderShipmentItemRepository contents;
    private final FulfillmentProviderSelector carriers;
    private final ParcelPlanner planner;

    /** El canal del pedido y si hoy podría salir por él. */
    public OrderChannel de(Order order) {
        ShipmentChannel.Verification verification = channel.verifyOrder(order);
        return new OrderChannel(channel.lineType(order), verification.admissible(), verification.reason(),
                verification.detail());
    }

    /**
     * Los envíos del pedido, en orden. Los emitidos, con su canal real; y, mientras falte alguna guía de un pedido
     * pagado, los previstos: quien prepara el pedido tiene que ver que son varios antes de que existan las guías.
     *
     * <p>Un pedido que saldría en un solo envío no añade nada previsto: es el propio pedido.
     */
    @Transactional(readOnly = true)
    public List<OrderParcel> parcelsOf(Order order) {
        List<OrderShipmentEntity> issued = parcels.findByOrderIdOrderBySequenceNoAsc(order.getId());
        Map<UUID, List<OrderShipmentItemEntity>> inside = issued.isEmpty()
                ? Map.of()
                : contents.findByShipmentIdIn(issued.stream().map(OrderShipmentEntity::getId).toList()).stream()
                        .collect(Collectors.groupingBy(OrderShipmentItemEntity::getShipmentId));
        List<OrderParcel> out = new ArrayList<>();
        for (OrderShipmentEntity b : issued) {
            List<OrderShipmentItemEntity> own = inside.getOrDefault(b.getId(), List.of());
            out.add(new OrderParcel(b.getSequenceNo(), b.getCarrier(), b.getProductCode(), b.getTrackingNumber(),
                    b.getWaybillNumber(), b.getStatus(), b.getWeightGrams(), b.getDeclaredValueCents(),
                    sameChannel(order, b, classOf(order, own)), false, itemsOf(order, own)));
        }
        Set<Integer> known = out.stream().map(OrderParcel::sequenceNo).collect(Collectors.toSet());
        planned(order).stream().filter(p -> !known.contains(p.sequenceNo())).forEach(out::add);
        out.sort(Comparator.comparingInt(OrderParcel::sequenceNo));
        return List.copyOf(out);
    }

    /**
     * Por qué el pedido sale en varios envíos; vacío si va en uno o no se puede saber.
     *
     * <p>Con transacción: el reparto lee el peso de cada variante, que se carga al pedirlo.
     */
    @Transactional(readOnly = true)
    public Optional<SplitReason> splitReasonOf(Order order) {
        boolean plans = order.getShippingCarrier() != null
                && planner.name().equalsIgnoreCase(order.getShippingCarrier().trim());
        return plans && TO_SHIP.contains(order.getStatus())
                ? quietly(order, () -> planner.splitReasonOf(order))
                : Optional.empty();
    }

    /** Los envíos en que saldría hoy, si son varios y aún falta alguna guía. */
    private List<OrderParcel> planned(Order order) {
        if (!TO_SHIP.contains(order.getStatus())
                || order.getTrackingNumber() != null && !order.getTrackingNumber().isBlank()) {
            return List.of();
        }
        FulfillmentProvider carrier = carriers.forTarget(order).orElse(null);
        if (carrier == null) {
            return List.of();
        }
        List<FulfillmentProvider.PlannedParcel> plan = quietly(order, () -> Optional.of(carrier.plannedParcels(order)))
                .orElse(List.of());
        return plan.size() <= 1
                ? List.of()
                : plan.stream().map(p -> new OrderParcel(p.sequenceNo(), carrier.name(), p.productCode(), null, null,
                        null, p.weightGrams(), p.declaredValueCents(), true, true, plannedItems(order, p))).toList();
    }

    /**
     * Un pedido al que le falta un dato para repartirse no puede tumbar el listado entero: sale en una fila, y lo que le
     * falta ya lo dice el aviso de su canal.
     */
    private static <T> Optional<T> quietly(Order order, Supplier<Optional<T>> calculation) {
        try {
            return calculation.get();
        } catch (RuntimeException e) {
            log.warn("Panel: no se puede calcular el reparto del pedido {}: {}", order.getOrderNumber(),
                    e.getMessage());
            return Optional.empty();
        }
    }

    private static List<ParcelItem> plannedItems(Order order, FulfillmentProvider.PlannedParcel parcel) {
        List<OrderItem> lines = order.getItems();
        return parcel.contents().stream().filter(c -> c.lineIndex() >= 0 && c.lineIndex() < lines.size())
                .map(c -> itemOf(lines.get(c.lineIndex()), c.quantity())).toList();
    }

    private static List<ParcelItem> itemsOf(Order order, List<OrderShipmentItemEntity> content) {
        if (order.getItems() == null) {
            return List.of();
        }
        Map<UUID, OrderItem> lines = order.getItems().stream().filter(i -> i.getId() != null)
                .collect(Collectors.toMap(OrderItem::getId, Function.identity(), (a, b) -> a));
        return content.stream().filter(c -> lines.containsKey(c.getOrderItemId()))
                .map(c -> itemOf(lines.get(c.getOrderItemId()), c.getQuantity())).toList();
    }

    private static ParcelItem itemOf(OrderItem line, int quantity) {
        return new ParcelItem(line.getTitleSnapshot(), line.getVariantName(), line.getImageUrlSnapshot(), quantity);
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
        return !channel.verifyOrder(order).admissible();
    }

    /** La clase del bulto según lo que lleva; nula si el pedido no es dividido o no se puede saber. */
    private ParcelClass classOf(Order order, List<OrderShipmentItemEntity> content) {
        if (order.getShippingGroups() == null || order.getShippingGroups().isEmpty()) {
            return null;
        }
        List<UUID> lines = content.stream().map(OrderShipmentItemEntity::getOrderItemId).toList();
        return lines.isEmpty() ? null : channel.classOfLines(order, lines);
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
        String issued = parcel.getProductCode().trim();
        if (order.getShippingGroups() != null && !order.getShippingGroups().isEmpty()) {
            return order.getShippingGroups().stream().filter(g -> itemClass == null || g.itemClass() == itemClass)
                    .anyMatch(g -> g.channelCode() != null && g.channelCode().trim().equalsIgnoreCase(issued));
        }
        return order.getShippingChannelCode() != null && order.getShippingChannelCode().trim().equalsIgnoreCase(issued);
    }
}
