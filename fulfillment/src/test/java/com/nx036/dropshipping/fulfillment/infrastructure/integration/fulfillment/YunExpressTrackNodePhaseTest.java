package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Cada nodo de YunExpress declara su fase; los que no dicen nada de la fase no mueven el bulto. */
class YunExpressTrackNodePhaseTest {

    @Test
    void keyNodesDeclareTheirPhase() {
        assertThat(YunExpressTrackNode.PICKED_UP.phase()).isEqualTo(ShipmentPhase.EN_ALMACEN);
        assertThat(YunExpressTrackNode.MAIN_LINE_DEPART.phase()).isEqualTo(ShipmentPhase.EN_TRANSITO);
        assertThat(YunExpressTrackNode.CUSTOMS_PROCESSING.phase()).isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(YunExpressTrackNode.MAIN_LINE_ARRIVE.phase()).isEqualTo(ShipmentPhase.EN_DESTINO);
        assertThat(YunExpressTrackNode.DELIVERY_ATTEMPT.phase()).isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(YunExpressTrackNode.DELIVERED.phase()).isEqualTo(ShipmentPhase.ENTREGADO);
        assertThat(YunExpressTrackNode.PACKAGE_LOST.phase()).isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(YunExpressTrackNode.CUSTOMS_HOLD.phase()).isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(YunExpressTrackNode.RETURNED_TO_SENDER.phase()).isEqualTo(ShipmentPhase.DEVUELTO);
    }

    /**
     * Los dos nodos de la terminal de carga son de la CARGA AÉREA: la terminal del aeropuerto de destino recoge el
     * bulto de la aerolínea («Collected at Cargo Terminal»). Hasta el 14-dic-2026 daban «listo para recoger» y al
     * comprador le llegó «Pásate a por él con tu documento de identidad» con el paquete aún en el aeropuerto, y
     * el bulto quedaba congelado ahí: «ha llegado a tu país» y «en reparto» ya no salían.
     */
    @Test
    void theCargoTerminalMeansItReachedTheCountryNotThatItMustBePickedUp() {
        assertThat(YunExpressTrackNode.PICKUP_CARGO_TERMINAL.phase()).isEqualTo(ShipmentPhase.EN_DESTINO);
        assertThat(YunExpressTrackNode.READY_FOR_PICKUP.phase()).isEqualTo(ShipmentPhase.EN_DESTINO);
    }

    @Test
    void aNodeThatSaysNothingAboutThePhaseDoesNotMoveIt() {
        assertThat(YunExpressTrackNode.EDD.phase()).isNull();
        assertThat(YunExpressTrackNode.STATUS_UPDATED.phase()).isNull();
        assertThat(YunExpressTrackNode.TRANSIT_DELAY.phase()).isNull();
    }

    @Test
    void noDeliveredNodeDeclaresAPhaseOtherThanDelivered() {
        // Los dos mapas (estado del pedido y fase) tienen que contar la misma historia.
        for (YunExpressTrackNode node : YunExpressTrackNode.values()) {
            if (node.phase() == ShipmentPhase.ENTREGADO) {
                assertThat(node.status().name()).as(node.name()).isEqualTo("DELIVERED");
            }
            if (node.status().name().equals("DELIVERED")) {
                assertThat(node.phase()).as(node.name()).isEqualTo(ShipmentPhase.ENTREGADO);
            }
        }
    }
}
