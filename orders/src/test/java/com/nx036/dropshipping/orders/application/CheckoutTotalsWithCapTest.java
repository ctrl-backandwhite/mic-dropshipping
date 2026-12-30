package com.nx036.dropshipping.orders.application;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.DeclaredValueRule;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.orders.application.port.OrderCarriers;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CarrierContractService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El checkout cuenta los bultos con el MISMO reparto que la emisión, incluido el tope de valor declarado:
 * un bulto que con el porte y los derechos cobrados llegaría al tope del transportista se parte, y el
 * checkout cobra el porte y los 5 EUR de derechos del bulto extra. Si cobrara con un bulto y emitiera dos,
 * el porte y los derechos del segundo los pondría el comercio.
 */
class CheckoutTotalsWithCapTest {

    private static final int CAP = 15_500;
    private static final int FREIGHT_PER_PARCEL = 1_599;
    private static final int DUTY_PER_TARIFF_LINE = 500;

    private final CountryTaxService taxes = mock(CountryTaxService.class);
    private final CustomsValuationService customs = mock(CustomsValuationService.class);
    private final OrderCarriers carriers = mock(OrderCarriers.class);
    private final CarrierContractService contract = mock(CarrierContractService.class);
    private CheckoutTotalsService service;

    @BeforeEach
    void prepare() {
        CustomsDutyLinesService lines = new CustomsDutyLinesService(null);
        ReflectionTestUtils.setField(lines, "maxParcelWeightGrams", 2000);
        service = new CheckoutTotalsService(taxes, customs, carriers, contract, lines);
        when(customs.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(customs.declaredValueRule(anyString())).thenReturn(new DeclaredValueRule(true, CAP));
        when(carriers.taxModeOf(any(), any())).thenReturn(Optional.empty());
        when(contract.rejectionByValue(any(), any(), any(), anyInt())).thenReturn(Optional.empty());
        when(contract.thatRejectValue(any(), any(), anyInt())).thenReturn(List.of());
        when(taxes.rateBpsFor(any(), any())).thenReturn(2100);
        when(taxes.taxCentsFor(any(), any(), anyInt())).thenAnswer(
                inv -> BigDecimal.valueOf(inv.getArgument(2, Integer.class)).multiply(BigDecimal.valueOf(21))
                        .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).intValue());
        // Los derechos de la UE: 5 EUR (aquí 5 $) por partida arancelaria y por bulto.
        when(customs.valuate(any(), anyInt(), anyInt(), anyList(), any(), any())).thenAnswer(inv -> {
            List<DutyParcel> parcels = inv.getArgument(3);
            int duties = parcels.stream().mapToInt(b -> b.tariffLines() * DUTY_PER_TARIFF_LINE).sum();
            return new CustomsValuation("ES", TaxMode.DDP, 0, false, OverThresholdPolicy.ALLOW, duties, false, "", true,
                    "V1");
        });
    }

