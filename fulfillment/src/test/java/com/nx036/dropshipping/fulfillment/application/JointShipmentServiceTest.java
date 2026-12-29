package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.fulfillment.application.port.JointShipments.Kind;
import com.nx036.dropshipping.fulfillment.application.port.JointShipments.Turn;
import com.nx036.dropshipping.fulfillment.application.port.ParcelPlanner;
import com.nx036.dropshipping.fulfillment.application.service.JointShipmentService;
import com.nx036.dropshipping.fulfillment.application.service.JointShipmentService.Overview;
import com.nx036.dropshipping.fulfillment.application.service.JointShipmentService.Proposal;
import com.nx036.dropshipping.fulfillment.application.service.WarehouseStaffNotifier;
import com.nx036.dropshipping.fulfillment.domain.enums.JointDissolveReason;
import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.SplitReason;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipment;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipmentRefused;
import com.nx036.dropshipping.fulfillment.domain.repository.JointShipmentRepository;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Cuándo se proponen, se juntan, se esperan y se separan los pedidos de un mismo comprador.
 *
 * <p>El transportista simulado cobra 10,00 $ por guía más 1 céntimo por gramo, solo admite piel en la línea GENERAL y
 * parte por encima de 2.000 g o de 150,00 $: lo justo para que cada condición se pueda cruzar por separado.
 */
class JointShipmentServiceTest {

    private static final String CLOTHING = "ROPA";
    private static final String GENERAL = "GENERAL";
    private static final int MAX_VALUE_CENTS = 15_000;
    private static final String LEATHER = "PIEL";

