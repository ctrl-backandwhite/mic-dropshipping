package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import com.nx036.dropshipping.shipping.application.service.SplitByDeclaredCap.Allocation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * El tope del transportista (UE: 150 EUR / 155 USD; México: 300 USD) se mide sobre el valor DECLARADO del bulto, que ya
 * incluye porte y derechos. El pedido que lo alcanza se reparte en más bultos: la compra no se bloquea.
 */
class SplitByDeclaredCapTest {

    private static final int CAP = 15_500;

    private static Unit unit(int weight, int value, String key) {
        return new Unit(0, weight, value, 0, 0, 0, false, null, key);
    }

    private static List<Unit> times(int quantity, int weight, int value, String supplier, String key) {
        List<Unit> units = new ArrayList<>();
        for (int i = 0; i < quantity; i++) {
            units.add(new Unit(0, weight, value, 0, 0, 0, false, supplier, key));
        }
        return units;
    }

    private static ValueLimitedSplit split(List<Unit> units) {
        return ValueLimitedSplit.of(units, new Limits(2000, 0, 0));
    }

    private static List<Bin> applies(List<Unit> units, int cap, int freight, int duty) {
        return SplitByDeclaredCap.applies(split(units), 0, cap, freight, duty).bins();
    }

    @Test
    void aParcelReachingTheCapWithAdditionsIsSplit() {
        // 140 $ caben por peso, pero con porte y derechos declararían 165,99 $.
        List<Unit> units = List.of(unit(900, 7000, "A"), unit(900, 7000, "B"));
        assertThat(split(units).byWeight()).hasSize(1);

        assertThat(applies(units, CAP, 1599, 1000)).hasSize(2);
    }

    @Test
    void aParcelBelowTheCapIsUntouchedAndLeavesNoLimit() {
        Allocation r = SplitByDeclaredCap.applies(split(List.of(unit(900, 5000, "A"), unit(900, 5000, "B"))), 0, CAP,
                1599, 543);

        assertThat(r.bins()).hasSize(1);
        assertThat(r.maxValueCents()).isZero();
    }

    @Test
    void withoutCapNothingIsSplit() {
        assertThat(applies(List.of(unit(900, 20000, "A"), unit(900, 20000, "B")), 0, 1599, 543)).hasSize(1);
    }

    @Test
    @DisplayName("Lo que sobra viaja junto: 20 prendas de 20 $ son 3 bultos, no uno por prenda sobrante")
    void theExcessTravelsTogether() {
        List<Bin> r = applies(times(20, 50, 2000, "S", "A"), CAP, 0, 1500);

        assertThat(r).hasSize(3);
        assertThat(r).extracting(b -> b.units().size()).containsExactly(7, 7, 6);
    }

    @Test
    @DisplayName("Un artículo que él solo pasa del tope viaja solo y se avisa a quien cobra")
    void aSingleArticleOverTheCapTravelsAlone() {
        List<Bin> r = applies(List.of(unit(500, 20000, "A"), unit(500, 3000, "B")), CAP, 0, 0);

        assertThat(r).hasSize(2);
        assertThat(SplitByDeclaredCap.reaches(r, CAP, 0, 0)).isTrue();
        assertThat(SplitByDeclaredCap.reaches(applies(List.of(unit(500, 14000, "A")), CAP, 0, 0), CAP, 0, 0)).isFalse();
        // 140 $ caben; con su porte y su arancel, no.
        assertThat(SplitByDeclaredCap.reaches(applies(List.of(unit(500, 14000, "A")), CAP, 1000, 500), CAP, 1000, 500))
                .isTrue();
    }

