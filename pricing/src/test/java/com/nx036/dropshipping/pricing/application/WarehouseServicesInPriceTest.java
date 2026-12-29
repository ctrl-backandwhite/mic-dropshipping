package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.WarehouseServiceSettingService;
import com.nx036.dropshipping.customs.application.service.WarehouseServiceSettingService.Amounts;
import com.nx036.dropshipping.pricing.SaleTaxes;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Etiquetado y reempaquetado: los dos servicios del almacén de YunExpress que se cobran POR UNIDAD.
 *
 * <p>Contrato: {@code docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md}. Importes fijos en CNY
 * por unidad vendida; el global nace a 0 y el del producto manda sobre él (nulo = hereda). Entran en el
 * precio cobrado y en el precio base, sin factor de margen y sin escalar con el tramo, y se descuentan
 * de la ganancia.
 *
 * <p>Con 1 CNY = 1 USD = 1 de la moneda mostrada, las cifras se leen tal cual.
 */
class WarehouseServicesInPriceTest {

    private CurrencyRateService currencyService;
    private WarehouseServiceSettingService warehouse;
    private PromotionService promotions;
    private PricingService pricingService;

    @BeforeEach
    void setup() {
        currencyService = mock(CurrencyRateService.class);
        lenient().when(currencyService.toUsd(any(), anyString())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.usdToDisplay(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(anyString())).thenReturn("$");
        lenient().when(currencyService.formatDisplay(any(), any()))
                .thenAnswer(i -> i.getArgument(0) == null ? null : ((BigDecimal) i.getArgument(0)).toPlainString());
        rebuild(new Amounts(BigDecimal.ZERO, BigDecimal.ZERO), withoutDiscount());
    }

    private void rebuild(Amounts global, PromotionService discount) {
        MarginService marginService = mock(MarginService.class);
        lenient().when(marginService.apply(any(), any(), any())).thenAnswer(
                i -> new MarginService.PriceWithMargin(i.getArgument(0), i.getArgument(0), null, BigDecimal.ZERO));
        CustomsValuationService customs = mock(CustomsValuationService.class);
        lenient().when(customs.perArticleFeeUsdCents(any())).thenReturn(0);
        warehouse = mock(WarehouseServiceSettingService.class);
        lenient().when(warehouse.amountsCny()).thenReturn(global);
        promotions = discount;
        pricingService = new PricingService(currencyService, promotions, marginService, customs, warehouse,
                SaleTaxes.none());
    }

    private static PromotionService withoutDiscount() {
        PromotionService p = mock(PromotionService.class);
        lenient().when(p.applyAutomatic(any(), any(), any()))
                .thenAnswer(i -> PromotionService.Discounted.none(i.getArgument(1)));
        return p;
    }

    @Test
    @DisplayName("con los dos a cero el precio es idéntico al de antes del cambio")
    void withZeroNothingMoves() {
        PricedAmount price = pricingService.priceFor(product("10.00", null, null));

        // 10 de coste + 5 de margen interno (50 %). Si cambia, se rompió el «idéntico con cero» del contrato.
        assertThat(price.displayAmount()).isEqualByComparingTo("15.00");
        assertThat(price.retailUsd()).isEqualByComparingTo("15.00");
        assertThat(price.labelingFormatted()).isEqualTo("0.00");
        assertThat(price.repackagingFormatted()).isEqualTo("0.00");
    }

    @Test
    @DisplayName("un servicio sin fila global (nulo) cuenta como cero y no revienta")
    void nullGlobalIsZero() {
        rebuild(null, withoutDiscount());

        assertThat(pricingService.priceFor(product("10.00", null, null)).displayAmount()).isEqualByComparingTo("15.00");
    }

    @Test
    @DisplayName("el global se suma por unidad en el total cobrado")
    void theGlobalOneIsAdded() {
        rebuild(new Amounts(new BigDecimal("2"), new BigDecimal("0.5")), withoutDiscount());

        PricedAmount price = pricingService.priceFor(product("10.00", null, null));

        assertThat(price.displayAmount()).isEqualByComparingTo("17.50");
        assertThat(price.retailUsd()).isEqualByComparingTo("17.50");
        assertThat(price.labelingFormatted()).isEqualTo("2.00");
        assertThat(price.repackagingFormatted()).isEqualTo("0.50");
    }

    @Test
    @DisplayName("el valor del producto manda sobre el global, también cuando es cero")
    void theProductOneWins() {
        rebuild(new Amounts(new BigDecimal("2"), new BigDecimal("0.5")), withoutDiscount());

        // Etiquetado propio 1,5; reempaquetado propio 0 (un cero escrito NO hereda, que sería 0,5).
        PricedAmount price = pricingService.priceFor(product("10.00", new BigDecimal("1.5"), BigDecimal.ZERO));

        assertThat(price.displayAmount()).isEqualByComparingTo("16.50");
        assertThat(price.labelingFormatted()).isEqualTo("1.50");
        assertThat(price.repackagingFormatted()).isEqualTo("0.00");
    }

    @Test
    @DisplayName("el tramo de cantidad no los escala: se suman igual aunque el coste baje a la mitad")
    void theTierDoesNotScaleThem() {
        rebuild(new Amounts(new BigDecimal("2"), new BigDecimal("0.5")), withoutDiscount());
        ProductEntity p = product("10.00", null, null);

        // Un tramo que cobra la mitad: coste 5, margen interno 2,5 → 7,5 y los 2,5 de servicios ENTEROS.
        PricedAmount tier = pricingService.priceForSupplierAmount(p, null, new BigDecimal("5.00"), null);

        assertThat(tier.displayAmount()).isEqualByComparingTo("10.00");
        assertThat(tier.labelingFormatted()).isEqualTo("2.00");
        assertThat(tier.repackagingFormatted()).isEqualTo("0.50");
    }

    @Test
    @DisplayName("no llevan el factor de margen: con un margen comercial del doble se suman sin multiplicar")
    void withoutMarginFactor() {
        MarginService withMargin = mock(MarginService.class);
        // Margen comercial del 100 %: la base se duplica (factor 2).
        when(withMargin.apply(any(), any(), any())).thenAnswer(i -> {
            BigDecimal cost = i.getArgument(0);
            return new MarginService.PriceWithMargin(cost, cost.multiply(new BigDecimal("2")), null,
                    new BigDecimal("100"));
        });
        CustomsValuationService customs = mock(CustomsValuationService.class);
        PricingService withFactor = new PricingService(currencyService, withoutDiscount(), withMargin, customs,
                warehouseWith(new Amounts(new BigDecimal("2"), new BigDecimal("0.5"))), SaleTaxes.none());

        PricedAmount price = withFactor.priceFor(product("10.00", null, null));

        // base 20 + margen interno 5 × 2 = 10 → 30; más 2,5 de servicios SIN doblar (no 35).
        assertThat(price.displayAmount()).isEqualByComparingTo("32.50");
    }

    @Test
    @DisplayName("el precio base —el suelo de las campañas— lleva los servicios, y la campaña no baja de él")
    void theCampaignDoesNotGoBelowTheFloor() {
        PromotionService half = mock(PromotionService.class);
        // Una campaña salvaje del 50 % que respeta el suelo que se le pasa, como la real.
        when(half.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal price = i.getArgument(1);
            BigDecimal floor = i.getArgument(2);
            BigDecimal discounted = price.multiply(new BigDecimal("0.50")).max(floor);
            return new PromotionService.Discounted(price, discounted, new BigDecimal("50"), "Mitad", null);
        });
        rebuild(new Amounts(new BigDecimal("2"), new BigDecimal("0.5")), half);

        PricedAmount price = pricingService.priceFor(product("10.00", null, null));

        ArgumentCaptor<BigDecimal> floor = ArgumentCaptor.forClass(BigDecimal.class);
        verify(half).applyAutomatic(any(), any(), floor.capture());
        // 10 + 5 + 2 + 0,5 = 17,5: sin los servicios en el suelo, la campaña los regalaría.
        assertThat(floor.getValue()).isEqualByComparingTo("17.50");
        assertThat(price.displayAmount()).isEqualByComparingTo("17.50");
        assertThat(price.basePriceFormatted()).isEqualTo("17.50");
    }

