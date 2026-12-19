package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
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
 * Una rebaja NUNCA se descuenta de las bolsas de subvención.
 *
 * <p>Regla del titular (27-sep-2026): «el porcentaje se calcula sobre el precio base del producto
 * —base, envío, margen interno y recargo—; el subsidio de envío y el de arancel no entran». Lo dijo
 * con el motivo delante: <b>«porque nos vamos a pérdida»</b>.
 *
 * <p>Y es literal. Esas bolsas no son margen: son dinero que el comprador ADELANTA y que se gasta
 * íntegro en el porte y en el arancel de su propio pedido. Rebajarlas significa cobrar menos de lo
 * que después hay que pagar, así que no adelgazan el beneficio — lo ponen en negativo. Medido en
 * preproducción: 28 fichas con bolsa, hasta 40 CNY cada una; una campaña del 30 % se llevaba 12 CNY
 * por unidad vendida de dinero que no era nuestro.
 */
class RebajaNoTocaLosSubsidiosTest {

    private PricingService pricingService;

    @BeforeEach
    void setup() {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        MarginService marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(
                i -> new MarginService.PriceWithMargin(i.getArgument(0), i.getArgument(0), null, BigDecimal.ZERO));

        CustomsValuationService aduanas = mock(CustomsValuationService.class);
        // Un destino que SÍ cobra derecho por artículo, o la bolsa de arancel no se cobraría y esta
        // prueba mediría un caso que no existe.
        lenient().when(aduanas.perArticleFeeUsdCents(any())).thenReturn(325);
        // La condición del cargo por partida es la del importe por artículo: se deja la real sobre el importe simulado.
        lenient().when(aduanas.cobraArancelPorPartida(any())).thenCallRealMethod();

        PromotionService rebajaDel30 = mock(PromotionService.class);
        lenient().when(rebajaDel30.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal precio = i.getArgument(1);
            BigDecimal rebajado = precio.multiply(new BigDecimal("0.70"));
            return new PromotionService.Discounted(precio, rebajado, new BigDecimal("30"), "Rebaja global", null);
        });

        pricingService = new PricingService(currencyService, rebajaDel30, marginService, aduanas,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class));
    }

    /**
     * EL caso: con bolsas, la rebaja solo muerde el precio base y las bolsas llegan enteras.
     */
    @Test
    @DisplayName("la rebaja se calcula sobre el precio base y deja las bolsas intactas")
    void laRebajaNoTocaLasBolsas() {
        ProductEntity p = producto(new BigDecimal("10.00"), new BigDecimal("4.00"), new BigDecimal("3.00"));

        PricingService.PricedAmount precio = pricingService.priceFor(p);

        // Precio base = 10 de coste + 5 de margen interno (50 %) = 15. Rebajado un 30 % → 10,50.
        // Más las dos bolsas intactas, 4 + 3 = 7 → 17,50.
        assertThat(precio.displayAmount()).isEqualByComparingTo("17.50");
    }

    /**
     * EL control, y el que demuestra la pérdida: sin la regla, el total sería 2,10 menor.
     *
     * <p>Esos 2,10 son el 30 % de las bolsas —dinero que el comprador adelanta para pagar SU porte y
     * SU arancel—. Cobrarlo rebajado obliga a poner la diferencia de nuestro bolsillo.
     */
    @Test
    @DisplayName("sin la regla se regalarían 2,10 de las bolsas en cada venta")
    void loQueSeHabriaPerdido() {
        ProductEntity p = producto(new BigDecimal("10.00"), new BigDecimal("4.00"), new BigDecimal("3.00"));

        PricingService.PricedAmount precio = pricingService.priceFor(p);

        // Lo que daba antes: (15 + 7) × 0,70 = 15,40. Ahora 17,50. La diferencia es justo el 30 % de
        // las bolsas: 7 × 0,30 = 2,10.
        assertThat(precio.displayAmount().subtract(new BigDecimal("15.40"))).isEqualByComparingTo("2.10");
    }

    @Test
    @DisplayName("sin bolsas la rebaja se comporta igual que antes")
    void sinBolsasNadaCambia() {
        // EL control de no-regresión: la regla nueva no puede mover el precio de los productos que no
        // llevan bolsa, que son la inmensa mayoría del catálogo.
        ProductEntity p = producto(new BigDecimal("10.00"), BigDecimal.ZERO, BigDecimal.ZERO);

        PricingService.PricedAmount precio = pricingService.priceFor(p);

        assertThat(precio.displayAmount()).isEqualByComparingTo("10.50");
    }

    private static ProductEntity producto(BigDecimal coste, BigDecimal subsidioEnvio, BigDecimal subsidioArancel) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(coste).currency("CNY")
                .margenInternoPct(new BigDecimal("50")).surchargePct(BigDecimal.ZERO).shippingUserCny(subsidioEnvio)
                .dutyUserEur(subsidioArancel).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(coste).stock(5)
                .options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }
}
