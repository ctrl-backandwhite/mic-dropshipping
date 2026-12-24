package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService.IncidentView;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingIncident;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity.Status;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.ShipmentIncidentRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderJpaRepositoryAdapter;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** La bandeja de incidencias de envío: se abre una por (bulto, código), se avisa al equipo y se cierra con nota. */
class ShipmentIncidentServiceTest {

    private ShipmentIncidentRepository incidents;
    private OrderShipmentRepository shipments;
    private OrderJpaRepositoryAdapter orders;
    private OpsAlertService ops;
    private ShipmentIncidentService service;
    private OrderShipmentEntity parcel;

    @BeforeEach
    void prepare() {
        incidents = mock(ShipmentIncidentRepository.class);
        shipments = mock(OrderShipmentRepository.class);
        orders = mock(OrderJpaRepositoryAdapter.class);
        ops = mock(OpsAlertService.class);
        service = new ShipmentIncidentService(incidents, shipments, orders, ops);
        parcel = OrderShipmentEntity.builder().orderId(UUID.randomUUID()).sequenceNo(1).trackingNumber("TRK").build();
        parcel.setId(UUID.randomUUID());
    }

    private TrackingIncident finding(String codeText) {
        return new TrackingIncident(codeText, "causa", true, "texto", Instant.parse("2026-11-04T10:00:00Z"));
    }

    @Test
    void aNewIncidentIsOpenedAndNotifiesTheTeam() {
        when(incidents.openIfAbsent(any(), any(), anyString(), eq("FPX_Q_IP"), any(), any(), anyBoolean(), any()))
                .thenReturn(1);

        int open = service.register("NX-1", parcel, "4PX", List.of(finding("FPX_Q_IP")));

        assertThat(open).isEqualTo(1);
        verify(ops).shipmentIncident("NX-1", 1, "4PX", "FPX_Q_IP", "causa");
    }

    /** El sondeo vuelve a ver el mismo hito cada minuto: la segunda vez no abre ni avisa. */
    @Test
    void theSameIncidentSeenAgainNeitherOpensNorNotifies() {
        when(incidents.openIfAbsent(any(), any(), anyString(), anyString(), any(), any(), anyBoolean(), any()))
                .thenReturn(0);

        int open = service.register("NX-1", parcel, "4PX", List.of(finding("FPX_Q_IP")));

        assertThat(open).isZero();
        verifyNoInteractions(ops);
    }

    @Test
    void anEmptyCodeIsIgnored() {
        service.register("NX-1", parcel, "4PX", List.of(finding(" "), finding(null)));

        verify(incidents, never()).openIfAbsent(any(), any(), any(), any(), any(), any(), anyBoolean(), any());
    }

    @Test
    void aNotificationFailureDoesNotUndoTheIncident() {
        when(incidents.openIfAbsent(any(), any(), anyString(), anyString(), any(), any(), anyBoolean(), any()))
                .thenReturn(1);
        doThrow(new RuntimeException("smtp")).when(ops).shipmentIncident(any(), org.mockito.ArgumentMatchers.anyInt(),
                any(), any(), any());

        assertThat(service.register("NX-1", parcel, "4PX", List.of(finding("FPX_Y_DS")))).isEqualTo(1);
    }

