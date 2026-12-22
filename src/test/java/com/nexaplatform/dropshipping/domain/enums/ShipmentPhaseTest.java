package com.nexaplatform.dropshipping.domain.enums;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** La escala de fases: solo avanza, salvo incidencia y devolución, que no pertenecen a ella. */
class ShipmentPhaseTest {

    @Test
    void laFaseSoloAvanza() {
        assertThat(ShipmentPhase.avanza(ShipmentPhase.EN_REPARTO, ShipmentPhase.EN_ADUANA))
                .isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(ShipmentPhase.avanza(ShipmentPhase.EN_ADUANA, ShipmentPhase.EN_REPARTO))
                .isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(ShipmentPhase.avanza(null, ShipmentPhase.EN_TRANSITO)).isEqualTo(ShipmentPhase.EN_TRANSITO);
        assertThat(ShipmentPhase.avanza(ShipmentPhase.EN_TRANSITO, null)).isEqualTo(ShipmentPhase.EN_TRANSITO);
    }

    @Test
    void unaIncidenciaPuedeLlegarEnCualquierPuntoYSeCierraAlSeguirElViaje() {
        assertThat(ShipmentPhase.avanza(ShipmentPhase.EN_REPARTO, ShipmentPhase.INCIDENCIA))
                .isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(ShipmentPhase.avanza(ShipmentPhase.INCIDENCIA, ShipmentPhase.EN_TRANSITO))
                .isEqualTo(ShipmentPhase.EN_TRANSITO);
    }

    @Test
    void unBultoEntregadoODevueltoYaNoCambia() {
        assertThat(ShipmentPhase.avanza(ShipmentPhase.ENTREGADO, ShipmentPhase.DEVUELTO))
                .isEqualTo(ShipmentPhase.ENTREGADO);
        assertThat(ShipmentPhase.avanza(ShipmentPhase.ENTREGADO, ShipmentPhase.EN_ALMACEN))
                .isEqualTo(ShipmentPhase.ENTREGADO);
        assertThat(ShipmentPhase.avanza(ShipmentPhase.DEVUELTO, ShipmentPhase.EN_REPARTO))
                .isEqualTo(ShipmentPhase.DEVUELTO);
        assertThat(ShipmentPhase.avanza(ShipmentPhase.EN_REPARTO, ShipmentPhase.DEVUELTO))
                .isEqualTo(ShipmentPhase.DEVUELTO);
    }

    @Test
    void laFaseDelPedidoEsLaDelBultoMenosAvanzadoSalvoDevolucionOIncidencia() {
        assertThat(ShipmentPhase.delPedido(List.of(ShipmentPhase.EN_REPARTO, ShipmentPhase.EN_ADUANA)))
                .isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(ShipmentPhase.delPedido(Arrays.asList(ShipmentPhase.ENTREGADO, ShipmentPhase.INCIDENCIA)))
                .isEqualTo(ShipmentPhase.INCIDENCIA);
        assertThat(ShipmentPhase.delPedido(List.of(ShipmentPhase.INCIDENCIA, ShipmentPhase.DEVUELTO)))
                .isEqualTo(ShipmentPhase.DEVUELTO);
        assertThat(ShipmentPhase.delPedido(Arrays.asList(null, null))).isNull();
        assertThat(ShipmentPhase.delPedido(List.of())).isNull();
    }

    @Test
    void soloSeAvisaAlCompradorDeLasFasesQueNoCubreElAvisoDelPedido() {
        assertThat(Arrays.stream(ShipmentPhase.values()).filter(ShipmentPhase::avisaAlComprador))
                .containsExactly(ShipmentPhase.EN_REPARTO, ShipmentPhase.INCIDENCIA, ShipmentPhase.DEVUELTO);
        assertThat(ShipmentPhase.ENTREGADO.eventType()).isEqualTo("ORDER_DELIVERED");
        assertThat(ShipmentPhase.EN_TRANSITO.eventType()).isEqualTo("ORDER_SHIPPED");
        assertThat(ShipmentPhase.EN_ALMACEN.eventType()).isNull();
        assertThat(ShipmentPhase.EN_ADUANA.eventType()).isNull();
        assertThat(ShipmentPhase.EN_DESTINO.eventType()).isNull();
    }

    @Test
    void cadaTipoDeAvisoVuelveASuFase() {
        assertThat(ShipmentPhase.deEvento("ORDER_OUT_FOR_DELIVERY")).isEqualTo(ShipmentPhase.EN_REPARTO);
        assertThat(ShipmentPhase.deEvento("ORDER_PAID")).isNull();
        assertThat(ShipmentPhase.deEvento(null)).isNull();
    }

    @Test
    void elNombreGuardadoSeLeeYUnoQueYaNoExisteDaNulo() {
        assertThat(ShipmentPhase.deNombre("EN_ADUANA")).isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(ShipmentPhase.deNombre(" ")).isNull();
        assertThat(ShipmentPhase.deNombre(null)).isNull();
        assertThat(ShipmentPhase.deNombre("YA_NO_EXISTE")).isNull();
    }

    @Test
    void entregadoYDevueltoSonFinales() {
        assertThat(ShipmentPhase.ENTREGADO.esFinal()).isTrue();
        assertThat(ShipmentPhase.DEVUELTO.esFinal()).isTrue();
        assertThat(ShipmentPhase.EN_REPARTO.esFinal()).isFalse();
    }
}