    private final UUID buyer = UUID.randomUUID();
    private final Map<UUID, Order> stored = new HashMap<>();
    private final Map<UUID, JointShipmentRepository.Goods> goods = new HashMap<>();
    private final FakeJoints joints = new FakeJoints();
    private final OrderRepository orders = mock(OrderRepository.class);
    private final WarehouseStaffNotifier staff = mock(WarehouseStaffNotifier.class);
    private final JointShipmentService service = new JointShipmentService(joints, orders, new FakePlanner(), staff);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "enabled", true);
        when(orders.findById(any())).thenAnswer(i -> Optional.ofNullable(stored.get(i.<UUID>getArgument(0))));
        when(orders.findByIdForUpdate(any())).thenAnswer(i -> Optional.ofNullable(stored.get(i.<UUID>getArgument(0))));
    }

    // ---------------------------------------------------------------- cuándo se propone

    @Test
    void twoSmallOrdersOfTheSameBuyerAreProposedWithTheirSavings() {
        Order first = order("NX-1", 800, 4000);
        Order second = order("NX-2", 700, 5000);

        Proposal p = onlyProposal(first);

        assertThat(p.orders()).extracting(Order::getOrderNumber).containsExactly("NX-1", "NX-2");
        assertThat(p.plan().billableGrams()).isEqualTo(1500);
        assertThat(p.plan().largestValueCents()).isEqualTo(9000);
        // Por separado: dos guías y dos reempaquetados. Juntos: una guía y una consolidación.
        assertThat(p.separateCostCents()).isEqualTo(1000 + 800 + 28 + 1000 + 700 + 28);
        assertThat(p.jointCostCents()).isEqualTo(1000 + 1500 + 70);
        assertThat(service.overviewOf(List.of(second.getId())).proposals()).hasSize(1);
    }

    @Test
    void theSameAddressWrittenDifferentlyIsTheSameDestination() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        second.setShippingLine1("CALLE MÁLAGA, 5");
        second.setShippingPhone("+34 600-111-222");

        assertThat(onlyProposal(first).orders()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"nombre", "calle", "piso", "cp", "ciudad", "pais", "telefono", "sin telefono", "comprador"})
    void aDifferentOrIncompleteDestinationIsNeverJoined(String what) {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        switch (what) {
            case "nombre" -> second.setShippingFullName("Otra Persona");
            case "calle" -> second.setShippingLine1("Calle Malaga 6");
            case "piso" -> second.setShippingLine2("2.º B");
            case "cp" -> second.setShippingPostalCode("50005");
            case "ciudad" -> second.setShippingCity("Huesca");
            case "pais" -> second.setShippingCountry("FR");
            case "telefono" -> second.setShippingPhone("+34600111223");
            case "sin telefono" -> {
                first.setShippingPhone(null);
                second.setShippingPhone(null);
            }
            default -> second.setUserId(UUID.randomUUID());
        }

        assertNoProposal(first);
        assertThatThrownBy(() -> service.join(List.of(first.getId(), second.getId())))
                .isInstanceOf(JointShipmentRefused.class);
    }

    @Test
    void theWeightLimitIsExactToTheGram() {
        Order first = order("NX-1", 1000, 1000);
        Order second = order("NX-2", 1000, 1000);
        assertThat(onlyProposal(first).plan().billableGrams()).isEqualTo(2000);

        weigh(second, 1001);

        assertNoProposal(first);
    }

    @Test
    void theValueLimitIsExactToTheCent() {
        Order first = order("NX-1", 100, 7500);
        Order second = order("NX-2", 100, 7500);
        assertThat(onlyProposal(first).plan().largestValueCents()).isEqualTo(MAX_VALUE_CENTS);

        second.setSubtotalCents(7501);

        assertNoProposal(first);
    }

    @Test
    void leatherDoesNotTravelByTheClothingLine() {
        Order clothes = order("NX-1", 300, 1000);
        Order boots = order("NX-2", 700, 1000);
        boots.getItems().get(0).setSkuSnapshot(LEATHER);
        boots.setShippingChannelCode(GENERAL);

        // Todo cabe por la línea de las botas, que admite ropa; por la de ropa no.
        assertThat(onlyProposal(clothes).channelCode()).isEqualTo(GENERAL);

        boots.setShippingChannelCode(CLOTHING);
        assertNoProposal(clothes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"con guia", "cancelado", "envio fallido", "otro transportista", "dividido", "sin compras"})
    void anOrderThatCannotBeJoinedIsLeftOut(String why) {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        switch (why) {
            case "con guia" -> second.setTrackingNumber("YT1");
            case "cancelado" -> second.setStatus(OrderStatus.CANCELLED);
            case "envio fallido" -> second.setFulfillmentFailedAt(Instant.now());
            case "otro transportista" -> second.setShippingCarrier("FOURPX");
            case "dividido" -> second.setShippingGroups(
                    List.of(new OrderShippingGroup(ParcelClass.GENERAL, "YUNEXPRESS", CLOTHING, "Ropa", 1)));
            default -> goods.put(second.getId(), new JointShipmentRepository.Goods(0, false, null));
        }

        assertNoProposal(first);
    }

    @Test
    void aThirdOrderThatDoesNotFitStaysOutOfTheGroup() {
        Order first = order("NX-1", 900, 1000);
        order("NX-2", 900, 1000);
        order("NX-3", 900, 1000);

        assertThat(onlyProposal(first).orders()).extracting(Order::getOrderNumber).containsExactly("NX-1", "NX-2");
    }

    @Test
    void switchedOffNothingIsProposedNorHeldNorJoined() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        onTheMove(first, Duration.ofHours(1));
        ReflectionTestUtils.setField(service, "enabled", false);

        assertNoProposal(first);
        assertThat(service.turnOf(first)).isEqualTo(Turn.ALONE);
        assertThatThrownBy(() -> service.join(List.of(first.getId(), second.getId())))
                .isInstanceOf(JointShipmentRefused.class);
        assertThatThrownBy(() -> service.separate(List.of(first.getId()))).isInstanceOf(JointShipmentRefused.class);
    }

    @Test
    void anOrderSplitInSeveralParcelsIsNoticedWithItsReason() {
        Order heavy = order("NX-1", 2500, 1000);

        Overview o = service.overviewOf(List.of(heavy.getId()));

        assertThat(o.splits()).singleElement().satisfies(s -> {
            assertThat(s.order().getOrderNumber()).isEqualTo("NX-1");
            assertThat(s.reason()).isEqualTo(SplitReason.WEIGHT);
        });
    }

    // ---------------------------------------------------------------- la espera

    @Test
    void aReadyOrderWaitsOnlyIfAnotherCouldShareItsParcel() {
        Order first = order("NX-1", 500, 1000);
        onTheMove(first, Duration.ofHours(1));
        assertThat(service.turnOf(first)).isEqualTo(Turn.ALONE);

        order("NX-2", 500, 1000);

        assertThat(service.turnOf(first)).isEqualTo(Turn.WAIT);
    }

    @Test
    void after48HoursItLeavesOnItsOwnAndIsNoLongerProposed() {
        Order first = order("NX-1", 500, 1000);
        order("NX-2", 500, 1000);
        onTheMove(first, Duration.ofHours(48).minusMinutes(1));
        assertThat(service.turnOf(first)).isEqualTo(Turn.WAIT);

        onTheMove(first, Duration.ofHours(48).plusMinutes(1));

        assertThat(service.turnOf(first)).isEqualTo(Turn.ALONE);
        assertNoProposal(first);
    }

    @Test
    void sentSeparatelyItNeitherWaitsNorIsProposedAgain() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        onTheMove(first, Duration.ofHours(1));

        service.separate(List.of(first.getId(), second.getId()));

        assertThat(service.turnOf(first)).isEqualTo(Turn.ALONE);
        assertNoProposal(first);
        assertThat(service.overviewOf(List.of(first.getId())).joined()).isEmpty();
    }

    // ---------------------------------------------------------------- juntos

    @Test
    void joinedOrdersShipTogetherOnlyWhenAllTheGoodsAreOnTheMove() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 700, 2000);
        service.join(List.of(second.getId(), first.getId()));
        onTheMove(first, Duration.ofHours(1));
        assertThat(service.turnOf(first)).isEqualTo(Turn.WAIT);

        onTheMove(second, Duration.ofMinutes(5));

        assertThat(service.turnOf(second)).as("la guía la emite el principal").isEqualTo(Turn.WAIT);
        Turn turn = service.turnOf(first);
        assertThat(turn.kind()).isEqualTo(Kind.TOGETHER);
        assertThat(turn.order().getOrderNumber()).isEqualTo("NX-1");
        assertThat(turn.order().getItems()).hasSize(2);
        assertThat(turn.order().getSubtotalCents()).isEqualTo(3000);
        assertThat(turn.order().getTotalCents()).isEqualTo(first.getTotalCents() + second.getTotalCents());
        assertThat(turn.order().getChargedFreightCents()).isEqualTo(1200);
        assertThat(turn.order().getChargedDutyCents()).isEqualTo(600);
        // Los pedidos de verdad siguen como estaban: el compuesto no se guarda nunca.
        assertThat(first.getItems()).hasSize(1);
        assertThat(first.getSubtotalCents()).isEqualTo(1000);
        verify(orders, never()).save(any());
    }

    @Test
    void onceIssuedNobodyIssuesAgainAndTheyKnowEachOther() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        service.join(List.of(first.getId(), second.getId()));
        onTheMove(first, Duration.ofHours(1));
        onTheMove(second, Duration.ofHours(1));
        JointShipment beforeIssuing = joints.activeOf(first.getId()).orElseThrow();
        service.issued(first.getId());

        // La otra pasada ya había leído la unión como «juntada» y esperaba el cerrojo: al releer, no emite.
        joints.stale = beforeIssuing;
        assertThat(service.turnOf(first)).isEqualTo(Turn.WAIT);
        joints.stale = null;

        assertThat(service.hostOf(first.getId())).isEmpty();
        assertThat(service.hostOf(second.getId())).contains(first.getId());
        assertThat(service.sharingParcelWith(second.getId())).containsExactly(first.getId(), second.getId());
        assertThat(service.of(first.getId()).silent()).isFalse();
        assertThat(service.of(first.getId()).nameWith("NX-1")).isEqualTo("NX-1 + NX-2");
        assertThat(service.of(second.getId()).silent()).isTrue();
        assertThatThrownBy(() -> service.separate(List.of(first.getId(), second.getId())))
                .isInstanceOf(JointShipmentRefused.class);

        // Cancelar el principal con la guía ya emitida no deja sin avisos al otro.
        first.setStatus(OrderStatus.CANCELLED);
        assertThat(service.of(second.getId()).silent()).isFalse();
        assertThat(service.of(second.getId()).orderNumbers()).isEmpty();
    }

    @Test
    void beforeTheWaybillExistsTheBuyerIsToldNothing() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        service.join(List.of(first.getId(), second.getId()));

        assertThat(service.of(second.getId()).orderNumbers()).isEmpty();
        assertThat(service.sharingParcelWith(second.getId())).containsExactly(second.getId());
    }

    @Test
    void cancellingOneBeforeIssuingFreesTheRest() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        service.join(List.of(first.getId(), second.getId()));
        onTheMove(second, Duration.ofHours(1));
        first.setStatus(OrderStatus.CANCELLED);

        service.sweep();

        assertThat(joints.last().dissolveReason()).isEqualTo(JointDissolveReason.ORDER_GONE);
        assertThat(service.turnOf(second)).isEqualTo(Turn.ALONE);
        verify(staff).notifyAdmins(any(), any());
    }

    @Test
    void ifTheGoodsOfOneNeverLeaveTheUnionIsUndoneAt48Hours() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        service.join(List.of(first.getId(), second.getId()));
        onTheMove(first, Duration.ofHours(47));
        service.sweep();
        assertThat(joints.last().status()).isEqualTo(JointShipmentStatus.JOINED);

        onTheMove(first, Duration.ofHours(49));
        service.sweep();

        assertThat(joints.last().dissolveReason()).isEqualTo(JointDissolveReason.DEADLINE);
        assertThat(service.turnOf(first)).isEqualTo(Turn.ALONE);
    }

    @Test
    void ifTheyNoLongerFitWhenIssuingTheyAreSeparated() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        service.join(List.of(first.getId(), second.getId()));
        onTheMove(first, Duration.ofHours(1));
        onTheMove(second, Duration.ofHours(1));
        weigh(second, 1800);

        assertThat(service.turnOf(first)).isEqualTo(Turn.WAIT);

        assertThat(joints.last().dissolveReason()).isEqualTo(JointDissolveReason.DOES_NOT_FIT);
        assertThat(service.turnOf(first)).isEqualTo(Turn.ALONE);
    }

    @Test
    void joiningTwiceCreatesOneUnionOnly() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        List<UUID> both = List.of(first.getId(), second.getId());
        service.join(both);

        assertThatThrownBy(() -> service.join(both)).isInstanceOf(JointShipmentRefused.class);

        assertThat(joints.all).hasSize(1);
    }

    @Test
    void theDatabaseClashOfTwoSimultaneousJoinsIsAConflictNotAnError() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        joints.clash = true;

        assertThatThrownBy(() -> service.join(List.of(first.getId(), second.getId())))
                .isInstanceOf(JointShipmentRefused.class);
    }

    @Test
    void theAdministratorCanUndoAUnionBeforeItsWaybill() {
        Order first = order("NX-1", 500, 1000);
        Order second = order("NX-2", 500, 1000);
        service.join(List.of(first.getId(), second.getId()));

        service.separate(List.of(first.getId(), second.getId()));

        assertThat(joints.all.get(0).dissolveReason()).isEqualTo(JointDissolveReason.BY_ADMIN);
        assertThat(joints.last().status()).isEqualTo(JointShipmentStatus.SEPARATE);
        verify(staff, never()).notifyAdmins(any(), any());
    }

    // ---------------------------------------------------------------- apoyo

    private Proposal onlyProposal(Order of) {
        List<Proposal> found = service.overviewOf(List.of(of.getId())).proposals();
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    private void assertNoProposal(Order of) {
        assertThat(service.overviewOf(List.of(of.getId())).proposals()).isEmpty();
    }

    private void onTheMove(Order o, Duration ago) {
        goods.put(o.getId(), new JointShipmentRepository.Goods(1, true, Instant.now().minus(ago)));
    }

    private static void weigh(Order o, int grams) {
        o.getItems().get(0).setQuantity(grams);
    }

    /** Un pedido de una línea; en estas pruebas la cantidad de la línea ES su peso en gramos. */
    private Order order(String number, int grams, int subtotalCents) {
        OrderItem item = new OrderItem();
        item.setId(UUID.randomUUID());
        item.setQuantity(grams);
        Order o = Order.builder().id(UUID.randomUUID()).orderNumber(number).userId(buyer).status(OrderStatus.FORWARDED)
                .shippingCarrier("YUNEXPRESS").shippingChannelCode(CLOTHING).shippingFullName("Cliente de Prueba")
                .shippingLine1("Calle Malaga 5").shippingPostalCode("50004").shippingCity("Zaragoza")
                .shippingCountry("ES").shippingPhone("34600111222").subtotalCents(subtotalCents).shippingCents(600)
                .chargedFreightCents(600).chargedDutyCents(300).customsDutyCents(300).totalCents(subtotalCents + 900)
                .items(new ArrayList<>(List.of(item)))
                .createdAt(Instant.parse("2026-12-01T00:00:00Z").plusSeconds(stored.size())).build();
        stored.put(o.getId(), o);
        goods.put(o.getId(), new JointShipmentRepository.Goods(1, false, null));
        return o;
    }

    private static final class FakePlanner implements ParcelPlanner {

        @Override
        public Optional<ParcelPlan> planOf(Order o) {
            boolean leather = o.getItems().stream().anyMatch(i -> LEATHER.equals(i.getSkuSnapshot()));
            if (leather && CLOTHING.equals(o.getShippingChannelCode())) {
                return Optional.empty();
            }
            int grams = o.getItems().stream().mapToInt(OrderItem::getQuantity).sum();
            int value = o.getSubtotalCents();
            int parcels = grams > 2000 || value > MAX_VALUE_CENTS ? 2 : 1;
            return Optional.of(new ParcelPlan(parcels, grams, grams, value, parcels * 1000 + grams));
        }

        @Override
        public Optional<SplitReason> splitReasonOf(Order o) {
            return planOf(o).filter(p -> p.parcels() > 1).map(p -> SplitReason.WEIGHT);
        }

        @Override
        public int warehouseCents(int incomingParcels) {
            return incomingParcels > 1 ? 70 : 28;
        }

        @Override
        public String name() {
            return "YUNEXPRESS";
        }
    }

    private final class FakeJoints implements JointShipmentRepository {

        private final List<JointShipment> all = new ArrayList<>();
        /** Lo que la transacción tenía leído antes de esperar el cerrojo. */
        private JointShipment stale;
        private boolean clash;

        private JointShipment last() {
            return all.get(all.size() - 1);
        }

        @Override
        public JointShipment create(JointShipment joint) {
            if (clash) {
                throw new DataIntegrityViolationException("uq_joint_shipment_order_active");
            }
            JointShipment saved = joint.withId(UUID.randomUUID());
            all.add(saved);
            return saved;
        }

        @Override
        public void update(JointShipment joint) {
            all.replaceAll(j -> j.id().equals(joint.id()) ? joint : j);
        }

        @Override
        public Optional<JointShipment> activeOf(UUID orderId) {
            return stale != null ? Optional.of(stale) : rereadActiveOf(orderId);
        }

        @Override
        public Optional<JointShipment> rereadActiveOf(UUID orderId) {
            return all.stream().filter(j -> j.status() != JointShipmentStatus.DISSOLVED)
                    .filter(j -> j.orderIds().contains(orderId)).findFirst();
        }

        @Override
        public List<JointShipment> activeOf(Collection<UUID> orderIds) {
            return orderIds.stream().map(this::rereadActiveOf).flatMap(Optional::stream).distinct().toList();
        }

        @Override
        public List<JointShipment> withStatus(JointShipmentStatus status) {
            return all.stream().filter(j -> j.status() == status).toList();
        }

        @Override
        public List<UUID> candidatesOfTheBuyersOf(Collection<UUID> orderIds, String carrier) {
            Set<UUID> buyers = orderIds.stream().map(stored::get).filter(Objects::nonNull).map(Order::getUserId)
                    .collect(java.util.stream.Collectors.toSet());
            return stored.values().stream().filter(o -> buyers.contains(o.getUserId()))
                    .sorted(java.util.Comparator.comparing(Order::getCreatedAt)).map(Order::getId).toList();
        }

        @Override
        public Goods goodsOf(UUID orderId) {
            return goods.get(orderId);
        }
    }
}
