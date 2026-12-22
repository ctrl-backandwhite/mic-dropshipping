package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.OrderEmailService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService;
import com.nexaplatform.dropshipping.application.service.ShipmentPhaseNotifier;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ShipmentPhaseNoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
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

/**
 * Un aviso por (bulto, fase): el registro de la base es lo que lo garantiza y el correo, el buzón y el push
 * salen juntos o no salen.
 */
class ShipmentPhaseNotifierTest {

    private ShipmentPhaseNoticeRepository notices;
    private ShipmentIncidentService incidents;
    private OrderEmailService email;
    private NotificationUseCase inApp;
    private ShipmentPhaseNotifier notifier;
    private Order order;
    private OrderShipmentEntity bulto;

    @BeforeEach
    void preparar() {
        notices = mock(ShipmentPhaseNoticeRepository.class);
        incidents = mock(ShipmentIncidentService.class);
        email = mock(OrderEmailService.class);
        inApp = mock(NotificationUseCase.class);
        UserRepository users = mock(UserRepository.class);
        notifier = new ShipmentPhaseNotifier(notices, incidents, users, email, inApp);

        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1");
        order.setUserId(UUID.randomUUID());
        bulto = OrderShipmentEntity.builder().orderId(order.getId()).sequenceNo(2).trackingNumber("TRK-2").build();
        bulto.setId(UUID.randomUUID());
        when(users.getById(order.getUserId()))
                .thenReturn(User.builder().id(order.getUserId()).email("a@b.c").language("fr").build());
        when(notices.reserve(any(), anyString())).thenReturn(1);
    }

    @Test
    void laPrimeraVezQueUnBultoLlegaAUnaFaseSeAvisaPorLosTresCanales() {
        boolean avisado = notifier.avisa(order, bulto, ShipmentPhase.EN_REPARTO, 3, true);

        assertThat(avisado).isTrue();
        verify(email).shipmentPhase(order, "a@b.c", "fr", ShipmentPhase.EN_REPARTO, "TRK-2", "Colis 2 sur 3", true);
        verify(inApp).orderShipmentPhase(order.getUserId(), order.getId(), "NX-1", ShipmentPhase.EN_REPARTO, "fr",
                true);
    }

    /** La segunda réplica (o el botón del panel) llega con la fase ya reservada: no puede avisar otra vez. */
    @Test
    void siLaFaseYaEstabaReservadaNoSeAvisaOtraVez() {
        when(notices.reserve(bulto.getId(), "EN_REPARTO")).thenReturn(0);

        assertThat(notifier.avisa(order, bulto, ShipmentPhase.EN_REPARTO, 1, false)).isFalse();

        verifyNoInteractions(email, inApp);
    }

    @Test
    void unPaqueteEntregadoDeVariosAvisaPorCorreoYEnElBuzonConSuNumero() {
        assertThat(notifier.avisaBultoEntregado(order, bulto, 3)).isTrue();

        verify(notices).reserve(bulto.getId(), "ENTREGADO");
        verify(email).parcelDelivered(order, "a@b.c", "fr", "Colis 2 sur 3", "TRK-2");
        verify(inApp).orderParcelDelivered(order.getUserId(), order.getId(), "NX-1", 2, 3, "fr");
    }

    /** Dos réplicas o el botón del panel: el registro de la base impide el segundo correo del mismo paquete. */
    @Test
    void unPaqueteEntregadoYaAvisadoNoSeAvisaOtraVez() {
        when(notices.reserve(bulto.getId(), "ENTREGADO")).thenReturn(0);

        assertThat(notifier.avisaBultoEntregado(order, bulto, 3)).isFalse();

        verifyNoInteractions(email, inApp);
    }

    @Test
    void conUnSoloPaqueteNoHayAvisoPorPaquete() {
        assertThat(notifier.avisaBultoEntregado(order, bulto, 1)).isFalse();

        verifyNoInteractions(notices, email, inApp);
    }

