package com.nx036.dropshipping.orders.application;

import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.orders.application.service.OrderAmounts;
import com.nx036.dropshipping.orders.application.service.OrderAmounts.Breakdown;
import com.nx036.dropshipping.orders.application.service.OrderAmounts.Charge;
import com.nx036.dropshipping.orders.application.service.OrderAmounts.ChargedLine;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** La cuenta del pedido con el IVA dentro: lo que se ve suma el total y el total es lo que se cobra. */
@DisplayName("El pedido lleva el IVA dentro de cada importe")
class SaleTaxInOrderAmountsTest {

    private static final SaleTax SPAIN = SaleTax.includedAt(2100);
    private static final SaleTax COLOMBIA = SaleTax.onDeliveryAt(1900);

    private final CurrencyRateService currency = mock(CurrencyRateService.class);
    private final OrderAmounts amounts = new OrderAmounts(currency);

    @BeforeEach
    void euroAtNinetyTwo() {
        when(currency.decimalsOf(anyString())).thenReturn(2);
        when(currency.usdTo(any(BigDecimal.class), anyString())).thenAnswer(i -> "USD".equals(i.getArgument(1))
                ? i.getArgument(0)
                : i.<BigDecimal>getArgument(0).multiply(new BigDecimal("0.92")).setScale(2, RoundingMode.HALF_UP));
    }

    private static Charge charge(int discount, int shipping, int duty, SaleTax saleTax, ChargedLine... lines) {
        int subtotal = 0;
        for (ChargedLine line : lines) {
            subtotal += Math.toIntExact(line.unitPriceCents() * line.quantity());
        }
        return new Charge(List.of(lines), subtotal, discount, 0, shipping, duty, 0, saleTax);
    }

    private static void addsUp(Breakdown b) {
        assertThat(b.subtotal().subtract(b.discount()).add(b.shipping()).add(b.customsDuty()).add(b.tax()))
                .isEqualByComparingTo(b.total());
    }

    @Test
    @DisplayName("10,00 de producto y 5,00 de envío por cubrir son 12,10 y 6,05: no hay IVA que sumar")
    void everyAmountCarriesItsOwnTax() {
        Charge charge = charge(0, 500, 0, SPAIN, new ChargedLine(1000, 1));

        Breakdown b = amounts.of(charge, "USD");

        assertThat(b.subtotal()).isEqualByComparingTo("12.10");
        assertThat(b.shipping()).isEqualByComparingTo("6.05");
        assertThat(b.tax()).isZero();
        assertThat(b.total()).isEqualByComparingTo("18.15");
        assertThat(b.estimatedTax()).isZero();
        assertThat(charge.totalCents()).isEqualTo(1815);
        assertThat(charge.chargedTaxCents()).isEqualTo(315);
        addsUp(b);
    }

    @Test
    @DisplayName("Envío cubierto entero: el comprador paga solo el producto")
    void coveredShippingStaysAtZero() {
        Breakdown b = amounts.of(charge(0, 0, 0, SPAIN, new ChargedLine(1000, 1)), "USD");

        assertThat(b.shipping()).isZero();
        assertThat(b.total()).isEqualByComparingTo("12.10");
    }

    @Test
    @DisplayName("El arancel por cubrir sale aparte del envío, los dos con su IVA")
    void dutyIsShownApartFromShipping() {
        Breakdown b = amounts.of(charge(0, 800, 300, SPAIN, new ChargedLine(1000, 1)), "USD");

        assertThat(b.customsDuty()).isEqualByComparingTo("3.63");
        assertThat(b.shipping()).isEqualByComparingTo("6.05");
        addsUp(b);
    }

    @Test
    @DisplayName("Varias unidades: el IVA se redondea una vez por línea, no por unidad")
    void taxIsRoundedOncePerLine() {
        Charge charge = charge(0, 0, 0, SPAIN, new ChargedLine(15, 100));

        // 15,00 $ + 21 % = 18,15 $. Por unidad serían 0,18 × 100 = 18,00 $.
        assertThat(charge.totalCents()).isEqualTo(1815);
        assertThat(amounts.of(charge, "EUR").subtotal()).isEqualByComparingTo("16.70");
    }

    @Test
    @DisplayName("El descuento también lleva el IVA dentro: se devuelve el que ya no se debe")
    void discountCarriesItsTax() {
        Breakdown b = amounts.of(charge(200, 0, 0, SPAIN, new ChargedLine(1000, 2)), "USD");

        assertThat(b.discount()).isEqualByComparingTo("2.42");
        assertThat(b.total()).isEqualByComparingTo("21.78");
        addsUp(b);
    }

    @Test
    @DisplayName("Si se paga al recibir, la estimación va aparte y el total no la lleva")
    void onDeliveryStaysOutOfTheTotal() {
        Charge charge = charge(200, 500, 0, COLOMBIA, new ChargedLine(1000, 2));

        Breakdown b = amounts.of(charge, "USD");

        assertThat(b.total()).isEqualByComparingTo("23.00");
        assertThat(b.tax()).isZero();
        assertThat(b.estimatedTax()).isEqualByComparingTo("4.37");
        assertThat(charge.totalCents()).isEqualTo(2300);
        assertThat(charge.chargedTaxCents()).isZero();
    }

