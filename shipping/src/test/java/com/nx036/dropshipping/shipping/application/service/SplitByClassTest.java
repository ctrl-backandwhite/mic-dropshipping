package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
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
class SplitByClassTest {

    private static final Limits LIMITS = new Limits(2000, 0, 0).withDivisor(8000);

    private static Unit bag(int line) {
        return new Unit(line, 350, 3000, 280, 200, 110, false);
    }

    private static Unit clock(int line) {
        return new Unit(line, 60, 1500, 120, 100, 80, true);
    }

    @Test
    void bagsAndWatchesNeverGoInTheSameParcel() {
        List<Bin> parcels = SplitByClass.allocate(List.of(clock(1), bag(0), clock(1), bag(0)), LIMITS, LIMITS);

        assertThat(parcels).hasSize(2);
        assertThat(parcels)
                .allSatisfy(b -> assertThat(b.units().stream().map(Unit::withBattery).distinct()).hasSize(1));
    }

    @Test
    void theOrderIsFixedGeneralFirstThenBattery() {
        // Qué se rompería: el sequenceNo de cada guía sale de la posición del bulto. Si el orden dependiera del
        // orden de entrada de las unidades, un reintento tras un fallo a mitad podría pedir otra vez una guía ya
        // emitida (pagada) con otro contenido.
        List<Bin> oneOrder = SplitByClass.allocate(List.of(clock(1), bag(0)), LIMITS, LIMITS);
        List<Bin> anotherOrder = SplitByClass.allocate(List.of(bag(0), clock(1)), LIMITS, LIMITS);

        assertThat(oneOrder).extracting(SplitByClass::classOf).containsExactly(ParcelClass.GENERAL,
                ParcelClass.BATERIA);
        assertThat(anotherOrder).extracting(SplitByClass::classOf).containsExactly(ParcelClass.GENERAL,
                ParcelClass.BATERIA);
        assertThat(oneOrder.get(0).spec()).isEqualTo(anotherOrder.get(0).spec());
        assertThat(oneOrder.get(1).spec()).isEqualTo(anotherOrder.get(1).spec());
    }

    @Test
    void eachClassIsSplitByTheLimitsOfItsOwnChannel() {
        // Los bolsos van por una línea de 12000 (cabe todo en un bulto) y los relojes por una de 8000 con tope
        // de 100 g: cada clase respeta SU canal.
        Limits wide = new Limits(2000, 0, 0).withDivisor(12000);
        Limits narrow = new Limits(100, 0, 0);
        List<Bin> parcels = SplitByClass.allocate(List.of(bag(0), bag(0), clock(1), clock(1)), wide, narrow);

        assertThat(parcels.stream().filter(b -> SplitByClass.classOf(b) == ParcelClass.GENERAL)).hasSize(1);
        assertThat(parcels.stream().filter(b -> SplitByClass.classOf(b) == ParcelClass.BATERIA)).hasSize(2);
    }

    @Test
    void withASingleClassItIsTheUsualSplit() {
        List<Unit> onlyBags = new ArrayList<>(List.of(bag(0), bag(0), bag(0)));

        assertThat(SplitByClass.allocate(onlyBags, LIMITS, LIMITS).stream().map(Bin::spec).toList())
                .isEqualTo(ParcelSplitter.split(onlyBags, LIMITS).stream().map(Bin::spec).toList());
        assertThat(SplitByClass.hasMix(onlyBags)).isFalse();
    }

    @Test
    void withoutUnitsReturnsTheEmptyParcelLikeTheSplitter() {
        assertThat(SplitByClass.allocate(List.of(), LIMITS, LIMITS)).hasSize(1);
        assertThat(SplitByClass.hasMix(List.of())).isFalse();
    }

    @Test
    void thereIsAMixOnlyIfBothClassesArePresent() {
        assertThat(SplitByClass.hasMix(List.of(bag(0), clock(1)))).isTrue();
        assertThat(SplitByClass.hasMix(List.of(clock(1), clock(1)))).isFalse();
    }

    @Test
    void theClassOfAParcelFollowsTheBattery() {
        assertThat(SplitByClass.classOf(true)).isEqualTo(ParcelClass.BATERIA);
        assertThat(SplitByClass.classOf(false)).isEqualTo(ParcelClass.GENERAL);
    }
}
