package com.nx036.dropshipping.common.domain.enums;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** La escala de fases: solo avanza, salvo incidencia y devolución, que no pertenecen a ella. */
class ShipmentPhaseTest {

    @Test
    void thePhaseOnlyMovesForward() {
        assertThat(ShipmentPhase.advances(ShipmentPhase.EN_REPARTO, ShipmentPhase.EN_ADUANA))
                .isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(ShipmentPhase.advances(ShipmentPhase.EN_ADUANA, ShipmentPhase.EN_REPARTO))
                .isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(ShipmentPhase.advances(null, ShipmentPhase.EN_TRANSITO)).isEqualTo(ShipmentPhase.EN_TRANSITO);
        assertThat(ShipmentPhase.advances(ShipmentPhase.EN_TRANSITO, null)).isEqualTo(ShipmentPhase.EN_TRANSITO);
    }

    @Test
    void anIncidentCanArriveAtAnyPointAndClosesWhenTheJourneyContinues() {
        assertThat(ShipmentPhase.advances(ShipmentPhase.EN_REPARTO, ShipmentPhase.INCIDENCIA))
                .isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(ShipmentPhase.advances(ShipmentPhase.INCIDENCIA, ShipmentPhase.EN_TRANSITO))
                .isEqualTo(ShipmentPhase.EN_TRANSITO);
    }

    @Test
    void aDeliveredOrReturnedParcelNoLongerChanges() {
        assertThat(ShipmentPhase.advances(ShipmentPhase.ENTREGADO, ShipmentPhase.DEVUELTO))
                .isEqualTo(ShipmentPhase.ENTREGADO);
        assertThat(ShipmentPhase.advances(ShipmentPhase.ENTREGADO, ShipmentPhase.EN_ALMACEN))
                .isEqualTo(ShipmentPhase.ENTREGADO);
        assertThat(ShipmentPhase.advances(ShipmentPhase.DEVUELTO, ShipmentPhase.EN_REPARTO))
                .isEqualTo(ShipmentPhase.DEVUELTO);
        assertThat(ShipmentPhase.advances(ShipmentPhase.EN_REPARTO, ShipmentPhase.DEVUELTO))
                .isEqualTo(ShipmentPhase.DEVUELTO);
    }

    @Test
    void theOrderPhaseIsTheLeastAdvancedParcelUnlessReturnOrIncident() {
        assertThat(ShipmentPhase.fromOrder(List.of(ShipmentPhase.EN_REPARTO, ShipmentPhase.EN_ADUANA)))
                .isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(ShipmentPhase.fromOrder(Arrays.asList(ShipmentPhase.ENTREGADO, ShipmentPhase.INCIDENCIA)))
                .isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(ShipmentPhase.fromOrder(List.of(ShipmentPhase.INCIDENCIA, ShipmentPhase.DEVUELTO)))
                .isEqualTo(ShipmentPhase.DEVUELTO);
        assertThat(ShipmentPhase.fromOrder(Arrays.asList(null, null))).isNull();
        assertThat(ShipmentPhase.fromOrder(List.of())).isNull();
    }

    @Test
    void theBuyerIsOnlyNotifiedOfPhasesNotCoveredByTheOrderNotice() {
        assertThat(Arrays.stream(ShipmentPhase.values()).filter(ShipmentPhase::notifiesBuyer))
                .containsExactly(ShipmentPhase.EN_REPARTO, ShipmentPhase.INCIDENCIA, ShipmentPhase.DEVUELTO);
        assertThat(ShipmentPhase.ENTREGADO.eventType()).isEqualTo("ORDER_DELIVERED");
        assertThat(ShipmentPhase.EN_TRANSITO.eventType()).isEqualTo("ORDER_SHIPPED");
        assertThat(ShipmentPhase.EN_ALMACEN.eventType()).isNull();
        assertThat(ShipmentPhase.EN_ADUANA.eventType()).isNull();
        assertThat(ShipmentPhase.EN_DESTINO.eventType()).isNull();
    }

    @Test
    void eachNoticeTypeMapsBackToItsPhase() {
        assertThat(ShipmentPhase.fromEvent("ORDER_OUT_FOR_DELIVERY")).isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(ShipmentPhase.fromEvent("ORDER_PAID")).isNull();
        assertThat(ShipmentPhase.fromEvent(null)).isNull();
    }

    @Test
    void theStoredNameIsReadAndOneThatNoLongerExistsGivesNull() {
        assertThat(ShipmentPhase.fromName("EN_ADUANA")).isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(ShipmentPhase.fromName(" ")).isNull();
        assertThat(ShipmentPhase.fromName(null)).isNull();
        assertThat(ShipmentPhase.fromName("YA_NO_EXISTE")).isNull();
    }

    @Test
    void deliveredAndReturnedAreFinal() {
        assertThat(ShipmentPhase.ENTREGADO.esFinal()).isTrue();
        assertThat(ShipmentPhase.DEVUELTO.esFinal()).isTrue();
        assertThat(ShipmentPhase.EN_REPARTO.esFinal()).isFalse();
    }
}
