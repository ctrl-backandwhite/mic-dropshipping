package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Bin;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Limits;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit;
import com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El reparto por clase: la mercancía con batería y la general nunca comparten bulto.
 *
 * <p>Es la función pura que cuentan IGUAL la cotización, la aduana y la emisión de guías. Si dos de ellas
 * contaran bultos distintos, el derecho por partida y bulto cobrado no sería el liquidado.
 */
class RepartoPorClaseTest {

    private static final Limits LIMITES = new Limits(2000, 0, 0).conDivisor(8000);

    private static Unit bolso(int linea) {
        return new Unit(linea, 350, 3000, 280, 200, 110, false);
    }

    private static Unit reloj(int linea) {
        return new Unit(linea, 60, 1500, 120, 100, 80, true);
    }

    @Test
    void losBolsosYLosRelojesNuncaVanEnElMismoBulto() {
        List<Bin> bultos = RepartoPorClase.reparte(List.of(reloj(1), bolso(0), reloj(1), bolso(0)), LIMITES, LIMITES);

        assertThat(bultos).hasSize(2);
        assertThat(bultos).allSatisfy(b -> assertThat(b.units().stream().map(Unit::withBattery).distinct()).hasSize(1));
    }

    @Test
    void elOrdenEsFijoPrimeroLosGeneralesYLuegoLosDeBateria() {
        // Qué se rompería: el sequenceNo de cada guía sale de la posición del bulto. Si el orden dependiera del
        // orden de entrada de las unidades, un reintento tras un fallo a mitad podría pedir otra vez una guía ya
        // emitida (pagada) con otro contenido.
        List<Bin> unoDeOrden = RepartoPorClase.reparte(List.of(reloj(1), bolso(0)), LIMITES, LIMITES);
        List<Bin> otroOrden = RepartoPorClase.reparte(List.of(bolso(0), reloj(1)), LIMITES, LIMITES);

        assertThat(unoDeOrden).extracting(RepartoPorClase::claseDe).containsExactly(ClaseDeBulto.GENERAL,
                ClaseDeBulto.BATERIA);
        assertThat(otroOrden).extracting(RepartoPorClase::claseDe).containsExactly(ClaseDeBulto.GENERAL,
                ClaseDeBulto.BATERIA);
        assertThat(unoDeOrden.get(0).spec()).isEqualTo(otroOrden.get(0).spec());
        assertThat(unoDeOrden.get(1).spec()).isEqualTo(otroOrden.get(1).spec());
    }

    @Test
    void cadaClaseSeRepartePorLosLimitesDeSuPropioCanal() {
        // Los bolsos van por una línea de 12000 (cabe todo en un bulto) y los relojes por una de 8000 con tope
        // de 100 g: cada clase respeta SU canal.
        Limits anchos = new Limits(2000, 0, 0).conDivisor(12000);
        Limits estrechos = new Limits(100, 0, 0);
        List<Bin> bultos = RepartoPorClase.reparte(List.of(bolso(0), bolso(0), reloj(1), reloj(1)), anchos, estrechos);

        assertThat(bultos.stream().filter(b -> RepartoPorClase.claseDe(b) == ClaseDeBulto.GENERAL)).hasSize(1);
        assertThat(bultos.stream().filter(b -> RepartoPorClase.claseDe(b) == ClaseDeBulto.BATERIA)).hasSize(2);
    }

    @Test
    void conUnaSolaClaseEsElRepartoDeSiempre() {
        List<Unit> soloBolsos = new ArrayList<>(List.of(bolso(0), bolso(0), bolso(0)));

        assertThat(RepartoPorClase.reparte(soloBolsos, LIMITES, LIMITES).stream().map(Bin::spec).toList())
                .isEqualTo(ParcelSplitter.split(soloBolsos, LIMITES).stream().map(Bin::spec).toList());
        assertThat(RepartoPorClase.hayMezcla(soloBolsos)).isFalse();
    }

    @Test
    void sinUnidadesDevuelveElBultoVacioComoElSplitter() {
        assertThat(RepartoPorClase.reparte(List.of(), LIMITES, LIMITES)).hasSize(1);
        assertThat(RepartoPorClase.hayMezcla(List.of())).isFalse();
    }

    @Test
    void hayMezclaSoloSiEstanLasDosClases() {
        assertThat(RepartoPorClase.hayMezcla(List.of(bolso(0), reloj(1)))).isTrue();
        assertThat(RepartoPorClase.hayMezcla(List.of(reloj(1), reloj(1)))).isFalse();
    }

    @Test
    void laClaseDeUnBultoSigueALaBateria() {
        assertThat(RepartoPorClase.claseDe(true)).isEqualTo(ClaseDeBulto.BATERIA);
        assertThat(RepartoPorClase.claseDe(false)).isEqualTo(ClaseDeBulto.GENERAL);
    }
}