    @Test
    @DisplayName("El pedido guardado da la misma cuenta que la vista previa")
    void storedOrderMatchesThePreview() {
        Charge preview = charge(200, 500, 0, SPAIN, new ChargedLine(1099, 3), new ChargedLine(15, 7));
        Order order = Order.builder().currency("USD").subtotalCents(preview.subtotalCents()).discountCents(200)
                .shippingCents(500).pricesIncludeTax(true).taxRateBps(2100)
                .items(List.of(OrderItem.builder().unitPriceCents(1099).quantity(3).build(),
                        OrderItem.builder().unitPriceCents(15).quantity(7).build()))
                .build();
        order.setTaxCents(Charge.of(order).chargedTaxCents());

        assertThat(Charge.of(order).totalCents()).isEqualTo(preview.totalCents());
        assertThat(amounts.of(order, "EUR")).isEqualTo(amounts.of(preview, "EUR"));
    }

    @Test
    @DisplayName("Un pedido anterior se sigue leyendo como se cobró, con su impuesto aparte")
    void olderOrderKeepsItsSeparateTax() {
        Order order = Order.builder().currency("USD").subtotalCents(1000).shippingCents(500).taxCents(315)
                .items(List.of(OrderItem.builder().unitPriceCents(1000).quantity(1).build())).build();

        Breakdown b = amounts.of(order, "USD");

        assertThat(b.subtotal()).isEqualByComparingTo("10.00");
        assertThat(b.tax()).isEqualByComparingTo("3.15");
        assertThat(b.total()).isEqualByComparingTo("18.15");
        assertThat(b.saleTax()).isEqualTo(SaleTax.NONE);
    }

    @Test
    @DisplayName("Dos pedidos del mismo producto juntados en uno cuestan lo mismo que antes de juntarlos")
    void mergedLinesKeepWhatEachOneCost() {
        OrderItem merged = OrderItem.builder().unitPriceCents(15).quantity(5).mergedQuantities(List.of(2, 3)).build();

        // 0,30 y 0,45 con su IVA: 0,36 + 0,54 = 0,90. De una vez serían 0,75 × 1,21 = 0,91.
        assertThat(amounts.lineSubtotal(merged, SPAIN, "USD")).isEqualByComparingTo("0.90");
    }

    @Test
    @DisplayName("El arancel se enseña a 5,00 y su IVA va en el producto: el total es el mismo")
    void dutyIsShownWithoutItsTaxWhenTheLineCarriesIt() {
        Charge charge = charge(0, 500, 500, SPAIN, new ChargedLine(1062, 1, 500));

        Breakdown b = amounts.of(charge, "USD");

        assertThat(b.subtotal()).isEqualByComparingTo("13.90");
        assertThat(b.customsDuty()).isEqualByComparingTo("5.00");
        assertThat(b.shipping()).isZero();
        assertThat(b.purchaseDiscount()).isZero();
        assertThat(b.total()).isEqualByComparingTo("18.90");
        assertThat(charge.totalCents()).isEqualTo(1890);
        assertThat(charge.chargedTaxCents()).isEqualTo(328);
        addsUp(b);
    }

    @Test
    @DisplayName("Tres unidades iguales pagan un solo arancel: el IVA de los otros dos cubre parte de él")
    void taxOfDutiesNotChargedPaysPartOfTheDuty() {
        Charge charge = charge(0, 500, 500, SPAIN, new ChargedLine(1062, 3, 500));

        Breakdown b = amounts.of(charge, "USD");

        // 38,55 + 3,15 de IVA de tres aranceles; se cobra uno, 1,05. Los 2,10 que sobran pagan parte de los 5,00.
        assertThat(b.subtotal()).isEqualByComparingTo("41.70");
        assertThat(b.customsDuty()).isEqualByComparingTo("2.90");
        assertThat(b.purchaseDiscount()).isZero();
        assertThat(b.discount()).isZero();
        assertThat(b.total()).isEqualByComparingTo("44.60");
        assertThat(charge.shownPurchaseDiscountCents()).isZero();
        addsUp(b);
    }

    @Test
    @DisplayName("El caso del titular: 8,40 de descuento pagan los 5,00 de arancel y se ven 3,40; el total, 140,00")
    void theDiscountPaysTheWholeDutyFirst() {
        // Nueve prendas y ocho aranceles que no se cobran: 8 × 1,05 = 8,40.
        Charge charge = charge(0, 500, 500, SPAIN, new ChargedLine(1212, 9, 500));

        Breakdown b = amounts.of(charge, "USD");

        assertThat(b.discount()).isEqualByComparingTo("3.40");
        assertThat(b.purchaseDiscount()).isEqualByComparingTo("3.40");
        assertThat(b.customsDuty()).isZero();
        assertThat(b.shipping()).isZero();
        assertThat(charge.shownPurchaseDiscountCents()).isEqualTo(340);
        assertThat(b.total()).isEqualByComparingTo(new BigDecimal(charge.totalCents()).movePointLeft(2));
        addsUp(b);
    }

