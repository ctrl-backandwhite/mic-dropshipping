package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.fulfillment.application.port.JointShipments;
import com.nx036.dropshipping.fulfillment.application.port.ParcelPlanner;
import com.nx036.dropshipping.fulfillment.application.port.ParcelPlanner.ParcelPlan;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.domain.enums.JointDissolveReason;
import com.nx036.dropshipping.fulfillment.domain.enums.JointRefusal;
import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.SplitReason;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipment;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipmentRefused;
import com.nx036.dropshipping.fulfillment.domain.repository.JointShipmentRepository;
import com.nx036.dropshipping.fulfillment.domain.repository.JointShipmentRepository.Goods;
import com.nx036.dropshipping.orders.application.port.OrderCompanions;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Varios pedidos del mismo comprador y dirección en un solo paquete.
 *
 * <p>El transportista cobra por guía, así que dos paquetes pequeños cuestan bastante más que uno. Lo decide siempre un
 * administrador: aquí solo se propone, se espera un plazo a la mercancía que falta y se arma el pedido compuesto con el
 * que se emite la guía común. <b>Ante la duda no se junta</b>: con un dato que falte, cada pedido sale por su cuenta.
 *
 * <p>No cambia lo cobrado ni las facturas, y se declara la suma de lo que pagó el comprador: por eso el conjunto tiene
 * que caber en el tope de valor de UN bulto, y nunca se usa para rebajar lo declarado.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JointShipmentService implements JointShipments, OrderCompanions {

    private static final Set<OrderStatus> SHIPPABLE = Set.of(OrderStatus.PAID, OrderStatus.FORWARDED);

    private final JointShipmentRepository joints;
    private final OrderRepository orders;
    private final ParcelPlanner planner;
    private final WarehouseStaffNotifier staff;

    /** Apagado, nada se propone ni se retiene; las uniones ya emitidas se siguen atendiendo. */
    @Value("${nexadrop.fulfillment.joint-shipment.enabled:false}")
    private boolean enabled;
    /** Cuánto se espera a otro pedido desde que la mercancía del primero va camino del almacén. */
    @Value("${nexadrop.fulfillment.joint-shipment.wait:PT48H}")
    private Duration maxWait = Duration.ofHours(48);
    /** Peso facturable máximo de un bulto: el mismo tope con el que se reparte un pedido. */
    @Value("${nexadrop.envio.max-peso-por-bulto-gramos:2000}")
    private int maxWeightGrams = 2000;

    /** Unos pedidos que caben juntos, todavía sin decidir. Los importes van en céntimos de dólar. */
    public record Proposal(List<Order> orders, String channelCode, Instant deadline, ParcelPlan plan,
            int separateCostCents, int jointCostCents) {
    }

    /** Una unión ya decidida con los pedidos que la forman. */
    public record Joined(JointShipment joint, List<Order> orders) {
    }

    /** Un pedido que saldrá en más de un paquete, y por qué. */
    public record SplitNotice(Order order, SplitReason reason) {
    }

    /** Lo que el panel enseña junto a unas compras. */
    public record Overview(List<Proposal> proposals, List<Joined> joined, List<SplitNotice> splits) {
    }

    public boolean isEnabled() {
        return enabled;
    }

    // ── Panel ────────────────────────────────────────────────────────────────────────────────────

    /** Propuestas, uniones vigentes y pedidos que se parten, de los compradores de esos pedidos. */
    @Transactional(readOnly = true)
    public Overview overviewOf(Collection<UUID> orderIds) {
        Set<UUID> wanted = new LinkedHashSet<>(orderIds);
        List<Joined> joined = joints.activeOf(wanted).stream().filter(j -> j.status() != JointShipmentStatus.SEPARATE)
                .map(j -> new Joined(j, load(j.orderIds()))).toList();
        List<SplitNotice> splits = new ArrayList<>();
        for (Order o : load(wanted)) {
            if (SHIPPABLE.contains(o.getStatus()) && o.getTrackingNumber() == null && planner.name()
                    .equalsIgnoreCase(o.getShippingCarrier() == null ? "" : o.getShippingCarrier().trim())) {
                planner.splitReasonOf(o).ifPresent(r -> splits.add(new SplitNotice(o, r)));
            }
        }
        return new Overview(enabled ? proposalsFor(wanted) : List.of(), joined, splits);
    }

    /** Junta esos pedidos. Se vuelve a comprobar todo: la propuesta que vio el administrador puede haber caducado. */
    @Transactional
    public Joined join(Collection<UUID> orderIds) {
        requireEnabled();
        List<Order> locked = lock(orderIds);
        Proposal proposal = proposalOf(locked).orElseThrow(() -> new JointShipmentRefused(JointRefusal.NOT_POSSIBLE));
        JointShipment joint = decide(proposal, JointShipmentStatus.JOINED);
        log.info("Envío conjunto: {} pedidos juntados en el de {}", locked.size(), locked.get(0).getOrderNumber());
        return new Joined(joint, proposal.orders());
    }

    /** Cada uno por su cuenta: no se vuelve a proponer ni se retiene. Sirve también para deshacer una unión sin guía. */
    @Transactional
    public void separate(Collection<UUID> orderIds) {
        requireEnabled();
        List<Order> locked = lock(orderIds);
        Set<JointShipment> current = new LinkedHashSet<>();
        locked.forEach(o -> joints.rereadActiveOf(o.getId()).ifPresent(current::add));
        for (JointShipment joint : current) {
            if (joint.status() == JointShipmentStatus.ISSUED) {
                throw new JointShipmentRefused(JointRefusal.ALREADY_ISSUED);
            }
            if (joint.status() == JointShipmentStatus.JOINED) {
                joints.update(joint.withStatus(JointShipmentStatus.DISSOLVED)
                        .withDissolveReason(JointDissolveReason.BY_ADMIN));
            }
        }
        List<Order> undecided = locked.stream().filter(o -> joints.activeOf(o.getId()).isEmpty())
                .filter(JointShipmentService::shippable).toList();
        if (!undecided.isEmpty()) {
            create(JointShipment.builder().hostOrderId(undecided.get(0).getId()).orderIds(ids(undecided))
                    .status(JointShipmentStatus.SEPARATE).build());
        }
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new JointShipmentRefused(JointRefusal.DISABLED);
        }
    }

    private JointShipment decide(Proposal p, JointShipmentStatus status) {
        return create(JointShipment.builder().hostOrderId(p.orders().get(0).getId()).orderIds(ids(p.orders()))
                .status(status).channelCode(p.channelCode()).deadlineAt(p.deadline())
                .weightGrams(p.plan().billableGrams()).declaredValueCents(p.plan().largestValueCents())
                .separateCostCents(p.separateCostCents()).jointCostCents(p.jointCostCents()).build());
    }

    private JointShipment create(JointShipment joint) {
        try {
            return joints.create(joint);
        } catch (DataIntegrityViolationException e) {
            throw new JointShipmentRefused(JointRefusal.NOT_POSSIBLE);
        }
    }

    // ── Propuestas ───────────────────────────────────────────────────────────────────────────────

    private List<Proposal> proposalsFor(Collection<UUID> orderIds) {
        Map<String, List<Order>> byBuyer = new LinkedHashMap<>();
        for (Order o : load(joints.candidatesOfTheBuyersOf(orderIds, planner.name()))) {
            destinationKey(o).ifPresent(key -> byBuyer.computeIfAbsent(key, k -> new ArrayList<>()).add(o));
        }
        List<Proposal> out = new ArrayList<>();
        for (List<Order> sameDestination : byBuyer.values()) {
            out.addAll(groupsOf(sameDestination));
        }
        return out;
    }

    /** Va sumando pedidos, del más antiguo al más nuevo, mientras el conjunto siga siendo una propuesta válida. */
    private List<Proposal> groupsOf(List<Order> sameDestination) {
        List<Proposal> out = new ArrayList<>();
        List<Order> pending = new ArrayList<>(sameDestination);
        while (pending.size() > 1) {
            List<Order> group = new ArrayList<>(List.of(pending.remove(0)));
            Proposal best = null;
            for (Order candidate : List.copyOf(pending)) {
                List<Order> larger = new ArrayList<>(group);
                larger.add(candidate);
                Optional<Proposal> found = proposalOf(larger);
                if (found.isPresent()) {
                    best = found.get();
                    group = larger;
                    pending.remove(candidate);
                }
            }
            if (best != null) {
                out.add(best);
            }
        }
        return out;
    }

    /** Todas las condiciones a la vez; si una no se cumple o no se puede comprobar, no hay propuesta. */
    private Optional<Proposal> proposalOf(List<Order> candidates) {
        if (candidates.size() < 2 || !candidates.stream().allMatch(this::eligible)) {
            return Optional.empty();
        }
        Set<Optional<String>> destinations = new LinkedHashSet<>(
                candidates.stream().map(JointShipmentService::destinationKey).toList());
        if (destinations.size() != 1 || destinations.contains(Optional.<String>empty())) {
            return Optional.empty();
        }
        Map<UUID, Goods> goods = new LinkedHashMap<>();
        candidates.forEach(o -> goods.put(o.getId(), joints.goodsOf(o.getId())));
        if (goods.values().stream().anyMatch(g -> g.parcels() == 0)) {
            return Optional.empty();
        }
        Instant deadline = goods.values().stream().map(Goods::onTheMoveSince).filter(Objects::nonNull)
                .min(Comparator.naturalOrder()).map(t -> t.plus(maxWait)).orElse(null);
        if (deadline != null && !Instant.now().isBefore(deadline)) {
            return Optional.empty();
        }
        int separate = 0;
        for (Order o : candidates) {
            Optional<ParcelPlan> own = planner.planOf(o);
            if (own.isEmpty()) {
                return Optional.empty();
            }
            separate = Math.addExact(separate,
                    own.get().costCents() + planner.warehouseCents(goods.get(o.getId()).parcels()));
        }
        int warehouse = planner.warehouseCents(goods.values().stream().mapToInt(Goods::parcels).sum());
        int separateCost = separate;
        return cheapestTogether(candidates).filter(c -> c.plan().costCents() + warehouse < separateCost)
                .map(c -> new Proposal(candidates, c.channel(), deadline, c.plan(), separateCost,
                        c.plan().costCents() + warehouse));
    }

    private record ChannelPlan(String channel, ParcelPlan plan) {
    }

    /** De las líneas por las que se cobraron, la más barata que admite todo en un solo bulto. */
    private Optional<ChannelPlan> cheapestTogether(List<Order> candidates) {
        Set<String> channels = new LinkedHashSet<>(
                candidates.stream().map(o -> o.getShippingChannelCode().trim().toUpperCase(Locale.ROOT)).toList());
        return channels.stream()
                .flatMap(ch -> singleParcel(compose(candidates, ch)).map(plan -> new ChannelPlan(ch, plan)).stream())
                .min(Comparator.comparingInt(c -> c.plan().costCents()));
    }

    private Optional<ParcelPlan> singleParcel(Order joint) {
        return planner.planOf(joint).filter(p -> p.parcels() == 1)
                .filter(p -> maxWeightGrams <= 0 || p.billableGrams() <= maxWeightGrams);
    }

    private boolean eligible(Order o) {
        return shippable(o) && o.getUserId() != null && o.getFulfillmentFailedAt() == null
                && !blank(o.getShippingChannelCode()) && o.getShippingCarrier() != null
                && planner.name().equalsIgnoreCase(o.getShippingCarrier().trim())
                // Un pedido dividido va por dos líneas a la vez: no hay un bulto al que sumarle otro.
                && (o.getShippingGroups() == null || o.getShippingGroups().isEmpty()) && o.getItems() != null
                && !o.getItems().isEmpty() && joints.activeOf(o.getId()).isEmpty();
    }

    private static boolean shippable(Order o) {
        return SHIPPABLE.contains(o.getStatus()) && o.getTrackingNumber() == null;
    }

    /**
     * Comprador y dirección en una sola clave, sin tildes, espacios ni signos. Vacía si falta un dato: dos direcciones
     * incompletas pueden parecer la misma sin serlo.
     */
    private static Optional<String> destinationKey(Order o) {
        if (o.getUserId() == null
                || Stream
                        .of(o.getShippingFullName(), o.getShippingLine1(), o.getShippingPostalCode(),
                                o.getShippingCity(), o.getShippingCountry(), o.getShippingPhone())
                        .anyMatch(JointShipmentService::blank)) {
            return Optional.empty();
        }
        return Optional.of(String.join("|", o.getUserId().toString(), normalized(o.getShippingFullName()),
                normalized(o.getShippingLine1()), normalized(o.getShippingLine2()),
                normalized(o.getShippingHouseNumber()), normalized(o.getShippingPostalCode()),
                normalized(o.getShippingCity()), normalized(o.getShippingState()), normalized(o.getShippingCountry()),
                o.getShippingPhone().replaceAll("\\D", "")));
    }

    private static String normalized(String text) {
        return text == null
                ? ""
                : Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("[^\\p{L}\\p{N}]", "")
                        .toLowerCase(Locale.ROOT);
    }

    /**
     * El pedido que se le manda al transportista: el principal con las líneas y los importes de todos. No se guarda
     * nunca. El porte y el arancel de cada uno se resuelven antes de sumar, porque un pedido antiguo los lleva dentro
     * de otra columna.
     */
    private static Order compose(List<Order> parts, String channel) {
        List<OrderItem> items = new ArrayList<>();
        int freight = 0;
        int duty = 0;
        for (Order o : parts) {
            items.addAll(o.getItems());
            OrderDeclaredValue.ChargedAmounts charged = OrderDeclaredValue.charged(o.getChargedFreightCents(),
                    o.getChargedDutyCents(), o.getShippingCents(), o.getCustomsDutyCents());
            freight = Math.addExact(freight, charged.shippingCents());
            duty = Math.addExact(duty, charged.dutyCents());
        }
        Order sameChannel = parts.stream().filter(o -> channel.equalsIgnoreCase(o.getShippingChannelCode().trim()))
                .findFirst().orElse(parts.get(0));
        return parts.get(0).withItems(items).withShippingChannelCode(channel)
                .withShippingChannelName(sameChannel.getShippingChannelName()).withChargedFreightCents(freight)
                .withChargedDutyCents(duty).withSubtotalCents(sum(parts, Order::getSubtotalCents))
                .withDiscountCents(sum(parts, Order::getDiscountCents))
                .withShippingCents(sum(parts, Order::getShippingCents))
                .withCustomsDutyCents(sum(parts, Order::getCustomsDutyCents))
                .withTaxCents(sum(parts, Order::getTaxCents)).withTotalCents(sum(parts, Order::getTotalCents));
    }

    private static int sum(List<Order> parts, java.util.function.ToIntFunction<Order> field) {
        return parts.stream().mapToInt(field).reduce(0, Math::addExact);
    }

    // ── Emisión ──────────────────────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public Turn turnOf(Order order) {
        Optional<JointShipment> current = joints.activeOf(order.getId())
                .filter(j -> j.status() == JointShipmentStatus.JOINED);
        if (current.isEmpty()) {
            return enabled && mustWait(order) ? Turn.WAIT : Turn.ALONE;
        }
        JointShipment joint = current.get();
        List<Order> parts = lock(joint.orderIds());
        // Con las filas bloqueadas se relee: otra pasada pudo emitir la guía, o el administrador separarlos, mientras
        // se esperaba el cerrojo.
        if (!stillJoined(joint)) {
            return Turn.WAIT;
        }
        Optional<JointDissolveReason> broken = brokenReason(joint, parts);
        if (broken.isPresent()) {
            // Cada uno se vuelve a mirar por separado en la siguiente pasada, ya con sus datos releídos.
            dissolve(joint, parts, broken.get());
            return Turn.WAIT;
        }
        if (!allReady(parts) || !order.getId().equals(joint.hostOrderId())) {
            return Turn.WAIT;
        }
        Order together = compose(inOrder(parts, joint.orderIds()), joint.channelCode());
        if (singleParcel(together).isEmpty()) {
            dissolve(joint, parts, JointDissolveReason.DOES_NOT_FIT);
            return Turn.WAIT;
        }
        return new Turn(Kind.TOGETHER, together);
    }

    private boolean stillJoined(JointShipment joint) {
        return joints.rereadActiveOf(joint.hostOrderId())
                .filter(j -> j.id().equals(joint.id()) && j.status() == JointShipmentStatus.JOINED).isPresent();
    }

    /** ¿Hay otro pedido con el que podría compartir paquete, y aún queda plazo para que alguien lo decida? */
    private boolean mustWait(Order order) {
        Goods goods = joints.goodsOf(order.getId());
        if (!goods.allOnTheMove() || !Instant.now().isBefore(goods.onTheMoveSince().plus(maxWait))) {
            return false;
        }
        // Bloqueado: si en este momento alguien lo está juntando, su guía suelta no puede adelantarse.
        lock(List.of(order.getId()));
        Optional<JointShipment> decided = joints.rereadActiveOf(order.getId());
        if (decided.isPresent()) {
            return decided.get().status() != JointShipmentStatus.SEPARATE;
        }
        return proposalsFor(List.of(order.getId())).stream()
                .anyMatch(p -> p.orders().stream().anyMatch(o -> o.getId().equals(order.getId())));
    }

    private Optional<JointDissolveReason> brokenReason(JointShipment joint, List<Order> parts) {
        if (parts.size() != joint.orderIds().size() || !parts.stream().allMatch(JointShipmentService::shippable)) {
            return Optional.of(JointDissolveReason.ORDER_GONE);
        }
        Instant deadline = deadlineOf(parts);
        if (!allReady(parts) && deadline != null && !Instant.now().isBefore(deadline)) {
            return Optional.of(JointDissolveReason.DEADLINE);
        }
        return Optional.empty();
    }

    private boolean allReady(List<Order> parts) {
        return parts.stream()
                .allMatch(o -> o.getStatus() == OrderStatus.FORWARDED && joints.goodsOf(o.getId()).allOnTheMove());
    }

    /** Se calcula con la mercancía de ahora: al juntarlos podía no haber salido ninguna y no había plazo que guardar. */
    private Instant deadlineOf(List<Order> parts) {
        return parts.stream().map(o -> joints.goodsOf(o.getId()).onTheMoveSince()).filter(Objects::nonNull)
                .min(Comparator.naturalOrder()).map(t -> t.plus(maxWait)).orElse(null);
    }

    private void dissolve(JointShipment joint, List<Order> parts, JointDissolveReason reason) {
        joints.update(joint.withStatus(JointShipmentStatus.DISSOLVED).withDissolveReason(reason));
        String numbers = String.join(" + ", parts.stream().map(Order::getOrderNumber).toList());
        log.warn("Envío conjunto: se separan {} ({})", numbers, reason);
        FulfillmentMessage why = switch (reason) {
            case ORDER_GONE -> FulfillmentMessage.JOINT_ORDER_GONE;
            case DEADLINE -> FulfillmentMessage.JOINT_DEADLINE;
            case DOES_NOT_FIT, BY_ADMIN -> FulfillmentMessage.JOINT_DOES_NOT_FIT;
        };
        staff.notifyAdmins(lang -> FulfillmentMessage.JOINT_DISSOLVED_TITLE.of(lang), lang -> why.of(lang, numbers));
    }

    @Override
    @Transactional
    public void issued(UUID hostOrderId) {
        joints.activeOf(hostOrderId).filter(j -> j.status() == JointShipmentStatus.JOINED)
                .ifPresent(j -> joints.update(j.withStatus(JointShipmentStatus.ISSUED)));
    }

    @Override
    @Transactional
    public void sweep() {
        for (JointShipment joint : joints.withStatus(JointShipmentStatus.JOINED)) {
            List<Order> parts = lock(joint.orderIds());
            if (stillJoined(joint)) {
                brokenReason(joint, parts).ifPresent(reason -> dissolve(joint, parts, reason));
            }
        }
    }

    // ── Pedidos que ya comparten paquete ─────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> hostOf(UUID orderId) {
        return issuedOf(orderId).map(JointShipment::hostOrderId).filter(host -> !host.equals(orderId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> sharingParcelWith(UUID orderId) {
        return issuedOf(orderId).map(JointShipment::orderIds).orElse(List.of(orderId));
    }

    @Override
    @Transactional(readOnly = true)
    public Companions of(UUID orderId) {
        return issuedOf(orderId).map(j -> {
            List<Order> others = load(j.orderIds().stream().filter(id -> !id.equals(orderId)).toList());
            // El principal avisa por todos mientras siga vivo; si se canceló, cada uno vuelve a avisar por sí mismo.
            boolean hostSpeaks = !orderId.equals(j.hostOrderId()) && others.stream()
                    .anyMatch(o -> o.getId().equals(j.hostOrderId()) && o.getStatus().progress() >= 0);
            return new Companions(
                    others.stream().filter(o -> o.getStatus().progress() >= 0).map(Order::getOrderNumber).toList(),
                    hostSpeaks);
        }).orElse(Companions.NONE);
    }

    private Optional<JointShipment> issuedOf(UUID orderId) {
        return joints.activeOf(orderId).filter(j -> j.status() == JointShipmentStatus.ISSUED);
    }

    // ── Apoyo ────────────────────────────────────────────────────────────────────────────────────

    private List<Order> load(Collection<UUID> ids) {
        return ids.stream().map(id -> orders.findById(id).orElse(null)).filter(Objects::nonNull).toList();
    }

    /** Bloquea siempre en el mismo orden, para que dos operaciones sobre los mismos pedidos no se esperen entre sí. */
    private List<Order> lock(Collection<UUID> ids) {
        Map<UUID, Order> locked = new LinkedHashMap<>();
        for (UUID id : new TreeSet<>(ids)) {
            locked.put(id, orders.findByIdForUpdate(id)
                    .orElseThrow(() -> new JointShipmentRefused(JointRefusal.ORDER_NOT_FOUND)));
        }
        return locked.values().stream()
                .sorted(Comparator.comparing(Order::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    private static List<Order> inOrder(List<Order> parts, List<UUID> ids) {
        return parts.stream().sorted(Comparator.comparingInt(o -> ids.indexOf(o.getId()))).toList();
    }

    private static List<UUID> ids(List<Order> orders) {
        return orders.stream().map(Order::getId).toList();
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }
}
