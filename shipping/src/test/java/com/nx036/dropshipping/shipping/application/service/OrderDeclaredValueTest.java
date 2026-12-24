package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue.ChargedAmounts;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue.Entry;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue.Parcel;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue.Unit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El valor declarado es lo que paga el comprador SIN su propio impuesto (art. 78 de la Directiva del IVA):
 * mercancía neta + porte cobrado + derechos cobrados. Si se declara menos, YunExpress liquida el IVA de la UE
 * (y el 33,5 % de México) sobre menos de lo que se cobró, y la diferencia la pone el comercio.
 */
class OrderDeclaredValueTest {

    private static Unit u(int peso, int valor, String clave) {
        return new Unit(peso, valor, clave);
    }

    private static Entry entrada(List<List<Unit>> parcels, List<Integer> rates, int discount, int porte, int duty,
            boolean withAdditions) {
        return new Entry(parcels, rates, discount, porte, duty, withAdditions);
    }

    private static long declaredTotal(List<Parcel> parcels) {
        return parcels.stream().mapToLong(Parcel::valorCents).sum();
    }

    @Test
    void bootsOrder_declaresGoodsPlusFreightPlusDuties() {
        // NX-1796735158-7081: 795 + 1599 (porte) + 543 (derechos) = 2937. Se declaraban 795 y YunExpress
        // cobró el 21 % de 7,95 $ en vez del 21 % de 29,37 $.
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(900, 795, "A"))), null, 0, 1599, 543, true));

        assertThat(r).hasSize(1);
        assertThat(r.get(0).valorCents()).isEqualTo(2937);
        assertThat(r.get(0).lineas().get(0).unitCents()).isEqualTo(2937);
    }

    /**
     * El ejemplo del titular (19-dic-2026): 3 camisetas de 15 € con 5 € de arancel dentro de cada una, 4 € de
     * porte, España. La bolsa (15 €) cubre el arancel real (5 €) y los 10 € que sobran vuelven como
     * «descuento por tu compra», sumados al descuento del pedido. Lo declarado es lo que paga el comprador sin
     * IVA: 45 − 10 + 4 = 39, y su 21 % (8,19) es el IVA cobrado.
     */
    @Test
    void withPurchaseDiscountWhatTheBuyerPaysWithoutVatIsDeclared() {
        List<Parcel> r = OrderDeclaredValue.reparte(entrada(
                List.of(List.of(u(200, 1500, "A"), u(200, 1500, "A"), u(200, 1500, "A"))), null, 1000, 400, 0, true));

        assertThat(declaredTotal(r)).isEqualTo(3900);
        assertThat(r.get(0).de("A").unitCents()).isEqualTo(1300);
    }

    @Test
    void aCountryWithoutPrepaymentDeclaresOnlyGoodsNetOfDiscount() {
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(500, 1000, "A"), u(500, 500, "B"))), null, 150, 1599, 543, false));

        // 1500 − 150 de descuento; ni porte ni derechos.
        assertThat(declaredTotal(r)).isEqualTo(1350);
    }

    @Test
    void theDiscountIsSpreadAcrossUnitsByTheirValue() {
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(500, 1000, "A"), u(500, 500, "B"))), null, 150, 0, 0, true));

        assertThat(r.get(0).de("A").totalCents()).isEqualTo(900);
        assertThat(r.get(0).de("B").totalCents()).isEqualTo(450);
    }

    @Test
    void eachTariffLineCarriesItsDutiesInItsOwnLine() {
        // Dos partidas en el mismo bulto, 10 € de derechos: 5 € cada una, en SU línea. Si se repartieran
        // por mercancía, la línea barata declararía de menos respecto a lo que la aduana le liquida.
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(500, 1000, "A"), u(500, 200, "B"))), null, 0, 0, 1000, true));

        assertThat(r.get(0).de("A").totalCents()).isEqualTo(1500);
        assertThat(r.get(0).de("B").totalCents()).isEqualTo(700);
    }

    @Test
    void dutiesAreSplit_equallyAcrossAllTariffLinesOfAllParcels() {
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(500, 1000, "A")), List.of(u(500, 1000, "A"), u(500, 1000, "B"))),
                        null, 0, 0, 1000, true));

        // Tres partidas (A en el bulto 1, A y B en el 2): 1000 / 3 = 333,33 → 334 + 333 + 333.
        assertThat(r.get(0).de("A").totalCents()).isEqualTo(1334);
        assertThat(r.get(1).de("A").totalCents()).isEqualTo(1333);
        assertThat(r.get(1).de("B").totalCents()).isEqualTo(1333);
    }

    @Test
    void freightIsSpreadAcrossParcelsInProportionToTheirRate() {
        List<Parcel> r = OrderDeclaredValue.reparte(entrada(
                List.of(List.of(u(2000, 1000, "A")), List.of(u(100, 1000, "A"))), List.of(300, 100), 0, 800, 0, true));

        // El bulto de 2 kg paga 3 veces la tarifa del pequeño: 600 y 200, no 400 y 400.
        assertThat(r.get(0).valorCents()).isEqualTo(1600);
        assertThat(r.get(1).valorCents()).isEqualTo(1200);
    }

    @Test
    void withoutRateFreightIsSplitByWeight() {
        List<Parcel> r = OrderDeclaredValue.reparte(
                entrada(List.of(List.of(u(1500, 1000, "A")), List.of(u(500, 1000, "A"))), null, 0, 800, 0, true));

        assertThat(r.get(0).valorCents()).isEqualTo(1600);
        assertThat(r.get(1).valorCents()).isEqualTo(1200);
    }

    @Test
    void insideTheParcel_freightFollowsTheGoodsOfEachLine() {
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(500, 3000, "A"), u(500, 1000, "B"))), null, 0, 400, 0, true));

        assertThat(r.get(0).de("A").totalCents()).isEqualTo(3300);
        assertThat(r.get(0).de("B").totalCents()).isEqualTo(1100);
    }

    @Test
    void theUnitPriceRoundsUpAndNeverDeclaresLessThanCharged() {
        // 3 unidades que suman 10,00 $: 3,33 $ declararía 9,99 $ y se cobraría IVA de menos.
        List<Parcel> r = OrderDeclaredValue.reparte(
                entrada(List.of(List.of(u(100, 333, "A"), u(100, 333, "A"), u(100, 334, "A"))), null, 0, 0, 0, true));

        assertThat(r.get(0).lineas().get(0).unitCents()).isEqualTo(334);
        assertThat(r.get(0).valorCents()).isEqualTo(1002);
    }

    @Test
    void declaredSumCoversTheBaseAndExcessStaysWithinRounding() {
        List<List<Unit>> parcels = List.of(List.of(u(700, 1233, "A"), u(700, 1233, "A"), u(600, 877, "B")),
                List.of(u(1100, 2999, "C"), u(900, 15, "B"), u(100, 15, "B")), List.of(u(50, 1, "D")));
        int mercancia = 1233 * 2 + 877 + 2999 + 15 + 15 + 1;
        int discount = 333;
        int porte = 2142 - 543;
        int duty = 543;
        int base = mercancia - discount + porte + duty;

        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(parcels, List.of(500, 700, 150), discount, porte, duty, true));

        long declared = declaredTotal(r);
        long lineas = r.stream().mapToLong(b -> b.lineas().size()).sum();
        assertThat(declared).isGreaterThanOrEqualTo(base);
        // Cada línea puede subir, como mucho, (cantidad − 1) céntimos al redondear su unitario.
        assertThat(declared - base).isLessThanOrEqualTo(lineas * 2);
    }

    @Test
    void discountLargerThanTheGoodsLeavesNoNegativeAmounts() {
        List<Parcel> r = OrderDeclaredValue
                .reparte(entrada(List.of(List.of(u(500, 100, "A"))), null, 5000, 0, 0, true));

        assertThat(r.get(0).valorCents()).isZero();
    }

    @Test
    void withoutParcelsThereIsNothingToDeclare() {
        assertThat(OrderDeclaredValue.reparte(entrada(List.of(), null, 0, 100, 100, true))).isEmpty();
    }

    @Test
    void oldOrderWithoutColumns_dutyIsMinOfDutiesAndShippingAndFreightTheRest() {
        ChargedAmounts c = OrderDeclaredValue.charged(null, null, 2142, 543);
        assertThat(c.dutyCents()).isEqualTo(543);
        assertThat(c.porteCents()).isEqualTo(1599);

        // Derechos mayores que el envío cobrado (la subvención se llevó el resto): no pueden pasarse.
        ChargedAmounts capped = OrderDeclaredValue.charged(null, null, 300, 543);
        assertThat(capped.dutyCents()).isEqualTo(300);
        assertThat(capped.porteCents()).isZero();
    }

    @Test
    void aNewOrderUsesTheColumns() {
        ChargedAmounts c = OrderDeclaredValue.charged(1000, 200, 1200, 543);
        assertThat(c.porteCents()).isEqualTo(1000);
        assertThat(c.dutyCents()).isEqualTo(200);
    }

    // ── Unidades netas (19-dic-2026): lo que miden los topes y la franquicia ───────────────────────────────

    private static com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit unidad(int linea,
            int valor) {
        return new com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit(linea, 100, valor, 0, 0, 0,
                false);
    }

    @org.junit.jupiter.api.Test
    void netUnitsShareTheDiscountAndSumToGoodsMinusDiscount() {
        var netUnits = OrderDeclaredValue.netUnits(java.util.List.of(unidad(0, 1000), unidad(0, 1000), unidad(1, 1000)),
                500);

        assertThat(netUnits).extracting(u -> u.valueCents()).containsExactly(833, 833, 834);
        assertThat(netUnits.stream().mapToInt(u -> u.valueCents()).sum()).isEqualTo(3000 - 500);
        // Lo demás de la unidad no cambia: es la misma unidad con otro valor.
        assertThat(netUnits).extracting(u -> u.lineIndex()).containsExactly(0, 0, 1);
    }

    @org.junit.jupiter.api.Test
    void aDiscountLargerThanTheGoodsLeavesUnitsAtZeroWithoutNegatives() {
        var netUnits = OrderDeclaredValue.netUnits(java.util.List.of(unidad(0, 400), unidad(0, 600)), 5_000);

        assertThat(netUnits).extracting(u -> u.valueCents()).containsExactly(0, 0);
    }

    @org.junit.jupiter.api.Test
    void withoutDiscountUnitsStayTheSame() {
        var unidades = java.util.List.of(unidad(0, 1000), unidad(1, 250));

        assertThat(OrderDeclaredValue.netUnits(unidades, 0)).isEqualTo(unidades);
        assertThat(OrderDeclaredValue.netUnits(unidades, -10)).isEqualTo(unidades);
    }

    @org.junit.jupiter.api.Test
    void theLargestRemainderMatchesTheDeclarationSoChargedAndDeclaredAgree() {
        // Tres unidades distintas con un descuento que deja restos: el neto de cada una tiene que ser el mismo que el
        // que luego declara la guía, o el tope se medirá sobre una cifra y se declarará otra.
        var unidades = java.util.List.of(unidad(0, 1001), unidad(1, 777), unidad(2, 333));
        var netUnits = OrderDeclaredValue.netUnits(unidades, 501);

        var parcels = java.util.List.of(java.util.List.of(new OrderDeclaredValue.Unit(100, 1001, "A"),
                new OrderDeclaredValue.Unit(100, 777, "B"), new OrderDeclaredValue.Unit(100, 333, "C")));
        var declared = OrderDeclaredValue.reparte(new OrderDeclaredValue.Entry(parcels, null, 501, 0, 0, false)).get(0);

        assertThat(netUnits.get(0).valueCents()).isEqualTo((int) declared.de("A").totalCents());
        assertThat(netUnits.get(1).valueCents()).isEqualTo((int) declared.de("B").totalCents());
        assertThat(netUnits.get(2).valueCents()).isEqualTo((int) declared.de("C").totalCents());
    }
}