    @Test
    @DisplayName("El cupón no paga el arancel: solo lo hace el descuento por la compra")
    void aCouponDoesNotPayTheDuty() {
        Breakdown b = amounts.of(charge(1000, 500, 500, SPAIN, new ChargedLine(5000, 1, 500)), "USD");

        assertThat(b.discount()).isEqualByComparingTo("12.10");
        assertThat(b.customsDuty()).isEqualByComparingTo("5.00");
        addsUp(b);
    }

    @Test
    @DisplayName("Compensar no mueve el total ni un céntimo en ninguna moneda")
    void payingTheDutyNeverMovesTheTotal() {
        for (int units = 1; units <= 40; units++) {
            Charge charge = charge(0, 1086 + units, 1086, SPAIN, new ChargedLine(1317, units, 543));
            Breakdown b = amounts.of(charge, "EUR");
            BigDecimal goods = amounts.lineSubtotal(new ChargedLine(1317, units, 543), SPAIN, "EUR");

            assertThat(b.customsDuty().min(b.purchaseDiscount())).isZero();
            assertThat(b.customsDuty()).isNotNegative();
            assertThat(b.subtotal()).isEqualByComparingTo(goods);
            assertThat(b.total().doubleValue()).isCloseTo(charge.totalCents() * 0.92 / 100, within(0.02));
            addsUp(b);
        }
    }

    @Test
    @DisplayName("Cubierto por el subsidio de otro producto: no hay arancel y todo su IVA vuelve")
    void nothingIsChargedForADutyAnotherProductCovered() {
        Charge charge = charge(0, 0, 0, SPAIN, new ChargedLine(1000, 1, 500), new ChargedLine(2000, 1, 0));

        Breakdown b = amounts.of(charge, "USD");

        assertThat(b.subtotal()).isEqualByComparingTo("37.35");
        assertThat(b.purchaseDiscount()).isEqualByComparingTo("1.05");
        assertThat(b.total()).isEqualByComparingTo("36.30");
        addsUp(b);
    }

    @Test
    @DisplayName("Con varias partidas y descuentos, el total no se separa del que saldría con el IVA en el arancel")
    void totalMatchesTheOneWithTheTaxInTheDuty() {
        for (int rate : new int[]{1700, 1800, 1900, 2000, 2100, 2200, 2300, 2400, 2500, 2550, 2700}) {
            SaleTax tax = SaleTax.includedAt(rate);
            Charge now = charge(300, 1786, 1086, tax, new ChargedLine(1062, 2, 543), new ChargedLine(777, 1, 543));
            Charge before = charge(300, 1786, 1086, tax, new ChargedLine(1062, 2), new ChargedLine(777, 1));

            assertThat(now.totalCents()).isCloseTo(before.totalCents(), within(2));
            Breakdown shown = amounts.of(now, "EUR");
            assertThat(shown.customsDuty().signum() == 0 || shown.purchaseDiscount().signum() == 0).isTrue();
            addsUp(amounts.of(now, "EUR"));
        }
    }

    @Test
    @DisplayName("Un céntimo de redondeo entre líneas no saca un «descuento por tu compra»")
    void roundingIsNotADiscount() {
        // Al 25 %: 4,13 → 1,03 por línea, 2,06; juntos, 8,26 → 2,07 (2,065).
        Breakdown b = amounts.of(charge(0, 826, 826, SaleTax.includedAt(2500), new ChargedLine(1000, 1, 413),
                new ChargedLine(1000, 1, 413)), "USD");

        assertThat(b.purchaseDiscount()).isZero();
        assertThat(b.customsDuty()).isEqualByComparingTo("8.26");
        addsUp(b);
    }

    @Test
    @DisplayName("Si se paga al recibir, el arancel sin cubrir no cambia nada")
    void onDeliveryIgnoresTheUncoveredDuty() {
        assertThat(amounts.of(charge(0, 500, 500, COLOMBIA, new ChargedLine(1000, 1, 500)), "USD").total())
                .isEqualByComparingTo("15.00");
    }

    @Test
    @DisplayName("El pedido guarda el arancel sin cubrir de cada línea y se lee igual que la vista previa")
    void storedOrderKeepsTheUncoveredDuty() {
        Order order = Order.builder().currency("USD").subtotalCents(3186).shippingCents(500).customsDutyCents(500)
                .chargedFreightCents(0).chargedDutyCents(500).pricesIncludeTax(true).taxRateBps(2100)
                .items(List.of(OrderItem.builder().unitPriceCents(1062).quantity(3).uncoveredDutyCents(500).build()))
                .build();

        assertThat(amounts.of(order, "EUR"))
                .isEqualTo(amounts.of(charge(0, 500, 500, SPAIN, new ChargedLine(1062, 3, 500)), "EUR"));
        assertThat(amounts.unitPrice(order.getItems().getFirst(), SPAIN, "USD")).isEqualByComparingTo("13.90");
    }
}
