package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Cada nodo de YunExpress declara su fase; los que no dicen nada de la fase no mueven el bulto. */
class YunExpressTrackNodePhaseTest {

    @Test
    void losNodosClaveDeclaranSuFase() {
        assertThat(YunExpressTrackNode.PICKED_UP.phase()).isEqualTo(ShipmentPhase.EN_ALMACEN);
        assertThat(YunExpressTrackNode.MAIN_LINE_DEPART.phase()).isEqualTo(ShipmentPhase.EN_TRANSITO);
        assertThat(YunExpressTrackNode.CUSTOMS_PROCESSING.phase()).isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(YunExpressTrackNode.MAIN_LINE_ARRIVE.phase()).isEqualTo(ShipmentPhase.EN_DESTINO);
        assertThat(YunExpressTrackNode.DELIVERY_ATTEMPT.phase()).isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(YunExpressTrackNode.READY_FOR_PICKUP.phase()).isEqualTo(ShipmentPhase.LISTO_PARA_RECOGER);
        assertThat(YunExpressTrackNode.DELIVERED.phase()).isEqualTo(ShipmentPhase.ENTREGADO);
        assertThat(YunExpressTrackNode.PACKAGE_LOST.phase()).isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(YunExpressTrackNode.CUSTOMS_HOLD.phase()).isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(YunExpressTrackNode.RETURNED_TO_SENDER.phase()).isEqualTo(ShipmentPhase.DEVUELTO);
    }

    @Test
    void unNodoQueNoDiceNadaDeLaFaseNoLaMueve() {
        assertThat(YunExpressTrackNode.EDD.phase()).isNull();
        assertThat(YunExpressTrackNode.STATUS_UPDATED.phase()).isNull();
        assertThat(YunExpressTrackNode.TRANSIT_DELAY.phase()).isNull();
    }

    @Test
    void ningunNodoEntregadoDeclaraOtraFaseQueEntregado() {
        // Los dos mapas (estado del pedido y fase) tienen que contar la misma historia.
        for (YunExpressTrackNode nodo : YunExpressTrackNode.values()) {
            if (nodo.phase() == ShipmentPhase.ENTREGADO) {
                assertThat(nodo.status().name()).as(nodo.name()).isEqualTo("DELIVERED");
            }
            if (nodo.status().name().equals("DELIVERED")) {
                assertThat(nodo.phase()).as(nodo.name()).isEqualTo(ShipmentPhase.ENTREGADO);
            }
        }
    }
}
