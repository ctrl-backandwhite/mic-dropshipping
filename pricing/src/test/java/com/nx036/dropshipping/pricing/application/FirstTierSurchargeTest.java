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
 * El recargo propio del PRIMER tramo.
 *
 * <p>El cambio del 23-sep-2026 dice que el recargo «deja de ser uno por producto y pasa a poder
 * fijarse POR TRAMO». Estas pruebas comprueban que eso vale también para el primer escalón, que es
 * el que tienen TODOS los productos: si sólo funcionase del segundo en adelante, escribir un
 * recargo para 1-9 unidades se guardaría en la base y no se cobraría, sin ningún error.
 */
class FirstTierSurchargeTest {

    private PricingService pricingService;
    private MarginService marginService;

    @BeforeEach
    void setup() {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(
                i -> new MarginService.PriceWithMargin(i.getArgument(0), i.getArgument(0), null, BigDecimal.ZERO));

        CustomsValuationService customs = mock(CustomsValuationService.class);
        lenient().when(customs.perArticleFeeUsdCents(any())).thenReturn(0);

        PromotionService withoutPromos = mock(PromotionService.class);
        lenient().when(withoutPromos.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal price = i.getArgument(1);
            return new PromotionService.Discounted(price, price, BigDecimal.ZERO, null, null);
        });

        pricingService = new PricingService(currencyService, withoutPromos, marginService, customs,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class), SaleTaxes.none());
    }

    @Test
    @DisplayName("el recargo propio del primer tramo se cobra, no el del producto")
    void theFirstTierSurchargeIsCharged() {
        // Lo que se rompería: el administrador escribe 0,80 de recargo para 1-9 unidades, el valor
        // se guarda en `product_price_tier.surcharge_pct` y el cobro sigue usando el 50 % del
        // producto. Ningún error, ninguna traza: sólo un precio que no es el que se fijó.
        ProductEntity p = productWith(new BigDecimal("50.00"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, new BigDecimal("10.00"), new BigDecimal("8.00")),
                tier(p, 100, new BigDecimal("8.00"), null));

        PricedAmount price = pricingService.priceFor(p, p.getVariants().get(0), 1, ladder);

        // 10 de base + 0,80 del tramo (el 8 % de 10) = 10,80. Con el 50 % del producto, 15,00.
        assertThat(price.displayAmount()).isEqualByComparingTo("10.80");
    }

    @Test
    @DisplayName("sin recargo propio, el primer tramo hereda el del producto")
    void withoutOwnSurchargeTheFirstTierInherits() {
        // EL control: «nulo no es cero» también aquí. Sin esta prueba, hacer que el primer tramo
        // use siempre su columna pondría a cero el recargo de los 9.718 productos ya cargados, que
        // la tienen vacía.
        ProductEntity p = productWith(new BigDecimal("50.00"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, new BigDecimal("10.00"), null),
                tier(p, 100, new BigDecimal("8.00"), null));

        PricedAmount price = pricingService.priceFor(p, p.getVariants().get(0), 1, ladder);

        assertThat(price.displayAmount()).isEqualByComparingTo("15.00");
    }

    @Test
    @DisplayName("el envío de la variante manda sobre el del producto")
    void theVariantShippingOverridesTheProductOne() {
        // El envío chino se calcula por tramos de PESO y cada talla pesa lo suyo: la M paga 10 y la
        // XL 16. Sin esto el campo llega a la base, se pinta en el panel y el cobro sigue usando el
        // del producto — el importe existe y no se usa, que es la forma más cara de fallar porque
        // parece que está hecho.
        ProductEntity p = productWith(BigDecimal.ZERO);
        p.setShippingCny(new BigDecimal("6"));
        ProductVariantEntity heavy = p.getVariants().get(0);
        heavy.setShippingCny(new BigDecimal("16"));

        PricedAmount price = pricingService.priceFor(p, heavy);

        // 10 de base + 16 de envío de la variante = 26. Con el del producto saldrían 16.
        assertThat(price.displayAmount()).isEqualByComparingTo("26");
    }

    @Test
    @DisplayName("una variante sin envío propio usa el del producto")
    void aVariantWithoutOwnShippingUsesTheProductOne() {
        // EL control: «nulo no es cero», igual que con el recargo del tramo. Las 225.959 variantes
        // ya cargadas tienen la columna vacía, y darles envío cero las pondría a portes gratis.
        ProductEntity p = productWith(BigDecimal.ZERO);
        p.setShippingCny(new BigDecimal("6"));

        PricedAmount price = pricingService.priceFor(p, p.getVariants().get(0));

        assertThat(price.displayAmount()).isEqualByComparingTo("16");
    }

    private static ProductEntity productWith(BigDecimal productSurcharge) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(new BigDecimal("10.00"))
                .currency("CNY").surchargePct(productSurcharge).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("10.00"))
                .stock(5).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static ProductPriceTierEntity tier(ProductEntity p, int minQty, BigDecimal unitPrice,
            BigDecimal surcharge) {
        return ProductPriceTierEntity.builder().product(p).minQty(minQty).unitPrice(unitPrice).surchargePct(surcharge)
                .build();
    }
}
