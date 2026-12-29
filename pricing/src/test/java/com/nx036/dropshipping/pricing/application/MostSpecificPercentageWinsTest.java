package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.WarehouseServiceSettingService;
import com.nx036.dropshipping.pricing.SaleTaxes;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Manda el porcentaje MÁS INMEDIATO: el del tramo sustituye al del producto, no se suma.
 *
 * <p>Regla del titular (28-sep-2026): «en los rangos no es la suma de los dos porcentajes, es el que
 * yo aplique»; «manda el porcentaje más inmediato».
 *
 * <p><b>Lo que se veía antes, medido en preproducción</b> sobre las chanclas 1060267486708: margen
 * interno del producto al 300 %, y un tramo de 300 unidades al que se le escribió un 200 %. Se
 * cobraban LOS DOS —8,59 € del producto más 5,44 € del tramo— y aquel tramo salía a <b>19,69 €</b>
 * cuando comprar UNA sola unidad costaba 14,82 €. Escribir un porcentaje MENOR encarecía el precio y
 * la tabla de cantidades se leía al revés.
 */
class MostSpecificPercentageWinsTest {

    private PricingService pricingService;

    @BeforeEach
    void setup() {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("€");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("es-ES");

        // Sin margen comercial: así lo que se mide es EXACTAMENTE el juego entre los porcentajes.
        MarginService marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(
                i -> new MarginService.PriceWithMargin(i.getArgument(0), i.getArgument(0), null, BigDecimal.ZERO));

        CustomsValuationService customs = mock(CustomsValuationService.class);
        lenient().when(customs.perArticleFeeUsdCents(any())).thenReturn(0);

        PromotionService withoutPromos = mock(PromotionService.class);
        lenient().when(withoutPromos.applyAutomatic(any(), any(), any()))
                .thenAnswer(i -> PromotionService.Discounted.none(i.getArgument(1)));

        pricingService = new PricingService(currencyService, withoutPromos, marginService, customs,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class), SaleTaxes.none());
    }

    /** EL CASO DEL TITULAR: el 200 % del tramo sustituye al 300 % del producto. */
    @Test
    @DisplayName("el porcentaje del tramo sustituye al del producto, no se suma")
    void theTierOneReplacesTheProductOne() {
        ProductEntity p = flipFlops();
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, "100", null), tier(p, 300, "100", "200"));

        PricedAmount one = pricingService.priceFor(p, p.getVariants().get(0), 1, ladder);
        PricedAmount threeHundred = pricingService.priceFor(p, p.getVariants().get(0), 300, ladder);

        // Coste 100 y porte 10. Una unidad: 100 + 10 + 300 % de margen interno = 410.
        assertThat(one.displayAmount()).isEqualByComparingTo("410.00");
        // El tramo: 100 + 10 + 200 % = 310. Antes salía 610, sumando los dos porcentajes.
        assertThat(threeHundred.displayAmount()).isEqualByComparingTo("310.00");
    }

    /**
     * Y la consecuencia que el titular quería: con un porcentaje MENOR, el tramo cuesta MENOS.
     *
     * <p>Es lo que promete una tabla de cantidades y lo que dejó de cumplirse cuando los dos
     * porcentajes se sumaban.
     */
    @Test
    @DisplayName("un porcentaje menor en el tramo abarata, no encarece")
    void aLowerPercentageMakesItCheaper() {
        ProductEntity p = flipFlops();
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, "100", null), tier(p, 300, "100", "200"));

        BigDecimal one = pricingService.priceFor(p, p.getVariants().get(0), 1, ladder).displayAmount();
        BigDecimal many = pricingService.priceFor(p, p.getVariants().get(0), 300, ladder).displayAmount();

        assertThat(many).isLessThan(one);
    }

    /** El recargo del producto tampoco se acumula: el del tramo es EL porcentaje de ese tramo. */
    @Test
    @DisplayName("el recargo del producto no se suma al porcentaje del tramo")
    void theProductSurchargeIsNotAdded() {
        ProductEntity p = flipFlops();
        p.setSurchargePct(new BigDecimal("50"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, "100", null), tier(p, 300, "100", "200"));

        PricedAmount threeHundred = pricingService.priceFor(p, p.getVariants().get(0), 300, ladder);

        // Sigue siendo 310: el 50 % de recargo del producto no entra donde el tramo ya manda.
        assertThat(threeHundred.displayAmount()).isEqualByComparingTo("310.00");
        assertThat(threeHundred.surchargeUsd()).isEqualByComparingTo("0");
    }

    /**
     * SIN porcentaje propio, el tramo HEREDA los del producto. Nulo y cero son cosas distintas.
     *
     * <p>Sin este control, la forma fácil de cumplir la regla es tratar el nulo como un cero, y eso
     * dejaría sin margen interno a los miles de tramos que hoy heredan.
     */
    @Test
    @DisplayName("un tramo sin porcentaje propio hereda los del producto")
    void withoutOwnPercentageItInherits() {
        ProductEntity p = flipFlops();
        p.setSurchargePct(new BigDecimal("50"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, "100", null), tier(p, 300, "80", null));

        PricedAmount threeHundred = pricingService.priceFor(p, p.getVariants().get(0), 300, ladder);

        // Coste 80 (el 80 % del tramo), porte 10, margen interno 300 % = 240 y recargo 50 % = 40.
        assertThat(threeHundred.displayAmount()).isEqualByComparingTo("370.00");
    }

    /** Y un CERO escrito a mano en el tramo es un cero de verdad, no «hereda». */
    @Test
    @DisplayName("un cero en el tramo anula los porcentajes del producto")
    void aZeroInTheTierCancels() {
        ProductEntity p = flipFlops();
        p.setSurchargePct(new BigDecimal("50"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, "100", null), tier(p, 300, "100", "0"));

        PricedAmount threeHundred = pricingService.priceFor(p, p.getVariants().get(0), 300, ladder);

        // Solo coste y porte: 100 + 10.
        assertThat(threeHundred.displayAmount()).isEqualByComparingTo("110.00");
    }

    /** Chanclas de coste 100 con porte 10 y el margen interno del titular al 300 %. */
    private static ProductEntity flipFlops() {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("1060267486708")
                .basePrice(new BigDecimal("100.00")).currency("CNY").shippingCny(new BigDecimal("10.00"))
                .internalMarginPct(new BigDecimal("300")).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("100.00"))
                .stock(5).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static ProductPriceTierEntity tier(ProductEntity p, int minQty, String unitPrice, String pct) {
        return ProductPriceTierEntity.builder().product(p).minQty(minQty).unitPrice(new BigDecimal(unitPrice))
                .surchargePct(pct != null ? new BigDecimal(pct) : null).build();
    }
}
