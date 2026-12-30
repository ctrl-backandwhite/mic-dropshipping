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
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierContractService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El cobro de un pedido DIVIDIDO por clase: los bolsos por una línea general y los relojes con pila por la de
 * batería, cada bulto con su guía (19-dic-2026).
 *
 * <p>Lo que se protege: el checkout cuenta los MISMOS bultos que reparte la emisión (por clase, cada una con los
 * límites de su canal) y comprueba el tope de valor del contrato con la línea de CADA grupo. Si contara un bulto
 * donde la emisión saca dos, los derechos por partida y bulto y el porte del segundo los pondría el comercio.
 */
class CheckoutTotalsSplitPlanTest {

    private static final int DUTY_PER_TARIFF_LINE = 500;
    private static final ShippingPlan PLAN = new ShippingPlan("YUNEXPRESS", "THPHR", "THZXR");

    private final CountryTaxService taxes = mock(CountryTaxService.class);
    private final CustomsValuationService customs = mock(CustomsValuationService.class);
    private final OrderCarriers carriers = mock(OrderCarriers.class);
    private final CarrierContractService contract = mock(CarrierContractService.class);
    private final CarrierChannelLimitService limits = mock(CarrierChannelLimitService.class);
    private CheckoutTotalsService service;

    @BeforeEach
    void prepare() {
        CustomsDutyLinesService lines = new CustomsDutyLinesService(limits);
        service = new CheckoutTotalsService(taxes, customs, carriers, contract, lines);
        // Las dos líneas llevan 2 kg por bulto y dividen el volumen entre 8000, como en el contrato real.
        org.mockito.Mockito.lenient().when(limits.volumeCap(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new CarrierChannelLimitService.VolumeCap(8000, 2000));
        for (String channel : List.of("THPHR", "THZXR", "ZBZXRPH", "OTRA")) {
            when(limits.resolve(any(), eq(channel), any())).thenReturn(new ChannelLimit(channel, "ES", 2000, 8000, 0, 0,
                    0, 0, false, CarrierChannelLimitService.LimitSource.CHANNEL));
        }
        when(customs.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(customs.declaredValueRule(anyString())).thenReturn(new DeclaredValueRule(false, 0));
        when(carriers.taxModeOf(any(), any())).thenReturn(Optional.empty());
        when(contract.rejectionByValue(any(), any(), any(), anyInt())).thenReturn(Optional.empty());
        when(contract.thatRejectValue(any(), any(), anyInt())).thenReturn(List.of());
        when(taxes.rateBpsFor(any(), any())).thenReturn(0);
        when(taxes.taxCentsFor(any(), any(), anyInt())).thenReturn(0);
        when(customs.valuate(any(), anyInt(), anyInt(), anyList(), any(), any())).thenAnswer(inv -> {
            List<DutyParcel> parcels = inv.getArgument(3);
            int duties = parcels.stream().mapToInt(b -> b.tariffLines() * DUTY_PER_TARIFF_LINE).sum();
            return new CustomsValuation("ES", TaxMode.DDP, 0, false, OverThresholdPolicy.ALLOW, duties, false, "", true,
                    "V1");
        });
    }

    private static CustomsDutyLinesService.Line handbags(int quantity) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), "420222", "Handbag", "CN", quantity, 3000, 350, 280,
                200, 110, false, null);
    }

    private static CustomsDutyLinesService.Line watches(int quantity) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), "910211", "Wrist watch", "CN", quantity, 1500, 60,
                120, 100, 80, true, null);
    }

    private static ShippingOption combined() {
        return ShippingOption.mixedOption(new ShippingOption("THPHR", "Global general", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS"));
    }

    @Test
    void withSplitPlanABagAndAWatchShipInTwoParcelsThoughTheyWouldFitTogether() {
        // Qué se rompería: sin el reparto por clase, el checkout contaba UN bulto con dos partidas y la emisión
        // sacaba dos guías (bolso por THPHR, reloj por THZXR): el segundo porte lo ponía el comercio.
        ShippingOption combined = combined();

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 4_500, 0, combined, 1_590,
                List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(60, 120, 100, 80, true)),
                List.of(handbags(1), watches(1)), CheckoutTotalsService.Subsidy.NONE,
                CheckoutTotalsService.ShippingCharge.de(combined, 4_500), parcels -> {
                    throw new AssertionError("los bultos cotizados son los del reparto: no hay que recotizar");
                });

        assertThat(r.parcels()).hasSize(2);
        // Dos bultos de una partida cada uno: dos derechos, igual que declarará la emisión.
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DUTY_PER_TARIFF_LINE);
        assertThat(r.totals().shippingBaseCents()).isEqualTo(1_590);
    }

    @Test
    void withoutPlanSameCartTravelsInOneParcelAsItsVolumeIsUnderTheCap() {
        // Contraste: por la línea común (THZXR) un bolso y un reloj ocupan 280x200x128 mm = 896 g facturables.
        ShippingOption common = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 4_500, 0, common, 990,
                List.of(new ParcelSpec(410, 280, 200, 128, true)), List.of(handbags(1), watches(1)),
                CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THZXR", 4_500), parcels -> {
                    throw new AssertionError("no hay que recotizar");
                });

        assertThat(r.parcels()).hasSize(1);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DUTY_PER_TARIFF_LINE);
    }

    @Test
    void contractValueCapIsCheckedWithEachGroupLine() {
        // El tope es POR BULTO y en neto: el mayor bulto es el de bolsos (30,00), no el pedido (45,00).
        when(contract.rejectionByValue("YUNEXPRESS", "THZXR", "ES", 3_000)).thenReturn(Optional.of("40 EUR"));
        ShippingOption combined = combined();

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 4_500, 0, combined, 1_590,
                List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(60, 120, 100, 80, true)),
                List.of(handbags(1), watches(1)), CheckoutTotalsService.Subsidy.NONE,
                CheckoutTotalsService.ShippingCharge.de(combined, 4_500), parcels -> null);

        verify(contract).rejectionByValue("YUNEXPRESS", "THPHR", "ES", 3_000);
        verify(contract).rejectionByValue("YUNEXPRESS", "THZXR", "ES", 3_000);
        // El límite de la línea de batería llega al valorador de aduana, que bloquea la venta si lo supera.
        verify(customs, org.mockito.Mockito.atLeastOnce()).valuate(any(), anyInt(), anyInt(), anyList(), any(),
                eq("40 EUR"));
        assertThat(r.parcels()).hasSize(2);
    }

    @Test
    void ifSplitChangesItRequotesAndCombinedOptionIsMatchedByCompositeCode() {
        // Cotizaron un bulto de bolsos y otro de relojes, pero la aduana reparte los dos relojes por su canal en
        // más bultos (tope de 100 g de la línea de batería): hay que recotizar y volver a encontrar «THPHR+THZXR».
        when(limits.resolve(any(), eq("THZXR"), any())).thenReturn(new ChannelLimit("THZXR", "ES", 100, 0, 0, 0, 0, 0,
                false, CarrierChannelLimitService.LimitSource.CHANNEL));
        ShippingOption combined = combined();
        AtomicInteger requotes = new AtomicInteger();

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 6_000, 0, combined, 1_590,
                List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(120, 120, 100, 160, true)),
                List.of(handbags(1), watches(2)), CheckoutTotalsService.Subsidy.NONE,
                CheckoutTotalsService.ShippingCharge.de(combined, 6_000), parcels -> {
                    requotes.incrementAndGet();
                    ShippingOption newOne = ShippingOption.mixedOption(
                            new ShippingOption("THPHR", "Global general", 600, 6, 10, "YUNEXPRESS"),
                            new ShippingOption("THZXR", "Global battery", 1_980, 5, 8, "YUNEXPRESS"));
                    return new ShippingQuote(true, "ES", newOne.amountUsdCents(), "YUNEXPRESS", "x", 6, 10, "EU",
                            List.of(newOne));
                });

        assertThat(requotes.get()).isEqualTo(1);
        assertThat(r.parcels()).hasSize(3);
        assertThat(r.option().code()).isEqualTo("THPHR+THZXR");
        assertThat(r.totals().shippingBaseCents()).isEqualTo(600 + 1_980);
    }

    @Test
    void shippingOfARegularOptionHasNoPlan() {
        ShippingOption normal = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        CheckoutTotalsService.ShippingCharge shipment = CheckoutTotalsService.ShippingCharge.de(normal, 4_500);

        assertThat(shipment.plan()).isNull();
        assertThat(shipment.channel()).isEqualTo("THZXR");
        assertThat(CheckoutTotalsService.ShippingCharge.de(combined(), 4_500).plan()).isEqualTo(PLAN);
        assertThat(CheckoutTotalsService.ShippingCharge.de(combined(), 4_500).channel()).isEqualTo("THPHR");
    }

    // ── Fallar cerrado si la opción elegida desaparece al recotizar (revisión de seguridad, 19-dic-2026) ──

    private static ShippingQuote quoteWith(ShippingOption... options) {
        return new ShippingQuote(true, "ES", options[0].amountUsdCents(), "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(options));
    }

    @Test
    void ifChosenCombinedOptionVanishesOnRequoteNoDifferentOneIsCharged() {
        // Qué se rompía: optionOf caía a «la más barata» vía el resolutor, pero plan, canal y envío ya estaban fijados
        // con la combinada elegida: se cobraba con el plan THPHR+THZXR y el pedido guardaba otro (ZBZXRPH+THZXR).
        when(limits.resolve(any(), eq("THZXR"), any())).thenReturn(new ChannelLimit("THZXR", "ES", 100, 0, 0, 0, 0, 0,
                false, CarrierChannelLimitService.LimitSource.CHANNEL));
        ShippingOption combined = combined();
        ShippingOption otherCombined = ShippingOption.mixedOption(
                new ShippingOption("ZBZXRPH", "Economy", 650, 7, 12, "YUNEXPRESS"),
                new ShippingOption("THZXR", "Global battery", 1_980, 5, 8, "YUNEXPRESS"));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.computeWithCap("ES", null, 6_000, 0, combined, 1_590,
                        List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(120, 120, 100, 160, true)),
                        List.of(handbags(1), watches(2)), CheckoutTotalsService.Subsidy.NONE,
                        CheckoutTotalsService.ShippingCharge.de(combined, 6_000), parcels -> quoteWith(otherCombined)))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.BusinessException.class)
                .hasFieldOrPropertyWithValue("text", ErrorCode.SHIPPING_NOT_AVAILABLE);
    }

    @Test
    void ifTheSameCombinedOptionChangesComponentsItIsNotAcceptedEither() {
        when(limits.resolve(any(), eq("THZXR"), any())).thenReturn(new ChannelLimit("THZXR", "ES", 100, 0, 0, 0, 0, 0,
                false, CarrierChannelLimitService.LimitSource.CHANNEL));
        ShippingOption combined = combined();
        // Mismo código compuesto «THPHR+THZXR» pero con componentes de otra línea: no es la opción que se eligió.
        ShippingOption disguised = new ShippingOption("THPHR+THZXR", "x", 100, 6, 10, "YUNEXPRESS",
                com.nx036.dropshipping.shipping.domain.enums.LineType.MIXTA,
                List.of(new ShippingOption("OTRA", "o", 50, 6, 10, "YUNEXPRESS"),
                        new ShippingOption("THZXR", "b", 50, 5, 8, "YUNEXPRESS")));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.computeWithCap("ES", null, 6_000, 0, combined, 1_590,
                        List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(120, 120, 100, 160, true)),
                        List.of(handbags(1), watches(2)), CheckoutTotalsService.Subsidy.NONE,
                        CheckoutTotalsService.ShippingCharge.de(combined, 6_000), parcels -> quoteWith(disguised)))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.BusinessException.class);
    }

    @Test
    void withJointShippingIfChosenLineVanishesOnRequoteItFailsClosed() {
        // Dos bolsos pesados parten el bulto por el tope de peso; la recotización ya no ofrece THZXR sino otra línea.
        when(limits.resolve(any(), eq("THZXR"), any())).thenReturn(new ChannelLimit("THZXR", "ES", 500, 0, 0, 0, 0, 0,
                false, CarrierChannelLimitService.LimitSource.CHANNEL));
        ShippingOption common = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.computeWithCap("ES", null, 6_000, 0, common, 990,
                        List.of(new ParcelSpec(700, 280, 200, 220, false)), List.of(handbags(2)),
                        CheckoutTotalsService.Subsidy.NONE,
                        new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THZXR", 6_000),
                        parcels -> quoteWith(new ShippingOption("THPHR", "Global", 600, 6, 10, "YUNEXPRESS"))))
                .isInstanceOf(com.nx036.dropshipping.common.api.exception.BusinessException.class);
    }

    @Test
    void withJointShippingIfTheLineIsStillOfferedItIsAccepted() {
        when(limits.resolve(any(), eq("THZXR"), any())).thenReturn(new ChannelLimit("THZXR", "ES", 500, 0, 0, 0, 0, 0,
                false, CarrierChannelLimitService.LimitSource.CHANNEL));
        ShippingOption common = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        CheckoutTotalsService.WithLimit r = service.computeWithCap("ES", null, 6_000, 0, common, 990,
                List.of(new ParcelSpec(700, 280, 200, 220, false)), List.of(handbags(2)),
                CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.ShippingCharge("YUNEXPRESS", "THZXR", 6_000),
                parcels -> quoteWith(new ShippingOption("THZXR", "Global battery", 1_980, 5, 8, "YUNEXPRESS")));

        assertThat(r.option().code()).isEqualTo("THZXR");
        assertThat(r.totals().shippingBaseCents()).isEqualTo(1_980);
    }
}
