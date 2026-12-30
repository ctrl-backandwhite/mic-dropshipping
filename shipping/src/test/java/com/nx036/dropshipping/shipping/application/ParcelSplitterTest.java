package com.nx036.dropshipping.shipping.application;

import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reparto de un pedido en los bultos que admite el canal del transportista.
 *
 * <p>El caso real que lo motiva: un pedido de 11,85 kg y 70,21 $ que el canal BPA rechazó entero porque
 * no admite más de 2 kg ni más de 24 $. Repartido en bultos que sí cumplen, el pedido sale.
 *
 * <p>Lo que se protege aquí es que <b>ningún bulto exceda los límites</b> (salvo un artículo que ya los
 * exceda por sí solo, que no se puede partir) y que no se generen bultos de más, porque cada bulto es una
 * guía y un coste de envío.
 */
class ParcelSplitterTest {

    private static Unit unit(int line, int grams, int cents) {
        return new Unit(line, grams, cents, 200, 150, 50, false);
    }

    private static List<Unit> units(int count, int grams, int cents) {
        List<Unit> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(unit(i, grams, cents));
        }
        return list;
    }

    @Test
    void withoutLimitsEverythingTravelsInOneParcel() {
        List<Bin> bins = ParcelSplitter.split(units(10, 900, 1500), new Limits(0, 0, 0));

        assertThat(bins).hasSize(1);
        assertThat(bins.get(0).spec().weightGrams()).isEqualTo(9000);
    }

    @Test
    void splitsWhenChannelWeightIsExceeded() {
        // 6 unidades de 900 g con tope de 2 kg -> caben 2 por bulto (1800 g), es decir 3 bultos.
        List<Bin> bins = ParcelSplitter.split(units(6, 900, 100), new Limits(2000, 0, 0));

        assertThat(bins).hasSize(3).allSatisfy(b -> assertThat(b.spec().weightGrams()).isLessThanOrEqualTo(2000));
    }

    @Test
    void splitsWhenDeclaredValueIsExceeded() {
        // 4 unidades de 10 $ con tope de 24 $ -> 2 por bulto.
        List<Bin> bins = ParcelSplitter.split(units(4, 100, 1000), new Limits(0, 2400, 0));

        assertThat(bins).hasSize(2).allSatisfy(b -> assertThat(b.valueCents()).isLessThanOrEqualTo(2400));
    }

    @Test
    void respectsBothLimitsAtOnce() {
        List<Unit> mixed = List.of(unit(0, 1500, 500), unit(1, 600, 2000), unit(2, 300, 300), unit(3, 1900, 100));

        List<Bin> bins = ParcelSplitter.split(mixed, new Limits(2000, 2400, 0));

        assertThat(bins).allSatisfy(b -> {
            assertThat(b.spec().weightGrams()).isLessThanOrEqualTo(2000);
            assertThat(b.valueCents()).isLessThanOrEqualTo(2400);
        });
        // Ninguna unidad se pierde por el camino.
        assertThat(bins.stream().mapToInt(b -> b.units().size()).sum()).isEqualTo(4);
    }

    @Test
    void anItemThatDoesNotFitAloneTravelsApartWithoutBlockingTheRest() {
        List<Unit> withHeavy = List.of(unit(0, 5000, 100), unit(1, 500, 100), unit(2, 500, 100));

        List<Bin> bins = ParcelSplitter.split(withHeavy, new Limits(2000, 0, 0));

        // El pesado va solo; los otros dos comparten bulto.
        assertThat(bins).hasSize(2);
        assertThat(bins.stream().anyMatch(b -> b.spec().weightGrams() == 5000)).isTrue();
        assertThat(bins.stream().anyMatch(b -> b.spec().weightGrams() == 1000)).isTrue();
    }

    @Test
    void splitNeitherLosesNorDuplicatesUnits() {
        List<Bin> bins = ParcelSplitter.split(units(17, 700, 450), new Limits(2000, 2400, 0));

        assertThat(bins.stream().mapToInt(b -> b.units().size()).sum()).isEqualTo(17);
        assertThat(bins.stream().mapToInt(b -> b.spec().weightGrams()).sum()).isEqualTo(17 * 700);
        assertThat(bins.stream().mapToInt(Bin::valueCents).sum()).isEqualTo(17 * 450);
    }

    @Test
    void unitsOfEachLineInEachParcelAreKnown() {
        List<Unit> twoLines = List.of(unit(0, 900, 100), unit(0, 900, 100), unit(1, 900, 100));

        List<Bin> bins = ParcelSplitter.split(twoLines, new Limits(2000, 0, 0));

        int totalLine0 = bins.stream().mapToInt(b -> b.quantityOfLine(0)).sum();
        int totalLine1 = bins.stream().mapToInt(b -> b.quantityOfLine(1)).sum();
        assertThat(totalLine0).isEqualTo(2);
        assertThat(totalLine1).isEqualTo(1);
    }

    @Test
    void anEmptyOrderReturnsOneParcelSoTheFlowDoesNotBreak() {
        List<Bin> bins = ParcelSplitter.split(List.of(), new Limits(2000, 2400, 0));

        assertThat(bins).hasSize(1);
        assertThat(bins.get(0).units()).isEmpty();
    }

    @Test
    void itemCountCanAlsoBeLimited() {
        List<Bin> bins = ParcelSplitter.split(units(5, 100, 100), new Limits(0, 0, 2));

        assertThat(bins).hasSize(3).allSatisfy(b -> assertThat(b.units()).hasSizeLessThanOrEqualTo(2));
    }

    @Test
    void theRealRejectedOrderCaseIsSolvedWithSeveralParcels() {
        // Pedido de 11,853 kg y 70,21 $ que BPA rechazó entero (máx 2 kg / 24 $).
        List<Unit> order = List.of(unit(0, 4000, 2500), unit(1, 300, 1200), unit(2, 300, 1200), unit(3, 7253, 3121));

        List<Bin> bins = ParcelSplitter.split(order, new Limits(2000, 2400, 0));

        assertThat(bins).isNotEmpty();
        // Los dos artículos que sí caben quedan dentro de límites; los que no, viajan solos.
        assertThat(bins.stream().filter(b -> b.spec().weightGrams() <= 2000))
                .allSatisfy(b -> assertThat(b.valueCents()).isLessThanOrEqualTo(2400));
        assertThat(bins.stream().mapToInt(b -> b.units().size()).sum()).isEqualTo(4);
    }

    // ── Peso volumétrico (19-dic-2026) ───────────────────────────────────────────────────────────

    private static final int DIVISOR = 8000;

    /** Un bolso del caso real: 350 g, 280x200x110 mm de producto, sin batería. */
    private static Unit bag(int line) {
        return new Unit(line, 350, 3000, 280, 200, 110, false);
    }

    /** Un reloj del caso real: 60 g, 120x100x80 mm, con pila. */
    private static Unit clock(int line) {
        return new Unit(line, 60, 1500, 120, 100, 80, true);
    }

    /** Tarifa medida hasta 10,5 kg facturables: lo normal en los destinos abiertos. */
    private static final Limits BY_REAL_WEIGHT = new Limits(2000, 0, 0).withVolume(DIVISOR, 10_500);

    private static Unit unit(int line, int grams, int length, int width, int height, String supplier) {
        return new Unit(line, grams, 1000, length, width, height, false, supplier, "partida-" + line);
    }

    private static List<Unit> times(int quantity, Unit unit) {
        return java.util.Collections.nCopies(quantity, unit);
    }

    private static List<Unit> together(List<Unit> some, List<Unit> others) {
        return java.util.stream.Stream.concat(some.stream(), others.stream()).toList();
    }

    @Test
    void sneakersAndTwoWatchesOf932GramsGoInOneParcel() {
        // El carrito del titular (30-dic-2026): apilados contaban 2.112 g de volumen y salía en dos paquetes.
        List<Unit> cart = together(times(1, unit(0, 700, 320, 220, 80, "A")),
                times(2, unit(1, 116, 120, 100, 80, "B")));

        List<Bin> before = ParcelSplitter.split(cart, new Limits(2000, 0, 0).withDivisor(DIVISOR));
        List<Bin> now = ParcelSplitter.split(cart, BY_REAL_WEIGHT);

        assertThat(before).as("también donde no hay tarifa por encima de 2 kg").hasSize(1);
        assertThat(now).hasSize(1);
        assertThat(now.getFirst().spec().weightGrams()).isEqualTo(932);
        // 5.632.000 + 2 x 960.000 mm3 = 944 g; con la altura en milímetros enteros, 951.
        assertThat(ParcelSplitter.billableWeight(cart, List.of(), DIVISOR)).isEqualTo(951);
    }

    @Test
    void lightAndBulkyGoesTogetherUpToTwoRealKilos() {
        // Doce bodies de 120 g: 1.440 g reales y 2.594 de volumen. Uno solo, que paga por 2.594.
        List<Unit> bodies = times(12, unit(0, 120, 240, 180, 40, "A"));

        assertThat(ParcelSplitter.split(bodies, BY_REAL_WEIGHT)).hasSize(1);
        assertThat(ParcelSplitter.billableWeight(bodies, List.of(), DIVISOR)).isEqualTo(2594);
        assertThat(ParcelSplitter.split(bodies, new Limits(2000, 0, 0).withDivisor(DIVISOR)))
                .as("sin tarifa por encima de 2 kg se sigue partiendo por volumen").hasSize(2);
    }

    @Test
    void wideningTheBaseDoesNotInventVolume() {
        // Cinco relojes: 40 cm de alto en columna. La base crece lo justo y el volumen sigue siendo el suyo, 600 g;
        // puesta de golpe en 60x40 cm contaba 2.400 g y salían dos paquetes para 300 g.
        List<Unit> watches = times(5, clock(0));

        assertThat(ParcelSplitter.billableWeight(watches, List.of(), DIVISOR)).isBetween(600, 610);
        assertThat(ParcelSplitter.split(watches, new Limits(2000, 0, 0).withDivisor(DIVISOR))).singleElement()
                .satisfies(b -> assertThat(b.spec().heightMm()).isLessThanOrEqualTo(350));
        for (int quantity = 1; quantity <= 80; quantity++) {
            assertThat(ParcelSplitter.billableWeight(times(quantity, clock(0)), List.of(), DIVISOR))
                    .as("%d relojes", quantity).isBetween(120 * quantity, 120 * quantity + 40);
        }
    }

    @Test
    void aFlatGarmentWithAWatchDoesNotPayForAir() {
        // PRO, 30-dic-2026: americana de 45x35x2 cm y reloj de 8 cm de alto. Con la base de una y el alto del otro contaba
        // 1.575 g; la prenda se dobla y el volumen es la suma, 514 g.
        List<Unit> cart = List.of(unit(0, 484, 450, 350, 20, "A"), clock(1));

        Bin parcel = ParcelSplitter.split(cart, BY_REAL_WEIGHT).getFirst();

        assertThat(ParcelSplitter.billableWeight(cart, List.of(), DIVISOR)).isBetween(544, 550);
        assertThat(parcel.spec().heightMm()).as("cabe el artículo más alto").isGreaterThanOrEqualTo(80);
        assertThat(parcel.spec().lengthMm()).isGreaterThanOrEqualTo(parcel.spec().widthMm());
    }

    @Test
    void theVolumeIsNeverMoreThanTheSumOfTheItems() {
        java.util.Random random = new java.util.Random(36);
        for (int cart = 0; cart < 5_000; cart++) {
            List<Unit> units = new java.util.ArrayList<>();
            long volume = 0;
            for (int i = 0; i < 1 + random.nextInt(8); i++) {
                Unit u = unit(i, 1, 50 + random.nextInt(400), 50 + random.nextInt(300), 10 + random.nextInt(200), "A");
                units.add(u);
                volume += (long) u.lengthMm() * u.widthMm() * u.heightMm();
            }
            // El milímetro entero de cada lado redondea hacia arriba: como mucho 40 g.
            assertThat((long) ParcelSplitter.billableWeight(units, List.of(), DIVISOR)).as("carrito %d", cart)
                    .isBetween(volume / DIVISOR, volume / DIVISOR + 40);
        }
    }

    @Test
    void twoKilosFitAndOneMoreGramDoesNot() {
        assertThat(ParcelSplitter.split(times(2, unit(0, 1000, 200, 200, 50, "A")), BY_REAL_WEIGHT)).hasSize(1);
        assertThat(ParcelSplitter.split(List.of(unit(0, 1000, 200, 200, 50, "A"), unit(1, 1001, 200, 200, 50, "A")),
                BY_REAL_WEIGHT)).hasSize(2);
    }

    @Test
    void whatDoesNotFitInTheLargestBoxOpensAnotherParcel() {
        // 40 x 32 x 12 cm y 200 g: seis llenan 92 litros y la caja máxima son 84.
        List<Unit> coats = times(6, unit(0, 200, 400, 320, 120, "A"));

        List<Bin> bins = ParcelSplitter.split(coats, BY_REAL_WEIGHT);

        assertThat(bins).hasSize(2);
        assertThat(bins).allSatisfy(b -> {
            assertThat(b.spec().lengthMm()).isLessThanOrEqualTo(600);
            assertThat(b.spec().widthMm()).isLessThanOrEqualTo(400);
            assertThat(b.spec().heightMm()).isLessThanOrEqualTo(350);
        });
    }

    @Test
    void aSupplierOverTwoKilosDoesNotMixWithAnother() {
        // El almacén no junta un trozo del paquete de un proveedor con el de otro si salen varias guías.
        List<Unit> cart = together(times(3, unit(0, 900, 200, 200, 50, "A")),
                times(1, unit(1, 100, 100, 100, 50, "B")));

        List<Bin> bins = ParcelSplitter.split(cart, BY_REAL_WEIGHT);

        assertThat(bins).hasSize(3);
        assertThat(bins).allSatisfy(b -> assertThat(b.units().stream().map(Unit::group).distinct()).hasSize(1));
    }

    /** Con artículos al azar: no se pierde nada, nadie pasa de los topes y nunca salen más paquetes que apilando. */
    @Test
    void randomCartsNeverNeedMoreParcelsThanStacking() {
        int[][] kinds = {{700, 320, 220, 80}, {593, 340, 260, 70}, {375, 320, 240, 50}, {555, 360, 280, 80},
                {77, 120, 100, 80}, {590, 380, 300, 100}, {387, 280, 200, 110}, {56, 220, 160, 30},
                {456, 400, 320, 120}, {588, 350, 270, 140}, {17, 100, 80, 30}, {1900, 300, 200, 150}};
        java.util.Random random = new java.util.Random(20261230);
        Limits limits = BY_REAL_WEIGHT.withMaxValue(15_500);
        int saved = 0;
        for (int cart = 0; cart < 20_000; cart++) {
            List<Unit> units = new java.util.ArrayList<>();
            int count = 1 + random.nextInt(12);
            for (int i = 0; i < count; i++) {
                int[] k = kinds[random.nextInt(kinds.length)];
                units.add(new Unit(i, k[0], 500 + random.nextInt(4000), k[1], k[2], k[3], false,
                        "proveedor-" + random.nextInt(4), "partida-" + random.nextInt(5)));
            }
            List<Bin> bins = ParcelSplitter.split(units, limits);

            assertThat(bins.stream().flatMap(b -> b.units().stream()).toList())
                    .containsExactlyInAnyOrderElementsOf(units);
            assertThat(bins).allSatisfy(b -> {
                assertThat(b.spec().weightGrams()).isLessThanOrEqualTo(2000);
                assertThat(b.valueCents()).isLessThanOrEqualTo(15_500);
                assertThat(ParcelSplitter.billableWeight(b.units(), List.of(), DIVISOR)).isLessThanOrEqualTo(10_500);
            });
            int stacked = ParcelSplitter.split(units, limits.withDivisor(DIVISOR)).size();
            assertThat(bins.size()).as("carrito %d", cart).isLessThanOrEqualTo(stacked);
            saved += stacked - bins.size();
        }
        assertThat(saved).isPositive();
    }

    @Test
    void withZeroDivisorSplitIsAsUsualAndOnlyLooksAtActualWeight() {
        List<Unit> cart = List.of(bag(0), bag(0), clock(1));

        assertThat(ParcelSplitter.split(cart, new Limits(2000, 0, 0))).hasSize(1);
        assertThat(ParcelSplitter.split(cart, new Limits(2000, 0, 0).withDivisor(0))).hasSize(1);
        assertThat(ParcelSplitter.split(cart, new Limits(2000, 0, 0, true))).hasSize(1);
    }

    @Test
    void aBagAndAWatchFitTogetherAsTheirVolumeIsBelowTheCap() {
        // 890 g de volumen: dentro de 2 kg.
        List<Bin> bins = ParcelSplitter.split(List.of(bag(0), clock(1)), new Limits(2000, 0, 0).withDivisor(DIVISOR));

        assertThat(bins).hasSize(1);
    }

    @Test
    void twoBagsAndTwoWatchesGoInOneParcelTheChannelQuotes() {
        // El caso del 19-dic-2026, que salía «sin canal admisible»: por volumen real son 1.785 g y hay tarifa.
        List<Unit> cart = List.of(bag(0), bag(0), clock(1), clock(1));

        assertThat(ParcelSplitter.split(cart, new Limits(2000, 0, 0).withDivisor(DIVISOR))).hasSize(1);
        assertThat(ParcelSplitter.billableWeight(cart, List.of(), DIVISOR)).isLessThanOrEqualTo(2000);
    }

    @Test
    void aUnitWithoutMeasuresAddsNoVolume() {
        // Solo cuentan las unidades con las tres medidas.
        Unit withoutMeasures = new Unit(0, 900, 100, 0, 0, 0, false);

        assertThat(ParcelSplitter.billableWeight(List.of(withoutMeasures, withoutMeasures), List.of(), DIVISOR))
                .isEqualTo(1800);
    }

    @Test
    void chargeableWeightIsTheGreaterOfActualAndVolumetric() {
        assertThat(ParcelSplitter.billableWeight(List.of(bag(0), bag(0)), List.of(clock(1)), DIVISOR)).isEqualTo(1666);
        // Un bulto denso: el real gana al volumétrico.
        Unit dense = new Unit(0, 1500, 100, 100, 100, 100, false);
        assertThat(ParcelSplitter.billableWeight(List.of(dense), List.of(), DIVISOR)).isEqualTo(1500);
    }

    @Test
    void aUnitOverVolumeAloneTravelsAloneWithoutHanging() {
        Unit huge = new Unit(0, 300, 100, 600, 500, 300, false); // 90.000.000 / 8000 = 11.250 g
        List<Bin> bins = ParcelSplitter.split(List.of(huge, bag(1)), new Limits(2000, 0, 0).withDivisor(DIVISOR));

        assertThat(bins).hasSize(2);
    }
}
