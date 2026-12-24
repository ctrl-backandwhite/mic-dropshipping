package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.application.service.ParcelSplitter.Unit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El tope del transportista (UE: 150 EUR / 155 USD; México: 300 USD) se mide sobre el valor DECLARADO del
 * bulto, que ya incluye porte y derechos. Un bulto que con lo añadido lo alcanza se parte: nunca se bloquea
 * la compra, y el checkout cobra el porte y los 5 EUR del bulto extra.
 */
class SplitByDeclaredCapTest {

    private static Unit unidad(int peso, int valor, String clave) {
        return new Unit(0, peso, valor, 0, 0, 0, false, null, clave);
    }

    private static List<Bin> porPeso(List<Unit> unidades) {
        return ParcelSplitter.split(unidades, new Limits(2000, 0, 0));
    }

    @Test
    void aParcelReachingTheCapWithAdditionsIsSplit() {
        // Dos unidades de 140 $ caben en 2 kg (un solo bulto por peso), pero con porte y derechos declararían
        // más de 155 $ en un paquete que el transportista rechaza. Por separado, 140 + 8 + 5 = 153 $ cada una.
        List<Bin> parcels = porPeso(List.of(unidad(900, 14000, "A"), unidad(900, 14000, "B")));
        assertThat(parcels).hasSize(1);

        List<Bin> r = SplitByDeclaredCap.aplica(parcels, 15500, 0, 1599, 1000);

        assertThat(r).hasSize(2);
        assertThat(r).allSatisfy(b -> assertThat(b.units()).hasSize(1));
    }

    @Test
    void aParcelBelowTheCapIsUntouched() {
        List<Bin> parcels = porPeso(List.of(unidad(900, 5000, "A"), unidad(900, 5000, "B")));

        List<Bin> r = SplitByDeclaredCap.aplica(parcels, 15500, 0, 1599, 543);

        assertThat(r).isEqualTo(parcels);
    }

    @Test
    void withoutCapNothingIsSplit() {
        List<Bin> parcels = porPeso(List.of(unidad(900, 14000, "A"), unidad(900, 14000, "B")));

        assertThat(SplitByDeclaredCap.aplica(parcels, 0, 0, 1599, 543)).isSameAs(parcels);
    }

    @Test
    void aSingleUnitAlreadyOverTravelsAloneAndDoesNotBlock() {
        // No se puede partir un artículo: se deja en su bulto, el tope lo decide la compra, no este reparto.
        List<Bin> parcels = porPeso(List.of(unidad(900, 20000, "A")));

        List<Bin> r = SplitByDeclaredCap.aplica(parcels, 15500, 0, 1599, 543);

        assertThat(r).hasSize(1);
    }

    @Test
    void theDiscountLowersTheDeclaredValueAndAvoidsSplitting() {
        List<Bin> parcels = porPeso(List.of(unidad(900, 7000, "A"), unidad(900, 7000, "B")));
        // Sin descuento: 140 + 15,99 + 10 = 165,99 → se parte. Con 20 $ de descuento: 145,99 < 155.
        assertThat(SplitByDeclaredCap.aplica(parcels, 15500, 0, 1599, 1000)).hasSize(2);
        assertThat(SplitByDeclaredCap.aplica(parcels, 15500, 2000, 1599, 1000)).hasSize(1);
    }

    @Test
    void splitNeitherLosesNorDuplicatesUnits() {
        List<Unit> unidades = List.of(unidad(600, 6000, "A"), unidad(600, 6000, "A"), unidad(600, 6000, "B"),
                unidad(100, 100, "C"));
        List<Bin> r = SplitByDeclaredCap.aplica(porPeso(unidades), 8000, 0, 1500, 1000);

        assertThat(r.stream().mapToInt(b -> b.units().size()).sum()).isEqualTo(4);
        assertThat(r.stream().mapToInt(Bin::valueCents).sum()).isEqualTo(18100);
    }

    /**
     * Revisión de seguridad (19-dic-2026): cada vuelta del reparto recalcula el valor declarado de TODO el pedido,
     * así que con miles de unidades caras el checkout se volvía cuadrático. Se acota al tope de bultos que ya
     * existe ({@link FulfillmentRouter#MAX_PARCELS_PER_ORDER}): por encima, la cotización rechaza el pedido igual.
     */
    @Test
    void withThousandsOfExpensiveUnitsItStaysUnderTheParcelCapAndEndsSoon() {
        List<Unit> unidades = new java.util.ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            unidades.add(unidad(10, 14000, "A"));
        }
        List<Bin> parcels = porPeso(unidades);

        long start = System.nanoTime();
        List<Bin> r;
        try {
            r = SplitByDeclaredCap.aplica(parcels, 15500, 0, 1599, 543);
        } catch (com.nx036.dropshipping.common.api.exception.BusinessException rejected) {
            r = List.of();
        }
        long ms = (System.nanoTime() - start) / 1_000_000;

        assertThat(r.size()).isLessThanOrEqualTo(FulfillmentRouter.MAX_PARCELS_PER_ORDER);
        assertThat(ms).isLessThan(5_000);
    }

    /** Al tope de bultos y aún con uno por encima del valor: se rechaza, nunca se devuelve un reparto que incumple. */
    @Test
    void ifAtTheParcelCapOneIsStillOverItIsRejected() {
        List<Unit> unidades = new java.util.ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            unidades.add(unidad(10, 14000, "A"));
        }
        // Porte enorme: ningún reparto en 200 bultos deja cada uno por debajo de 155 $.
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> SplitByDeclaredCap.aplica(porPeso(unidades), 15500, 0, 10_000_000, 543))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.BusinessException.class);
    }

    @Test
    void tieBreakBetweenEqualValueUnitsIgnoresOrderAndProrationCents() {
        // Con el descuento prorrateado antes, el céntimo sobrante rompe empates de otra manera que en alpha.7. A igual valor se
        // mueve siempre la de menor lineIndex (y después la de menor clave), pase lo que pase con el orden de entrada.
        List<Unit> unordered = List.of(new Unit(2, 500, 5000, 0, 0, 0, false, null, "C"),
                new Unit(0, 500, 5000, 0, 0, 0, false, null, "A"), new Unit(1, 500, 5000, 0, 0, 0, false, null, "B"));
        List<Bin> parcels = List.of(new Bin(unordered,
                com.nx036.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec
                        .ofWeight(1500),
                15000));

        List<Bin> r = SplitByDeclaredCap.aplica(parcels, 10000, 0, 0, 0);

        assertThat(r).hasSize(3);
        assertThat(r.get(0).units().getFirst().lineIndex()).as("la que se queda es la de mayor lineIndex").isEqualTo(2);
        assertThat(r.get(1).units().getFirst().lineIndex()).isEqualTo(0);
        assertThat(r.get(2).units().getFirst().lineIndex()).isEqualTo(1);
    }
}