    @Test
    @DisplayName("la ganancia los descuenta: lo cobrado menos coste, porte y servicios")
    void theProfitDeductsThem() {
        rebuild(new Amounts(new BigDecimal("2"), new BigDecimal("0.5")), withoutDiscount());

        PricedAmount price = pricingService.priceFor(product("10.00", null, null));

        // 17,5 cobrado − 10 de coste − 0 de porte − 2,5 de servicios = 5 (el margen interno).
        assertThat(price.profitFormatted()).isEqualTo("5.00");
    }

    @Test
    @DisplayName("las líneas del desglose suman EXACTAMENTE el total, con conversiones que dejan residuo")
    void theLinesAddUpToTheTotal() {
        // Cambios incómodos para forzar residuos de céntimo en cada línea.
        when(currencyService.toUsd(any(), anyString()))
                .thenAnswer(i -> ((BigDecimal) i.getArgument(0)).multiply(new BigDecimal("0.1379")));
        when(currencyService.usdToDisplay(any())).thenAnswer(i -> i.getArgument(0) == null
                ? null
                : ((BigDecimal) i.getArgument(0)).multiply(new BigDecimal("0.9213")).setScale(2, RoundingMode.HALF_UP));
        rebuild(new Amounts(new BigDecimal("0.3333"), new BigDecimal("1.7777")), withoutDiscount());
        ProductEntity p = product("37.37", null, null);
        p.setShippingCny(new BigDecimal("6.66"));
        p.setSurchargePct(new BigDecimal("12.345"));
        p.setShippingUserCny(new BigDecimal("1.11"));

        PricedAmount price = pricingService.priceFor(p);

        BigDecimal sum = BigDecimal.ZERO;
        for (String line : List.of(price.baseFormatted(), price.internalMarginFormatted(), price.shippingFormatted(),
                price.surchargeFormatted(), price.profitMarginFormatted(), price.shippingUserFormatted(),
                price.dutyUserFormatted(), price.labelingFormatted(), price.repackagingFormatted())) {
            sum = sum.add(new BigDecimal(line));
        }
        assertThat(sum.setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal(price.displayFormatted()));
        // Y cada servicio es una línea de verdad, no cero.
        assertThat(new BigDecimal(price.labelingFormatted())).isPositive();
        assertThat(new BigDecimal(price.repackagingFormatted())).isPositive();
    }

    private WarehouseServiceSettingService warehouseWith(Amounts amounts) {
        WarehouseServiceSettingService s = mock(WarehouseServiceSettingService.class);
        Mockito.lenient().when(s.amountsCny()).thenReturn(amounts);
        return s;
    }

    private static ProductEntity product(String cost, BigDecimal labelling, BigDecimal repacking) {
        BigDecimal price = new BigDecimal(cost);
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(price).currency("CNY")
                .internalMarginPct(new BigDecimal("50")).surchargePct(BigDecimal.ZERO).build();
        p.setLabelingCny(labelling);
        p.setRepackagingCny(repacking);
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(price).stock(5)
                .options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }
}
