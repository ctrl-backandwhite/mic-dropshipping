package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.PersistenceITBase;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity.Status;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.ShipmentIncidentRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.ShipmentPhaseNoticeRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.AddressEntity;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderTrackingEventEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderJpaRepositoryAdapter;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Las tablas de la v189 contra el motor real: la fase del bulto y del hito, las incidencias (una por bulto y
 * código) y el registro de avisos por (bulto, fase).
 *
 * <p>Las dos garantías de idempotencia viven en SQL ({@code INSERT … ON CONFLICT DO NOTHING}) y es justo el
 * tipo de cosa que un repositorio simulado no puede probar: sin el índice único, el sondeo —que vuelve a ver
 * el mismo hito en cada vuelta— abriría una incidencia nueva cada minuto, y dos réplicas mandarían el mismo
 * aviso dos veces.
 */
@Tag("fulfillment")
@Tag("orders")
class ShipmentPhasesPersistenceIT extends PersistenceITBase {

    @Autowired
    ShipmentIncidentRepository incidents;
    @Autowired
    ShipmentPhaseNoticeRepository notices;
    @Autowired
    OrderShipmentRepository shipments;
    @Autowired
    OrderTrackingEventRepository events;
    @Autowired
    OrderJpaRepositoryAdapter orders;
    @Autowired
    TestEntityManager em;

    private UUID orderId;
    private UUID shipmentId;

    @BeforeEach
    void parcel() {
        AddressEntity address = em.persist(AddressEntity.builder().fullName("Ana López").line1("Calle Mayor 1")
                .city("Belgrado").postalCode("11000").country("RS").createdAt(Instant.now()).build());
        CustomerOrderEntity order = em.persist(CustomerOrderEntity.builder().orderNumber("NX-FASES-1")
                .source("PLATFORM").shippingAddress(address).status(OrderStatus.SHIPPED).subtotalCents(1200)
                .shippingCents(0).taxCents(0).customsDutyCents(0).totalCents(1200).discountCents(0).currency("USD")
                .placedAt(Instant.now()).build());
        orderId = order.getId();
        shipmentId = shipments.saveAndFlush(OrderShipmentEntity.builder().orderId(orderId).sequenceNo(1).carrier("4PX")
                .waybillNumber("WB-F1").trackingNumber("WB-F1").status("SHIPPED").weightGrams(500)
                .declaredValueCents(1200).createdAt(Instant.now()).build()).getId();
    }

    @Test
    void theParcelAndMilestonePhaseAreStoredByName() {
        OrderShipmentEntity parcel = shipments.findById(shipmentId).orElseThrow();
        parcel.setPhase("EN_ADUANA");
        shipments.saveAndFlush(parcel);
        events.saveAndFlush(OrderTrackingEventEntity.builder().orderId(orderId).shipmentId(shipmentId).status("SHIPPED")
                .description("En aduana").phase("EN_ADUANA").occurredAt(Instant.now()).build());
        em.clear();

        assertThat(shipments.findById(shipmentId).orElseThrow().getPhase()).isEqualTo("EN_ADUANA");
        assertThat(events.findByShipmentIdOrderByOccurredAtAsc(shipmentId)).singleElement()
                .satisfies(e -> assertThat(e.getPhase()).isEqualTo("EN_ADUANA"));
    }

    @Test
    void aParcelWithoutPhaseIsStillValid() {
        // Los envíos anteriores a la v189 no la tienen: la columna es nula y nada se rompe.
        assertThat(shipments.findById(shipmentId).orElseThrow().getPhase()).isNull();
    }

    @Test
    void theIncidentForTheSameParcelAndCodeIsOpenedOnlyOnce() {
        int first = open("FPX_Q_IP");
        int repeated = open("FPX_Q_IP");
        int anotherDifferentOne = open("FPX_Y_DS");

        assertThat(first).isEqualTo(1);
        assertThat(repeated).isZero();
        assertThat(anotherDifferentOne).isEqualTo(1);
        assertThat(incidents.findAll()).hasSize(2);
    }

    @Test
    void aPhaseNoticeIsReservedOnlyOncePerParcel() {
        assertThat(notices.reserve(shipmentId, "EN_ADUANA")).isEqualTo(1);
        assertThat(notices.reserve(shipmentId, "EN_ADUANA")).isZero();
        assertThat(notices.reserve(shipmentId, "EN_REPARTO")).isEqualTo(1);
    }

    @Test
    void theInboxPaginatesFiltersAndCountsTheOpenOnes() {
        open("FPX_Q_IP");
        open("FPX_Y_DS");
        ShipmentIncidentEntity closed = incidents.findAll().stream().filter(i -> i.getCode().equals("FPX_Y_DS"))
                .findFirst().orElseThrow();
        closed.setStatus(Status.RESOLVED);
        incidents.saveAndFlush(closed);

        assertThat(incidents.search(null, null, PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2);
        assertThat(incidents.search("4PX", Status.OPEN, PageRequest.of(0, 10)).getContent())
                .extracting(ShipmentIncidentEntity::getCode).containsExactly("FPX_Q_IP");
        assertThat(incidents.search("YUNEXPRESS", null, PageRequest.of(0, 10)).getTotalElements()).isZero();
        assertThat(incidents.search(null, null, PageRequest.of(0, 1)).getContent()).hasSize(1);
        List<Object[]> open = incidents.countOpenByShipmentIds(List.of(shipmentId));
        assertThat(open).hasSize(1);
        assertThat(((Number) open.get(0)[1]).intValue()).isEqualTo(1);
    }

    @Test
    void anIncidentInOurDataDoesNotCountAsAJourneyIncident() {
        incidents.openIfAbsent(shipmentId, orderId, "4PX", "FPX_Q_IP", "marca", "texto", true, Instant.now());

        assertThat(incidents.existsByShipmentIdAndStatusAndOurFaultFalse(shipmentId, Status.OPEN)).isFalse();

        incidents.openIfAbsent(shipmentId, orderId, "4PX", "FPX_Y_DS", "destruido", "texto", false, Instant.now());

        assertThat(incidents.existsByShipmentIdAndStatusAndOurFaultFalse(shipmentId, Status.OPEN)).isTrue();
    }

    /** El sondeo pregunta por estado en la base: solo los pedidos con envío en curso, no todos. */
    @Test
    void pollingOnlyFetchesOrdersWithShipmentInProgress() {
        em.persist(CustomerOrderEntity.builder().orderNumber("NX-FASES-2").source("PLATFORM")
                .shippingAddress(em.find(CustomerOrderEntity.class, orderId).getShippingAddress())
                .status(OrderStatus.DELIVERED).subtotalCents(1).shippingCents(0).taxCents(0).customsDutyCents(0)
                .totalCents(1).discountCents(0).currency("USD").placedAt(Instant.now()).build());
        em.flush();

        assertThat(orders.findIdsByStatusIn(List.of(OrderStatus.FORWARDED, OrderStatus.SHIPPED)))
                .containsExactly(orderId);
    }

    private int open(String codeText) {
        return incidents.openIfAbsent(shipmentId, orderId, "4PX", codeText, "causa", "texto", false, Instant.now());
    }
}
