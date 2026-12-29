package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.LimitSource;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import com.nx036.dropshipping.shipping.application.service.ShippingOptionResolver;
import com.nx036.dropshipping.shipping.application.service.SplitByClass;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Los hallazgos de la revisión de seguridad del envío mixto (19-dic-2026): reparto y tarifa con el mismo divisor,
 * el proveedor que cruza las dos clases no ofrece la opción dividida, y la lista del checkout no pierde una familia.
 */
class MixedShippingSafetyTest {

    private static final Limits LIMITS = new Limits(2000, 0, 0).withDivisor(8000);
    private static final String A = "proveedor-A";
    private static final String B = "proveedor-B";

    private static Unit bag(String supplier) {
        return new Unit(0, 350, 3000, 280, 200, 110, false, supplier, "42|bolso");
    }

    private static Unit clock(String supplier) {
        return new Unit(1, 60, 1500, 120, 100, 80, true, supplier, "91|reloj");
    }

    // ---------------------------------------------------------------- IMPORTANTE 3: un solo divisor

    @Test
    void aChannelWithoutRowSplitsWithTheSameDivisorUsedForPricing() {
        // Qué se rompía: sin fila en carrier_channel_limit (THZXR, ZBZXRPH, DHZXRPH) el reparto no aplicaba volumétrico
        // (divisor 0) y la tarifa sí (el global, 6000): se repartía un bulto que luego no tenía tarifa.
        ChannelLimit global = new ChannelLimit("THZXR", "ES", 2000, 6000, 0, 0, 0, 0, false, LimitSource.GLOBAL);

        assertThat(global.splitDivisor()).isEqualTo(6000);
        assertThat(global.splitDivisor()).isEqualTo(global.volumetricDivisor());
    }

    @Test
    void ifTheGlobalScalarAppliesNoVolumetricNeitherDoesTheSplit() {
        ChannelLimit global = new ChannelLimit("THZXR", "ES", 2000, 0, 0, 0, 0, 0, false, LimitSource.GLOBAL);

        assertThat(global.splitDivisor()).isZero();
    }

    @Test
    void bagsAndWatchesOnAChannelWithoutRowEndUpInParcelsThatHaveARate() {
        // 2 bolsos + 2 relojes por THZXR sin fila (global, 6000): dos bolsos solos ya facturan 2.053 g, así que se
        // reparten y NINGÚN bulto pasa de 2.000 g facturables: el que se cotiza es el que tiene tarifa.
        ChannelLimit global = new ChannelLimit("THZXR", "ES", 2000, 6000, 0, 0, 0, 0, false, LimitSource.GLOBAL);
        CarrierChannelLimitService limits = mock(CarrierChannelLimitService.class);
        when(limits.resolve(anyString(), anyString(), anyString())).thenReturn(global);
        CustomsDutyLinesService service = new CustomsDutyLinesService(limits);
        List<Bin> captured = new ArrayList<>();
        List<CustomsDutyLinesService.Line> lines = List.of(
                new CustomsDutyLinesService.Line(UUID.randomUUID(), "420222", "Handbag", "CN", 2, 3000, 350, 280, 200,
                        110, false, null),
                new CustomsDutyLinesService.Line(UUID.randomUUID(), "910211", "Watch", "CN", 2, 1500, 60, 120, 100, 80,
                        true, null));

        service.parcelsOf(lines, "YUNEXPRESS", "THZXR", "ES", split -> {
            captured.addAll(split.byWeight());
            return split.byWeight();
        });

        assertThat(captured).hasSizeGreaterThanOrEqualTo(2);
        assertThat(captured).allSatisfy(
                b -> assertThat(ParcelSplitter.billableWeight(b.units(), List.of(), 6000)).isLessThanOrEqualTo(2000));
    }

    // ---------------------------------------------------------------- Decisión del titular: proveedor que cruza clases

    @Test
    void aSupplierCrossingBothClassesPlusAGeneralOneLeavesTheOrderMixed() {
        assertThat(SplitByClass.leaveOrderMixed(List.of(bag(A), clock(A), bag(B)), LIMITS, LIMITS)).isTrue();
    }

    @Test
    void withASingleSupplierTheOrderIsNotLeftMixed() {
        assertThat(SplitByClass.leaveOrderMixed(List.of(bag(A), bag(A), clock(A), clock(A)), LIMITS, LIMITS)).isFalse();
    }

    @Test
    void withOneSupplierPerClassTheOrderIsNotLeftMixed() {
        assertThat(SplitByClass.leaveOrderMixed(List.of(bag(A), clock(B)), LIMITS, LIMITS)).isFalse();
    }

    @Test
    void unitsWithoutSupplierDoNotCountForTheCrossing() {
        assertThat(SplitByClass.leaveOrderMixed(List.of(bag(null), clock(null), bag(null)), LIMITS, LIMITS)).isFalse();
    }

    private static ProductEntity product(String hs, String battery, int grams, int l, int a, int h,
            SupplierEntity supplier) {
        ProductEntity p = ProductEntity.builder().hsCode(hs).batteryType(battery).packageWeightGrams(grams).lengthMm(l)
                .widthMm(a).heightMm(h).build();
        p.setSupplier(supplier);
        return p;
    }