    @Test
    void conUnSoloBultoElAvisoNoDiceElNumeroDePaquete() {
        notifier.avisa(order, bulto, ShipmentPhase.EN_REPARTO, 1, false);

        verify(email).shipmentPhase(order, "a@b.c", "fr", ShipmentPhase.EN_REPARTO, "TRK-2", null, false);
    }

    @Test
    void lasFasesQueNoSonEsencialesNoSeAvisan() {
        for (ShipmentPhase fase : new ShipmentPhase[]{ShipmentPhase.EN_ALMACEN, ShipmentPhase.EN_TRANSITO,
                ShipmentPhase.EN_ADUANA, ShipmentPhase.EN_DESTINO, ShipmentPhase.ENTREGADO}) {
            assertThat(notifier.avisa(order, bulto, fase, 1, false)).isFalse();
        }
        assertThat(notifier.avisa(order, bulto, null, 1, false)).isFalse();
        verifyNoInteractions(notices, email, inApp);
    }

    @Test
    void unPedidoSinCompradorNoAvisa() {
        order.setUserId(null);

        assertThat(notifier.avisa(order, bulto, ShipmentPhase.EN_REPARTO, 1, false)).isFalse();

        verifyNoInteractions(notices, email, inApp);
    }

    /**
     * «La aduana ha retenido tu pedido por infracción de marca» no es un aviso de envío: una incidencia que
     * solo es de NUESTROS datos la ve el equipo, no el comprador.
     */
    @Test
    void unaIncidenciaSoloDeNuestrosDatosNoSeLeCuentaAlComprador() {
        when(incidents.hayIncidenciaDelViaje(bulto.getId())).thenReturn(false);

        assertThat(notifier.avisa(order, bulto, ShipmentPhase.INCIDENCIA, 1, false)).isFalse();

        verify(notices, never()).reserve(any(), anyString());
        verifyNoInteractions(email, inApp);
    }

    @Test
    void unaIncidenciaDelViajeSiSeAvisa() {
        when(incidents.hayIncidenciaDelViaje(bulto.getId())).thenReturn(true);

        assertThat(notifier.avisa(order, bulto, ShipmentPhase.INCIDENCIA, 1, false)).isTrue();

        verify(inApp).orderShipmentPhase(eq(order.getUserId()), eq(order.getId()), eq("NX-1"),
                eq(ShipmentPhase.INCIDENCIA), eq("fr"), anyBoolean());
    }

    /** Un fallo del correo no puede dejar sin buzón ni tumbar el sondeo: cada canal va por su lado. */
    @Test
    void siUnCanalFallaLosDemasSiSalen() {
        doThrow(new RuntimeException("cola caída")).when(email).shipmentPhase(any(), any(), any(), any(), any(), any(),
                anyBoolean());

        assertThat(notifier.avisa(order, bulto, ShipmentPhase.EN_REPARTO, 1, false)).isTrue();

        verify(inApp).orderShipmentPhase(any(), any(), any(), eq(ShipmentPhase.EN_REPARTO), any(), anyBoolean());
    }

    @Test
    void siFallaElBuzonElCorreoYaSalio() {
        doThrow(new RuntimeException("bd")).when(inApp).orderShipmentPhase(any(), any(), any(), any(), any(),
                anyBoolean());

        assertThat(notifier.avisa(order, bulto, ShipmentPhase.EN_REPARTO, 1, false)).isTrue();

        verify(email).shipmentPhase(any(), any(), any(), eq(ShipmentPhase.EN_REPARTO), any(), any(), anyBoolean());
        verify(email, org.mockito.Mockito.times(1)).shipmentPhase(any(), any(), any(), any(), any(), any(),
                anyBoolean());
        verify(inApp, org.mockito.Mockito.times(1)).orderShipmentPhase(any(), any(), any(), any(), any(), anyBoolean());
        verify(email, never()).shipmentPhase(any(), any(), any(), any(), any(), any(), eq(true));
    }
}