    @Test
    void theInboxResolvesTheOrderAndParcelOfEachRow() {
        ShipmentIncidentEntity row = ShipmentIncidentEntity.builder().id(UUID.randomUUID()).shipmentId(parcel.getId())
                .orderId(parcel.getOrderId()).carrier("4PX").code("FPX_Q_IP").cause("marca").ourFault(true).build();
        when(incidents.search(eq("4PX"), eq(Status.OPEN), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(row)));
        when(shipments.findAllById(any())).thenReturn(List.of(parcel));
        CustomerOrderEntity order = CustomerOrderEntity.builder().orderNumber("NX-9").build();
        order.setId(parcel.getOrderId());
        when(orders.findAllById(any())).thenReturn(List.of(order));

        Page<IncidentView> currentPage = service.page(" 4px ", "open", 0, 500);

        assertThat(currentPage.getContent()).singleElement().satisfies(v -> {
            assertThat(v.orderNumber()).isEqualTo("NX-9");
            assertThat(v.shipmentSequenceNo()).isEqualTo(1);
            assertThat(v.trackingNumber()).isEqualTo("TRK");
            assertThat(v.status()).isEqualTo("OPEN");
            assertThat(v.ourFault()).isTrue();
        });
        ArgumentCaptor<Pageable> pagination = ArgumentCaptor.forClass(Pageable.class);
        verify(incidents).search(eq("4PX"), eq(Status.OPEN), pagination.capture());
        assertThat(pagination.getValue().getPageSize()).isEqualTo(200); // el tamaño tiene techo
    }

    @Test
    void noFiltersMeansNoFilteringAndAnUnknownStatusDoesNotBreak() {
        when(incidents.search(any(), any(), any(Pageable.class))).thenReturn(Page.empty());

        service.page(null, "lo-que-sea", -3, 0);

        ArgumentCaptor<Pageable> pagination = ArgumentCaptor.forClass(Pageable.class);
        verify(incidents).search(eq(null), eq(null), pagination.capture());
        assertThat(pagination.getValue().getPageNumber()).isZero();
        assertThat(pagination.getValue().getPageSize()).isEqualTo(25);
    }

    @Test
    void resolvingClosesWithNoteAndAuthor() {
        ShipmentIncidentEntity row = ShipmentIncidentEntity.builder().id(UUID.randomUUID()).shipmentId(parcel.getId())
                .orderId(parcel.getOrderId()).code("FPX_Y_DS").build();
        when(incidents.findById(row.getId())).thenReturn(Optional.of(row));
        when(shipments.findById(parcel.getId())).thenReturn(Optional.of(parcel));

        IncidentView view = service.resolve(row.getId(), "reenviado", "admin-1");

        assertThat(view.status()).isEqualTo("RESOLVED");
        assertThat(view.note()).isEqualTo("reenviado");
        assertThat(view.resolvedBy()).isEqualTo("admin-1");
        assertThat(row.getResolvedAt()).isNotNull();
        verify(incidents).save(row);
    }

    @Test
    void closingAnAlreadyClosedOneChangesNothing() {
        Instant before = Instant.parse("2026-11-01T00:00:00Z");
        ShipmentIncidentEntity row = ShipmentIncidentEntity.builder().id(UUID.randomUUID()).shipmentId(parcel.getId())
                .orderId(parcel.getOrderId()).code("X").status(Status.RESOLVED).resolvedAt(before).note("antes")
                .build();
        when(incidents.findById(row.getId())).thenReturn(Optional.of(row));

        service.resolve(row.getId(), "otra", "otro");

        assertThat(row.getNote()).isEqualTo("antes");
        assertThat(row.getResolvedAt()).isEqualTo(before);
        verify(incidents, never()).save(any());
    }

    @Test
    void resolvingAMissingOneIsA404() {
        UUID id = UUID.randomUUID();
        when(incidents.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolve(id, "x", "y")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void openOnesPerParcelAreCountedInASingleQuery() {
        when(incidents.countOpenByShipmentIds(any()))
                .thenReturn(java.util.Collections.singletonList(new Object[]{parcel.getId(), 2L}));

        Map<UUID, Integer> accounts = service.openByParcel(List.of(parcel.getId()));

        assertThat(accounts).containsEntry(parcel.getId(), 2);
        assertThat(service.openByParcel(List.of())).isEmpty();
    }

    @Test
    void theJourneyIncidentComesFromTheDatabase() {
        when(incidents.existsByShipmentIdAndStatusAndOurFaultFalse(parcel.getId(), Status.OPEN)).thenReturn(true);

        assertThat(service.hasTransitIncident(parcel.getId())).isTrue();
    }
}