    private static SupplierEntity supplier() {
        SupplierEntity s = new SupplierEntity();
        s.setId(UUID.randomUUID());
        return s;
    }

    @Test
    void theAggregatorDoesNotOfferTheSplitIfTheSupplierCrossesClasses() {
        SupplierEntity a = supplier();
        SupplierEntity b = supplier();
        ParcelAggregator crossed = new ParcelAggregator();
        crossed.add(product("420222", "NONE", 350, 280, 200, 110, a), null, 1, 3000);
        crossed.add(product("910211", "BUTTON_CELL", 60, 120, 100, 80, a), null, 1, 1500);
        crossed.add(product("420222", "NONE", 350, 280, 200, 110, b), null, 1, 3000);
        ParcelAggregator cleaned = new ParcelAggregator();
        cleaned.add(product("420222", "NONE", 350, 280, 200, 110, a), null, 2, 3000);
        cleaned.add(product("910211", "BUTTON_CELL", 60, 120, 100, 80, a), null, 2, 1500);
        ParcelAggregator.Limits caps = new ParcelAggregator.Limits(2000, 0, 8000);

        assertThat(crossed.hasMix()).isTrue();
        assertThat(crossed.allowsSplit(caps)).as("A cruza las clases y B aporta solo general: mixto").isFalse();
        assertThat(cleaned.allowsSplit(caps)).isTrue();
    }

    @Test
    void aCompositeCodeNotOfferedByTheQuoteIsRejectedInsteadOfFallingBack() {
        ShippingQuote withoutCombined = new ShippingQuote(true, "ES", 990, "YUNEXPRESS", "x", 5, 8, "EU",
                List.of(new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS")));

        assertThatThrownBy(() -> ShippingOptionResolver.requireRequestedCombination(withoutCombined, "THPHR+THZXR"))
                .isInstanceOf(BusinessException.class);
        // Un código normal, o ausente, no es asunto de esta comprobación.
        ShippingOptionResolver.requireRequestedCombination(withoutCombined, "THZXR");
        ShippingOptionResolver.requireRequestedCombination(withoutCombined, null);
    }

    @Test
    void anOfferedCompositeCodeIsAccepted() {
        ShippingOption mixed = ShippingOption.mixedOption(new ShippingOption("THPHR", "g", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 990, 5, 8, "YUNEXPRESS"));
        ShippingQuote withCombined = new ShippingQuote(true, "ES", 1590, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixed));

        ShippingOptionResolver.requireRequestedCombination(withCombined, "thphr+thzxr");
    }

    // ---------------------------------------------------------------- MENOR 4: no perder una familia

    @Test
    void requotingKeepsTheOptionsOfTheOtherFamily() {
        ShippingOption common = new ShippingOption("THZXR", "Global battery", 1980, 5, 8, "YUNEXPRESS");
        ShippingOption mixed = ShippingOption.mixedOption(new ShippingOption("THPHR", "g", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 990, 5, 8, "YUNEXPRESS"));
        ShippingOption newMixed = ShippingOption.mixedOption(
                new ShippingOption("THPHR", "g", 1200, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 1980, 5, 8, "YUNEXPRESS"));
        ShippingQuote original = new ShippingQuote(true, "ES", 1590, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixed, common));
        ShippingQuote requoted = new ShippingQuote(true, "ES", 3180, "YUNEXPRESS", "x", 6, 10, "EU", List.of(newMixed));

        ShippingQuote view = CheckoutPreviewService.withOtherFamily(requoted, original, true);

        assertThat(view.options()).extracting(ShippingOption::code).containsExactly("THZXR", "THPHR+THZXR");
        assertThat(view.options().get(1).amountUsdCents()).as("la elegida, recotizada").isEqualTo(3180);
    }

    @Test
    void requotingACombinedShipmentKeepsTheCombinedOptions() {
        ShippingOption common = new ShippingOption("THZXR", "Global battery", 1980, 5, 8, "YUNEXPRESS");
        ShippingOption newCommon = new ShippingOption("THZXR", "Global battery", 2970, 5, 8, "YUNEXPRESS");
        ShippingOption mixed = ShippingOption.mixedOption(new ShippingOption("THPHR", "g", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 990, 5, 8, "YUNEXPRESS"));
        ShippingQuote original = new ShippingQuote(true, "ES", 1590, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixed, common));
        ShippingQuote requoted = new ShippingQuote(true, "ES", 2970, "YUNEXPRESS", "x", 5, 8, "EU", List.of(newCommon));

        ShippingQuote view = CheckoutPreviewService.withOtherFamily(requoted, original, false);

        assertThat(view.options()).extracting(ShippingOption::code).containsExactly("THPHR+THZXR", "THZXR");
        assertThat(view.options().get(1).amountUsdCents()).isEqualTo(2970);
    }

    @Test
    void withoutOriginalTheRequotedOneStaysAsIs() {
        ShippingQuote requoted = new ShippingQuote(true, "ES", 2970, "YUNEXPRESS", "x", 5, 8, "EU",
                List.of(new ShippingOption("THZXR", "b", 2970, 5, 8, "YUNEXPRESS")));

        assertThat(CheckoutPreviewService.withOtherFamily(requoted, null, false)).isSameAs(requoted);
    }
}
