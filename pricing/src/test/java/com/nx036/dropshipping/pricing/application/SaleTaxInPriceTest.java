package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.WarehouseServiceSettingService;
import com.nx036.dropshipping.pricing.SaleTaxes;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** El IVA del país va dentro del precio que se enseña y fuera de todo lo demás. */
@DisplayName("El precio lleva el IVA del país dentro")
class SaleTaxInPriceTest {

    private static final SaleTax SPAIN = SaleTax.includedAt(2100);

    private final CurrencyRateService currency = mock(CurrencyRateService.class);
    private final PromotionService promotions = mock(PromotionService.class);
    private final MarginService margins = mock(MarginService.class);
    private final CustomsValuationService customs = mock(CustomsValuationService.class);

    @BeforeEach
    void setUp() {
        when(currency.toUsd(any(), anyString())).thenAnswer(i -> i.getArgument(0));
        when(currency.usdToDisplay(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currency.symbolOf(anyString())).thenReturn("€");
        lenient().when(currency.localeOf(anyString())).thenReturn("es-ES");
        lenient().when(currency.formatDisplay(any(), anyString()))
                .thenAnswer(i -> i.getArgument(0) == null
                        ? null
                        : ((BigDecimal) i.getArgument(0)).setScale(2, RoundingMode.HALF_UP).toPlainString());
        // 20,00 de coste y 50 % de margen: 30,00 sin IVA.
        when(margins.apply(any(), any(), any())).thenAnswer(i -> {
            BigDecimal cost = i.getArgument(0);
            return new MarginService.PriceWithMargin(cost, cost.multiply(new BigDecimal("1.50")), null,
                    new BigDecimal("50"));
        });
        lenient().when(customs.perArticleFeeUsdCents(any())).thenReturn(0);
        discountTo(null);
    }

    @AfterEach
    void clearChannel() {
        PricingChannelHolder.clear();
    }

    /** {@code null}: sin rebaja. */
    private void discountTo(String discounted) {
        lenient().when(promotions.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal price = i.getArgument(1);
            return discounted == null
                    ? new PromotionService.Discounted(price, price, BigDecimal.ZERO, null, null)
                    : new PromotionService.Discounted(price, new BigDecimal(discounted), new BigDecimal("10"), "Rebaja",
                            null);
        });
    }

    private PricedAmount priceWith(SaleTax saleTax) {
        return priceWith(saleTax, null);
    }

    private PricedAmount priceWith(SaleTax saleTax, String dutySubsidy) {
        PricingService service = new PricingService(currency, promotions, margins, customs,
                mock(WarehouseServiceSettingService.class), SaleTaxes.always(saleTax));
        ProductEntity product = ProductEntity.builder().source("1688").externalId("IVA")
                .basePrice(new BigDecimal("20.00")).currency("CNY")
                .dutyUserEur(dutySubsidy == null ? null : new BigDecimal(dutySubsidy)).build();
        product.setVariants(List.of(ProductVariantEntity.builder().product(product).sku("SKU-1")
                .price(new BigDecimal("20.00")).stock(5).options(Map.of()).active(true).build()));
        return service.priceFor(product);
    }

    @Test
    @DisplayName("Se enseña con el IVA dentro, y el importe del que sale el cobro sigue sin él")
    void shownPriceIncludesTheTaxAndTheCanonicalOneDoesNot() {
        PricedAmount price = priceWith(SPAIN);

        assertThat(price.displayAmount()).isEqualByComparingTo("36.30");
        assertThat(price.displayFormatted()).isEqualTo("36.30");
        assertThat(price.retailUsd()).isEqualByComparingTo("30.00");
        assertThat(price.saleTax()).isEqualTo(SPAIN);
        assertThat(price.saleTaxFormatted()).isEqualTo("6.30");
    }

    @Test
    @DisplayName("Con rebaja, el IVA se pone sobre el precio rebajado y también sobre el tachado")
    void discountedAndStruckPricesBothIncludeTheTax() {
        discountTo("27.00");

        PricedAmount price = priceWith(SPAIN);

        assertThat(price.displayAmount()).isEqualByComparingTo("32.67");
        assertThat(price.originalFormatted()).isEqualTo("36.30");
        assertThat(price.discountPercent()).isEqualTo(10);
    }

    @Test
    @DisplayName("La ganancia no cambia: el IVA se liquida, no se gana")
    void profitLeavesTheTaxOut() {
        assertThat(priceWith(SPAIN).profitFormatted()).isEqualTo(priceWith(SaleTax.NONE).profitFormatted());
    }

    @Test
    @DisplayName("Si se paga al recibir, el precio va sin IVA y lo dice")
    void onDeliveryLeavesThePriceAlone() {
        PricedAmount price = priceWith(SaleTax.onDeliveryAt(1900));

        assertThat(price.displayAmount()).isEqualByComparingTo("30.00");
        assertThat(price.saleTax().onDelivery()).isTrue();
        assertThat(price.saleTaxFormatted()).isNull();
    }

    @Test
    @DisplayName("A las tiendas conectadas se les manda sin IVA: cada una pone el suyo")
    void integrationChannelNeverIncludesTheTax() {
        PricingChannelHolder.set(PriceRuleChannel.INTEGRATION);

        PricedAmount price = priceWith(SPAIN);

        assertThat(price.displayAmount()).isEqualByComparingTo("30.00");
        assertThat(price.saleTax()).isEqualTo(SaleTax.NONE);
    }

    @Test
    @DisplayName("El arancel que se cobrará aparte deja aquí su IVA: 36,30 + 1,05, y el arancel saldrá a 5,00")
    void uncoveredDutyLeavesItsTaxInThePrice() {
        when(customs.perArticleFeeUsdCents(any())).thenReturn(500);

        PricedAmount price = priceWith(SPAIN);

        assertThat(price.displayAmount()).isEqualByComparingTo("37.35");
        assertThat(price.saleTaxFormatted()).isEqualTo("7.35");
        assertThat(price.retailUsd()).isEqualByComparingTo("30.00");
        assertThat(price.uncoveredDutyCents()).isEqualTo(500);
    }

    @Test
    @DisplayName("Con el arancel cubierto a medias solo se añade el IVA de lo que falta, y cubierto entero, nada")
    void onlyTheUncoveredPartAddsTax() {
        when(customs.perArticleFeeUsdCents(any())).thenReturn(500);

        // (30,00 + 2,00) × 1,21 = 38,72, más el 21 % de los 3,00 que faltan.
        assertThat(priceWith(SPAIN, "2.00").displayAmount()).isEqualByComparingTo("39.35");
        PricedAmount covered = priceWith(SPAIN, "5.00");
        assertThat(covered.displayAmount()).isEqualByComparingTo("42.35");
        assertThat(covered.uncoveredDutyCents()).isZero();
    }

    @Test
    @DisplayName("Con rebaja, el IVA del arancel va igual en el precio y en el tachado")
    void discountLeavesTheDutyTaxAlone() {
        when(customs.perArticleFeeUsdCents(any())).thenReturn(500);
        discountTo("27.00");

        PricedAmount price = priceWith(SPAIN);

        assertThat(price.displayAmount()).isEqualByComparingTo("33.72");
        assertThat(price.originalFormatted()).isEqualTo("37.35");
    }

    @Test
    @DisplayName("Si el IVA se paga al recibir, el arancel no añade nada al precio")
    void onDeliveryAddsNoDutyTax() {
        when(customs.perArticleFeeUsdCents(any())).thenReturn(500);

        assertThat(priceWith(SaleTax.onDeliveryAt(1900)).displayAmount()).isEqualByComparingTo("30.00");
    }
}