    private static CustomsDutyLinesService.Line line(String hs, String description, int price) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), hs, description, "CN", 1, price, 900, 0, 0, 0, false,
                null);
    }

    private static ShippingOption option(int cents) {
        return new ShippingOption("THPHR", "Global line", cents, 7, 15, "YUNEXPRESS");
    }

    /** Cotizar cada bulto cuesta lo mismo: el porte total es el de uno por el número de bultos. */
    private static ShippingQuote quoteOf(List<ParcelSpec> parcels) {
        return new ShippingQuote(true, "ES", FREIGHT_PER_PARCEL * parcels.size(), "YUNEXPRESS", "Global", 7, 15, "EU",
                List.of(option(FREIGHT_PER_PARCEL * parcels.size())));
    }

    @Test
    void parcelReachingTheCapWithExtrasIsSplitAndCheckoutChargesItsFreightAndDuties() {
        // Dos artículos de 140 $ en un solo bulto de 2 kg declararían 280 $ + porte + derechos: por encima del tope
        // de 155 $. Se parten en dos bultos (uno por artículo) y el checkout tiene que contar DOS portes y DOS
        // derechos, no uno: si cobrara con un bulto y la emisión sacara dos guías, el segundo porte y los 5 EUR
        // del segundo bulto los pondría el comercio.
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Cotton shirt", 14_000),
                line("640520", "EVA slippers", 14_000));
        List<ParcelSpec> quoted = List.of(new ParcelSpec(1800, 0, 0, 0, false));
        AtomicInteger requotes = new AtomicInteger();

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 28_000, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, quoted, lines, CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 28_000), parcels -> {
                    requotes.incrementAndGet();
                    return quoteOf(parcels);
                });

        assertThat(r.parcels()).hasSize(2);
        assertThat(requotes.get()).isEqualTo(1);
        assertThat(r.totals().shippingBaseCents()).isEqualTo(2 * FREIGHT_PER_PARCEL);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DUTY_PER_TARIFF_LINE);
        assertThat(r.totals().shippingCents()).isEqualTo(2 * FREIGHT_PER_PARCEL + 2 * DUTY_PER_TARIFF_LINE);
        // El impuesto se cobra sobre lo que se paga de verdad: mercancía + 2 portes + 2 derechos.
        verify(taxes).taxCentsFor("ES", null, 28_000 + 2 * FREIGHT_PER_PARCEL + 2 * DUTY_PER_TARIFF_LINE);
    }

    /**
     * Revisión de seguridad (19-dic-2026): si al partir el bulto la nueva cotización ya no trae la opción elegida, NO
     * se puede seguir cobrando el porte de la opción vieja, que era de MENOS bultos: se cobraría de menos y el segundo
     * porte lo pondría el comercio. Falla cerrado, con el mismo error que «ningún canal admite este pedido».
     */
    @Test
    void ifOnSplittingTheChosenOptionIsNoLongerQuotedOldFreightIsNotCharged() {
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Cotton shirt", 14_000),
                line("640520", "EVA slippers", 14_000));
        List<ParcelSpec> quoted = List.of(new ParcelSpec(1800, 0, 0, 0, false));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.computeWithCap("ES", null, 28_000, 0, option(FREIGHT_PER_PARCEL),
                        FREIGHT_PER_PARCEL, quoted, lines, CheckoutTotalsService.Subsidy.NONE,
                        new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 28_000),
                        parcels -> new ShippingQuote(false, "ES", 0, null, null, 0, 0, "EU", List.of())))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("text", ErrorCode.SHIPPING_NOT_AVAILABLE);
    }

    @Test
    void belowTheCapItIsNeitherSplitNorRequoted() {
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Cotton shirt", 3_000),
                line("640520", "EVA slippers", 3_000));
        List<ParcelSpec> quoted = List.of(new ParcelSpec(1800, 0, 0, 0, false));
        AtomicInteger requotes = new AtomicInteger();

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 6_000, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, quoted, lines, CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 6_000), parcels -> {
                    requotes.incrementAndGet();
                    return quoteOf(parcels);
                });

        assertThat(r.parcels()).hasSize(1);
        assertThat(requotes.get()).isZero();
        // Un bulto con dos partidas: dos derechos.
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DUTY_PER_TARIFF_LINE);
        assertThat(r.totals().shippingBaseCents()).isEqualTo(FREIGHT_PER_PARCEL);
    }

    /**
     * El descuento por la compra (lo que sobra de la subvención del arancel, 19-dic-2026) también baja lo que se
     * declara: es lo que el comprador paga sin impuestos. Dos camisetas de 71 $ de la misma partida, con 5 $ de
     * arancel dentro de cada una: la aduana cobra 5 $ (una partida) y sobran 5 $. Declarado: 142 − 5 + 15,99 =
     * 152,99 $, por debajo del tope de 155 $: un solo bulto. Si el reparto no restara el descuento, declararía
     * 157,99 $, partiría el bulto y cobraría un porte y 5 $ de derechos que no hacen falta.
     */
    @Test
    void purchaseDiscountLowersDeclaredValueAndDoesNotSplitAnExtraParcel() {
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Cotton shirt", 7_100),
                line("610910", "Cotton shirt", 7_100));
        List<ParcelSpec> quoted = List.of(new ParcelSpec(1800, 0, 0, 0, false));

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 14_200, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, quoted, lines, new CheckoutTotalsService.Subsidy(0, 2 * DUTY_PER_TARIFF_LINE),
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 14_200), parcels -> quoteOf(parcels));

        assertThat(r.parcels()).hasSize(1);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(DUTY_PER_TARIFF_LINE);
        assertThat(r.totals().purchaseDiscountCents()).isEqualTo(DUTY_PER_TARIFF_LINE);
        // IVA sobre lo que se paga: 142 − 5 (descuento) + 15,99 (porte) + 0 (arancel cubierto).
        // Converge en dos vueltas (supone 10 de descuento, el real es 5): el cálculo final se repite con el mismo IVA.
        verify(taxes, org.mockito.Mockito.atLeastOnce()).taxCentsFor("ES", null,
                14_200 - DUTY_PER_TARIFF_LINE + FREIGHT_PER_PARCEL);
    }

    /**
     * Revisión de seguridad (19-dic-2026): la primera vuelta no puede partir un bulto que no hace falta partir. Dos
     * camisetas de 78 $ de la misma partida con 11,50 $ de arancel dentro de cada una: la aduana cobra 5 $ y sobran
     * 18 $. Declarado de verdad: 156 − 18 + 15,99 = 153,99 $, un solo bulto. Si la primera vuelta supusiera el
     * descuento a cero (156 $ ≥ 155 $) partiría, recotizaría y ya no volvería a juntar los bultos.
     */
    @Test
    void firstPassDoesNotSplitAParcelThatWithTheDiscountStaysUnderTheCap() {
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Cotton shirt", 7_800),
                line("610910", "Cotton shirt", 7_800));
        AtomicInteger requotes = new AtomicInteger();

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 15_600, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, List.of(new ParcelSpec(1800, 0, 0, 0, false)), lines,
                new CheckoutTotalsService.Subsidy(0, 2 * 1_150),
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 15_600), parcels -> {
                    requotes.incrementAndGet();
                    return quoteOf(parcels);
                });

        assertThat(r.parcels()).hasSize(1);
        assertThat(requotes.get()).isZero();
        assertThat(r.totals().purchaseDiscountCents()).isEqualTo(2 * 1_150 - DUTY_PER_TARIFF_LINE);
    }

    @Test
    void outsideTheEuAndMexicoItIsNeverSplit() {
        when(customs.declaredValueRule(anyString())).thenReturn(DeclaredValueRule.GOODS_ONLY);
        List<CustomsDutyLinesService.Line> lines = new ArrayList<>(
                List.of(line("610910", "Cotton shirt", 14_000), line("640520", "EVA slippers", 14_000)));

        CheckoutTotalsService.WithLimit r = service.computeWithCap("US", null, 28_000, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, List.of(new ParcelSpec(1800, 0, 0, 0, false)), lines,
                CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 28_000), parcels -> quoteOf(parcels));

        assertThat(r.parcels()).hasSize(1);
    }

    /**
     * Regresión (revisión de seguridad, 19-dic-2026): confundir un CAMBIO DE REPARTO con una oscilación. Sin descuento ni
     * subvención, 2 artículos de 70 $ (140 $ < 155 $) caben en un bulto de 1,8 kg, pero con el porte (15,99) y las dos
     * partidas (2 x 5) llegan a 165,99 >= 155: hay que partir en DOS bultos, con DOS portes. La iteración devolvía el estado
     * de la primera vuelta (porte 0, arancel 0) y cobraba UN bulto mientras la emisión sacaba dos guías.
     */
    @Test
    void withoutDiscountFreightAndDutiesMakeTheParcelSplit() {
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Cotton shirt", 7_000),
                line("640520", "EVA slippers", 7_000));
        List<ParcelSpec> quoted = List.of(new ParcelSpec(1800, 0, 0, 0, false));

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 14_000, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, quoted, lines, CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 14_000), parcels -> quoteOf(parcels));

        assertThat(r.parcels()).hasSize(2);
        assertThat(r.totals().shippingBaseCents()).as("dos portes").isEqualTo(2 * FREIGHT_PER_PARCEL);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DUTY_PER_TARIFF_LINE);
    }

    @Test
    void moreThan150IsSplitInParcelsThatAreEachPaidAndTheLimitIsKept() {
        // Veinte camisetas de 20 $ (400 $) en tres bultos: tres portes, tres partidas.
        List<CustomsDutyLinesService.Line> lines = List.of(new CustomsDutyLinesService.Line(UUID.randomUUID(), "610910",
                "Cotton shirt", "CN", 20, 2_000, 50, 0, 0, 0, false, null));

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 40_000, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, List.of(new ParcelSpec(1000, 0, 0, 0, false)), lines,
                CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 40_000), parcels -> quoteOf(parcels));

        // 400 + 3 × (15,99 + 5) = 462,97 → tres bultos rozarían los 155; salen cuatro.
        assertThat(r.parcels()).hasSize(4);
        assertThat(r.maxParcelValueCents()).isPositive();
        assertThat(r.totals().shippingBaseCents()).isEqualTo(r.parcels().size() * FREIGHT_PER_PARCEL);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(r.parcels().size() * DUTY_PER_TARIFF_LINE);
    }

    @Test
    void anOrderWithMoreUnitsThanCanBeSplitIsRejectedInsteadOfChargingLessFreight() {
        List<CustomsDutyLinesService.Line> lines = List.of(new CustomsDutyLinesService.Line(UUID.randomUUID(), "610910",
                "Sticker", "CN", 10_001, 100, 5, 0, 0, 0, false, null));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.computeWithCap("ES", null, 1_000_100, 0, option(FREIGHT_PER_PARCEL),
                        FREIGHT_PER_PARCEL, List.of(new ParcelSpec(1999, 0, 0, 0, false)), lines,
                        CheckoutTotalsService.Subsidy.NONE, null, parcels -> null))
                .hasFieldOrPropertyWithValue("text", ErrorCode.SHIPPING_NOT_AVAILABLE);
    }

    @Test
    void manyCheapUnitsKeepTheFirstQuoteThatAlreadyCountsAllOfThem() {
        List<CustomsDutyLinesService.Line> lines = List.of(new CustomsDutyLinesService.Line(UUID.randomUUID(), "610910",
                "Sticker", "CN", 10_001, 0, 1, 0, 0, 0, false, null));

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 0, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, List.of(new ParcelSpec(1999, 0, 0, 0, false)), lines,
                CheckoutTotalsService.Subsidy.NONE, null, parcels -> {
                    throw new AssertionError("recotizar dejaría fuera las unidades que no se reparten");
                });

        assertThat(r.option().amountUsdCents()).isEqualTo(FREIGHT_PER_PARCEL);
    }

    /** Los artículos caros quedan detrás de las unidades que se reparten: nadie comprobaría su bulto contra el tope. */
    @Test
    void expensiveArticlesBehindTheUnitsThatAreSplitDoNotSkipTheCap() {
        List<CustomsDutyLinesService.Line> lines = List.of(new CustomsDutyLinesService.Line(UUID.randomUUID(), "610910",
                "Sticker", "CN", 10_000, 0, 1, 0, 0, 0, false, null), line("610910", "Cotton shirt", 14_000),
                line("640520", "EVA slippers", 14_000));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.computeWithCap("ES", null, 28_000, 0, option(FREIGHT_PER_PARCEL),
                        FREIGHT_PER_PARCEL, List.of(new ParcelSpec(1999, 0, 0, 0, false)), lines,
                        CheckoutTotalsService.Subsidy.NONE, null, parcels -> quoteOf(parcels)))
                .hasFieldOrPropertyWithValue("text", ErrorCode.SHIPPING_NOT_AVAILABLE);
    }

    @Test
    void oneArticleThatReachesTheCapWithItsFreightIsNotSoldWhereTheOrderIsSplit() {
        List<CustomsDutyLinesService.Line> lines = List.of(line("610910", "Coat", 14_500));
        when(customs.splitsOverThreshold("ES")).thenReturn(true);

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 14_500, 0, option(FREIGHT_PER_PARCEL),
                FREIGHT_PER_PARCEL, List.of(new ParcelSpec(900, 0, 0, 0, false)), lines,
                CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THPHR", 14_500), parcels -> quoteOf(parcels));

        assertThat(r.totals().blocked()).isTrue();
    }
}