    @Test
    void thousandsOfParcelsAreRejectedBeforePackingThem() {
        ValueLimitedSplit huge = split(times(10_000, 1, 8_000, "S", "A"));

        org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(3),
                () -> assertThatThrownBy(() -> SplitByDeclaredCap.applies(huge, 0, CAP, 0, 0))
                        .isInstanceOf(BusinessException.class));
    }

    @Test
    void whatIsWorthNothingDoesNotKeepSplitting() {
        // 154,00 $ de mercancía y dos regalos: con un céntimo de porte por artículo sigue por debajo, y con más se para.
        List<Unit> units = List.of(unit(100, 15400, "A"), unit(100, 0, "A"), unit(100, 0, "A"));

        assertThat(applies(units, CAP, 5000, 0)).hasSizeLessThanOrEqualTo(3);
    }

    @Test
    @DisplayName("No mezcla con otro proveedor los trozos de uno partido: el almacén no sabe hacerlo")
    void aSplitSupplierIsNotMixedWithAnother() {
        List<Unit> units = new ArrayList<>(times(12, 50, 2000, "S1", "A"));
        units.addAll(times(2, 50, 2000, "S2", "B"));

        for (Bin bin : applies(units, CAP, 0, 1000)) {
            assertThat(bin.units().stream().map(Unit::group).collect(Collectors.toSet())).hasSize(1);
        }
    }

    @Test
    @DisplayName("Guardando el límite, repartir con él da los mismos bultos")
    void theLimitReproducesTheSameParcels() {
        ValueLimitedSplit split = split(times(30, 120, 1700, "S", "A"));

        Allocation r = SplitByDeclaredCap.applies(split, 0, CAP, 2400, 1600);

        assertThat(r.maxValueCents()).isPositive();
        assertThat(split.withMaxValue(r.maxValueCents())).isEqualTo(r.bins());
    }

    @Test
    void theLimitNeverGoesUpAgain() {
        ValueLimitedSplit split = split(times(4, 100, 1000, "S", "A"));

        assertThat(SplitByDeclaredCap.applies(split, 2000, CAP, 0, 0))
                .isEqualTo(new Allocation(split.withMaxValue(2000), 2000));
    }

    @Test
    @DisplayName("Carritos al azar: ni se pierde una unidad, ni un bulto pasa de 2 kg, del tope o de lo pagado")
    void randomCartsAlwaysAddUp() {
        Random random = new Random(29);
        for (int i = 0; i < 2000; i++) {
            List<Unit> units = new ArrayList<>();
            for (int line = 0; line < 1 + random.nextInt(4); line++) {
                units.addAll(times(1 + random.nextInt(9), 50 + random.nextInt(900), 100 + random.nextInt(9000),
                        "S" + random.nextInt(3), "K" + line));
            }
            int freight = random.nextInt(3000);
            int duty = random.nextInt(3000);

            List<Bin> r = applies(units, CAP, freight, duty);

            assertThat(r.stream().flatMap(b -> b.units().stream()).toList()).containsExactlyInAnyOrderElementsOf(units);
            List<OrderDeclaredValue.Parcel> declared = OrderDeclaredValue
                    .allocate(
                            new OrderDeclaredValue.Entry(
                                    r.stream()
                                            .map(b -> b.units().stream()
                                                    .map(u -> new OrderDeclaredValue.Unit(u.weightGrams(),
                                                            u.valueCents(), u.key()))
                                                    .toList())
                                            .toList(),
                                    null, 0, freight, duty, true));
            for (int b = 0; b < r.size(); b++) {
                if (r.get(b).units().size() > 1) {
                    assertThat(declared.get(b).valueCents()).isLessThan(CAP);
                    assertThat(r.get(b).spec().weightGrams()).isLessThanOrEqualTo(2000);
                }
            }
            long paid = units.stream().mapToLong(Unit::valueCents).sum() + freight + duty;
            // El unitario declarado se redondea hacia arriba: como mucho, un céntimo por unidad.
            assertThat(declared.stream().mapToLong(OrderDeclaredValue.Parcel::valueCents).sum()).isBetween(paid,
                    paid + units.size());
        }
    }

    @Test
    void theOrderOfTheUnitsDoesNotChangeHowManyParcels() {
        List<Unit> units = new ArrayList<>(times(9, 100, 3300, "S", "A"));
        units.addAll(times(5, 300, 2100, "S", "B"));
        Set<Integer> sizes = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            java.util.Collections.shuffle(units, new Random(i));
            sizes.add(applies(units, CAP, 1000, 1000).size());
        }
        assertThat(sizes).hasSize(1);
    }

    /** Revisión de seguridad (19-dic-2026): miles de unidades caras no pueden dejar el checkout pensando. */
    @Test
    void withThousandsOfExpensiveUnitsItIsRejectedSoon() {
        ValueLimitedSplit split = split(times(3000, 10, 14000, "S", "A"));

        long start = System.nanoTime();
        assertThatThrownBy(() -> SplitByDeclaredCap.applies(split, 0, CAP, 1599, 543))
                .isInstanceOf(BusinessException.class);

        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000);
    }

    @Test
    void ifNoSplitKeepsEveryParcelUnderTheCapEachArticleTravelsAlone() {
        // Porte enorme: ni de uno en uno cabe. Quien cobra lo rechaza con `reaches`.
        List<Bin> r = applies(times(5, 10, 1000, "S", "A"), CAP, 1_000_000, 0);

        assertThat(r).hasSize(5);
        assertThat(SplitByDeclaredCap.reaches(r, CAP, 1_000_000, 0)).isTrue();
    }
}
