package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.service.OpsAlertService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService.IncidentView;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingIncident;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ShipmentIncidentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ShipmentIncidentEntity.Status;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ShipmentIncidentRepository;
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
    private OrderShipmentEntity bulto;

    @BeforeEach
    void preparar() {
        incidents = mock(ShipmentIncidentRepository.class);
        shipments = mock(OrderShipmentRepository.class);
        orders = mock(OrderJpaRepositoryAdapter.class);
        ops = mock(OpsAlertService.class);
        service = new ShipmentIncidentService(incidents, shipments, orders, ops);
        bulto = OrderShipmentEntity.builder().orderId(UUID.randomUUID()).sequenceNo(1).trackingNumber("TRK").build();
        bulto.setId(UUID.randomUUID());
    }

    private TrackingIncident hallazgo(String codigo) {
        return new TrackingIncident(codigo, "causa", true, "texto", Instant.parse("2026-11-04T10:00:00Z"));
    }

    @Test
    void unaIncidenciaNuevaSeAbreYAvisaAlEquipo() {
        when(incidents.openIfAbsent(any(), any(), anyString(), eq("FPX_Q_IP"), any(), any(), anyBoolean(), any()))
                .thenReturn(1);

        int abiertas = service.registra("NX-1", bulto, "4PX", List.of(hallazgo("FPX_Q_IP")));

        assertThat(abiertas).isEqualTo(1);
        verify(ops).shipmentIncident("NX-1", 1, "4PX", "FPX_Q_IP", "causa");
    }

    /** El sondeo vuelve a ver el mismo hito cada minuto: la segunda vez no abre ni avisa. */
    @Test
    void laMismaIncidenciaVistaOtraVezNoAbreNiAvisa() {
        when(incidents.openIfAbsent(any(), any(), anyString(), anyString(), any(), any(), anyBoolean(), any()))
                .thenReturn(0);

        int abiertas = service.registra("NX-1", bulto, "4PX", List.of(hallazgo("FPX_Q_IP")));

        assertThat(abiertas).isZero();
        verifyNoInteractions(ops);
    }

    @Test
    void unCodigoVacioSeIgnora() {
        service.registra("NX-1", bulto, "4PX", List.of(hallazgo(" "), hallazgo(null)));

        verify(incidents, never()).openIfAbsent(any(), any(), any(), any(), any(), any(), anyBoolean(), any());
    }

    @Test
    void unFalloAlAvisarNoDeshaceLaIncidencia() {
        when(incidents.openIfAbsent(any(), any(), anyString(), anyString(), any(), any(), anyBoolean(), any()))
                .thenReturn(1);
        doThrow(new RuntimeException("smtp")).when(ops).shipmentIncident(any(), org.mockito.ArgumentMatchers.anyInt(),
                any(), any(), any());

        assertThat(service.registra("NX-1", bulto, "4PX", List.of(hallazgo("FPX_Y_DS")))).isEqualTo(1);
    }

    @Test
    void laBandejaResuelveElPedidoYElBultoDeCadaFila() {
        ShipmentIncidentEntity fila = ShipmentIncidentEntity.builder().id(UUID.randomUUID()).shipmentId(bulto.getId())
                .orderId(bulto.getOrderId()).carrier("4PX").code("FPX_Q_IP").cause("marca").ourFault(true).build();
        when(incidents.search(eq("4PX"), eq(Status.OPEN), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(fila)));
        when(shipments.findAllById(any())).thenReturn(List.of(bulto));
        CustomerOrderEntity pedido = CustomerOrderEntity.builder().orderNumber("NX-9").build();
        pedido.setId(bulto.getOrderId());
        when(orders.findAllById(any())).thenReturn(List.of(pedido));

        Page<IncidentView> pagina = service.page(" 4px ", "open", 0, 500);

        assertThat(pagina.getContent()).singleElement().satisfies(v -> {
            assertThat(v.orderNumber()).isEqualTo("NX-9");
            assertThat(v.shipmentSequenceNo()).isEqualTo(1);
            assertThat(v.trackingNumber()).isEqualTo("TRK");
            assertThat(v.status()).isEqualTo("OPEN");
            assertThat(v.ourFault()).isTrue();
        });
        ArgumentCaptor<Pageable> paginacion = ArgumentCaptor.forClass(Pageable.class);
        verify(incidents).search(eq("4PX"), eq(Status.OPEN), paginacion.capture());
        assertThat(paginacion.getValue().getPageSize()).isEqualTo(200); // el tamaño tiene techo
    }

    @Test
    void sinFiltrosNoSeFiltraYUnEstadoDesconocidoNoRompe() {
        when(incidents.search(any(), any(), any(Pageable.class))).thenReturn(Page.empty());

        service.page(null, "lo-que-sea", -3, 0);

        ArgumentCaptor<Pageable> paginacion = ArgumentCaptor.forClass(Pageable.class);
        verify(incidents).search(eq(null), eq(null), paginacion.capture());
        assertThat(paginacion.getValue().getPageNumber()).isZero();
        assertThat(paginacion.getValue().getPageSize()).isEqualTo(25);
    }

    @Test
    void resolverCierraConNotaYQuien() {
        ShipmentIncidentEntity fila = ShipmentIncidentEntity.builder().id(UUID.randomUUID()).shipmentId(bulto.getId())
                .orderId(bulto.getOrderId()).code("FPX_Y_DS").build();
        when(incidents.findById(fila.getId())).thenReturn(Optional.of(fila));
        when(shipments.findById(bulto.getId())).thenReturn(Optional.of(bulto));

        IncidentView vista = service.resolve(fila.getId(), "reenviado", "admin-1");

        assertThat(vista.status()).isEqualTo("RESOLVED");
        assertThat(vista.note()).isEqualTo("reenviado");
        assertThat(vista.resolvedBy()).isEqualTo("admin-1");
        assertThat(fila.getResolvedAt()).isNotNull();
        verify(incidents).save(fila);
    }

    @Test
    void cerrarLaYaCerradaNoCambiaNada() {
        Instant antes = Instant.parse("2026-11-01T00:00:00Z");
        ShipmentIncidentEntity fila = ShipmentIncidentEntity.builder().id(UUID.randomUUID()).shipmentId(bulto.getId())
                .orderId(bulto.getOrderId()).code("X").status(Status.RESOLVED).resolvedAt(antes).note("antes").build();
        when(incidents.findById(fila.getId())).thenReturn(Optional.of(fila));

        service.resolve(fila.getId(), "otra", "otro");

        assertThat(fila.getNote()).isEqualTo("antes");
        assertThat(fila.getResolvedAt()).isEqualTo(antes);
        verify(incidents, never()).save(any());
    }

    @Test
    void resolverUnaQueNoExisteEsUn404() {
        UUID id = UUID.randomUUID();
        when(incidents.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolve(id, "x", "y")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void lasAbiertasPorBultoSeCuentanEnUnaSolaConsulta() {
        when(incidents.countOpenByShipmentIds(any()))
                .thenReturn(java.util.Collections.singletonList(new Object[]{bulto.getId(), 2L}));

        Map<UUID, Integer> cuentas = service.abiertasPorBulto(List.of(bulto.getId()));

        assertThat(cuentas).containsEntry(bulto.getId(), 2);
        assertThat(service.abiertasPorBulto(List.of())).isEmpty();
    }

    @Test
    void laIncidenciaDelViajeSalDeLaBase() {
        when(incidents.existsByShipmentIdAndStatusAndOurFaultFalse(bulto.getId(), Status.OPEN)).thenReturn(true);

        assertThat(service.hayIncidenciaDelViaje(bulto.getId())).isTrue();
    }
}
