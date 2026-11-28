package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.application.service.PricingService.PricedAmount;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService.Importes;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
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
class ServiciosDeAlmacenEnElPrecioTest {

    private CurrencyRateService currencyService;
    private WarehouseServiceSettingService almacen;
    private PromotionService promociones;
    private PricingService pricingService;

    @BeforeEach
    void setup() {
        currencyService = mock(CurrencyRateService.class);
        lenient().when(currencyService.toUsd(any(), anyString())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.usdToDisplay(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(anyString())).thenReturn("$");
        lenient().when(currencyService.formatDisplay(any(), any()))
                .thenAnswer(i -> i.getArgument(0) == null ? null : ((BigDecimal) i.getArgument(0)).toPlainString());
        reconstruye(new Importes(BigDecimal.ZERO, BigDecimal.ZERO), sinRebaja());
    }

    private void reconstruye(Importes global, PromotionService rebaja) {
        MarginService marginService = mock(MarginService.class);
        lenient().when(marginService.apply(any(), any(), any())).thenAnswer(
                i -> new MarginService.PriceWithMargin(i.getArgument(0), i.getArgument(0), null, BigDecimal.ZERO));
        CustomsValuationService aduanas = mock(CustomsValuationService.class);
        lenient().when(aduanas.perArticleFeeUsdCents(any())).thenReturn(0);
        almacen = mock(WarehouseServiceSettingService.class);
        lenient().when(almacen.importesCny()).thenReturn(global);
        promociones = rebaja;
        pricingService = new PricingService(currencyService, promociones, marginService, aduanas, almacen);
    }

    private static PromotionService sinRebaja() {
        PromotionService p = mock(PromotionService.class);
        lenient().when(p.applyAutomatic(any(), any(), any()))
                .thenAnswer(i -> PromotionService.Discounted.none(i.getArgument(1)));
        return p;
    }

    @Test
    @DisplayName("con los dos a cero el precio es idéntico al de antes del cambio")
    void conCeroNadaSeMueve() {
        PricedAmount precio = pricingService.priceFor(producto("10.00", null, null));

        // 10 de coste + 5 de margen interno (50 %). Si cambia, se rompió el «idéntico con cero» del contrato.
        assertThat(precio.displayAmount()).isEqualByComparingTo("15.00");
        assertThat(precio.retailUsd()).isEqualByComparingTo("15.00");
        assertThat(precio.etiquetadoFormatted()).isEqualTo("0.00");
        assertThat(precio.reempaquetadoFormatted()).isEqualTo("0.00");
    }

    @Test
    @DisplayName("un servicio sin fila global (nulo) cuenta como cero y no revienta")
    void globalNuloEsCero() {
        reconstruye(null, sinRebaja());

        assertThat(pricingService.priceFor(producto("10.00", null, null)).displayAmount())
                .isEqualByComparingTo("15.00");
    }

    @Test
    @DisplayName("el global se suma por unidad en el total cobrado")
    void elGlobalSeSuma() {
        reconstruye(new Importes(new BigDecimal("2"), new BigDecimal("0.5")), sinRebaja());

        PricedAmount precio = pricingService.priceFor(producto("10.00", null, null));

        assertThat(precio.displayAmount()).isEqualByComparingTo("17.50");
        assertThat(precio.retailUsd()).isEqualByComparingTo("17.50");
        assertThat(precio.etiquetadoFormatted()).isEqualTo("2.00");
        assertThat(precio.reempaquetadoFormatted()).isEqualTo("0.50");
    }

    @Test
    @DisplayName("el valor del producto manda sobre el global, también cuando es cero")
    void elDelProductoManda() {
        reconstruye(new Importes(new BigDecimal("2"), new BigDecimal("0.5")), sinRebaja());

        // Etiquetado propio 1,5; reempaquetado propio 0 (un cero escrito NO hereda, que sería 0,5).
        PricedAmount precio = pricingService.priceFor(producto("10.00", new BigDecimal("1.5"), BigDecimal.ZERO));

        assertThat(precio.displayAmount()).isEqualByComparingTo("16.50");
        assertThat(precio.etiquetadoFormatted()).isEqualTo("1.50");
        assertThat(precio.reempaquetadoFormatted()).isEqualTo("0.00");
    }

    @Test
    @DisplayName("el tramo de cantidad no los escala: se suman igual aunque el coste baje a la mitad")
    void elTramoNoLosEscala() {
        reconstruye(new Importes(new BigDecimal("2"), new BigDecimal("0.5")), sinRebaja());
        ProductEntity p = producto("10.00", null, null);

        // Un tramo que cobra la mitad: coste 5, margen interno 2,5 → 7,5 y los 2,5 de servicios ENTEROS.
        PricedAmount tramo = pricingService.priceForSupplierAmount(p, null, new BigDecimal("5.00"), null);

        assertThat(tramo.displayAmount()).isEqualByComparingTo("10.00");
        assertThat(tramo.etiquetadoFormatted()).isEqualTo("2.00");
        assertThat(tramo.reempaquetadoFormatted()).isEqualTo("0.50");
    }

    @Test
    @DisplayName("no llevan el factor de margen: con un margen comercial del doble se suman sin multiplicar")
    void sinFactorDeMargen() {
        MarginService conMargen = mock(MarginService.class);
        // Margen comercial del 100 %: la base se duplica (factor 2).
        when(conMargen.apply(any(), any(), any())).thenAnswer(i -> {
            BigDecimal coste = i.getArgument(0);
            return new MarginService.PriceWithMargin(coste, coste.multiply(new BigDecimal("2")), null,
                    new BigDecimal("100"));
        });
        CustomsValuationService aduanas = mock(CustomsValuationService.class);
        PricingService conFactor = new PricingService(currencyService, sinRebaja(), conMargen, aduanas,
                almacenCon(new Importes(new BigDecimal("2"), new BigDecimal("0.5"))));

        PricedAmount precio = conFactor.priceFor(producto("10.00", null, null));

        // base 20 + margen interno 5 × 2 = 10 → 30; más 2,5 de servicios SIN doblar (no 35).
        assertThat(precio.displayAmount()).isEqualByComparingTo("32.50");
    }

    @Test
    @DisplayName("el precio base —el suelo de las campañas— lleva los servicios, y la campaña no baja de él")
    void laCampanaNoBajaDelSuelo() {
        PromotionService mitad = mock(PromotionService.class);
        // Una campaña salvaje del 50 % que respeta el suelo que se le pasa, como la real.
        when(mitad.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal precio = i.getArgument(1);
            BigDecimal suelo = i.getArgument(2);
            BigDecimal rebajado = precio.multiply(new BigDecimal("0.50")).max(suelo);
            return new PromotionService.Discounted(precio, rebajado, new BigDecimal("50"), "Mitad", null);
        });
        reconstruye(new Importes(new BigDecimal("2"), new BigDecimal("0.5")), mitad);

        PricedAmount precio = pricingService.priceFor(producto("10.00", null, null));

        ArgumentCaptor<BigDecimal> suelo = ArgumentCaptor.forClass(BigDecimal.class);
        verify(mitad).applyAutomatic(any(), any(), suelo.capture());
        // 10 + 5 + 2 + 0,5 = 17,5: sin los servicios en el suelo, la campaña los regalaría.
        assertThat(suelo.getValue()).isEqualByComparingTo("17.50");
        assertThat(precio.displayAmount()).isEqualByComparingTo("17.50");
        assertThat(precio.precioBaseFormatted()).isEqualTo("17.50");
    }

    @Test
    @DisplayName("la ganancia los descuenta: lo cobrado menos coste, porte y servicios")
    void laGananciaLosDescuenta() {
        reconstruye(new Importes(new BigDecimal("2"), new BigDecimal("0.5")), sinRebaja());

        PricedAmount precio = pricingService.priceFor(producto("10.00", null, null));

        // 17,5 cobrado − 10 de coste − 0 de porte − 2,5 de servicios = 5 (el margen interno).
        assertThat(precio.gananciaFormatted()).isEqualTo("5.00");
    }

    @Test
    @DisplayName("las líneas del desglose suman EXACTAMENTE el total, con conversiones que dejan residuo")
    void lasLineasSumanElTotal() {
        // Cambios incómodos para forzar residuos de céntimo en cada línea.
        when(currencyService.toUsd(any(), anyString()))
                .thenAnswer(i -> ((BigDecimal) i.getArgument(0)).multiply(new BigDecimal("0.1379")));
        when(currencyService.usdToDisplay(any())).thenAnswer(i -> i.getArgument(0) == null
                ? null
                : ((BigDecimal) i.getArgument(0)).multiply(new BigDecimal("0.9213")).setScale(2, RoundingMode.HALF_UP));
        reconstruye(new Importes(new BigDecimal("0.3333"), new BigDecimal("1.7777")), sinRebaja());
        ProductEntity p = producto("37.37", null, null);
        p.setShippingCny(new BigDecimal("6.66"));
        p.setSurchargePct(new BigDecimal("12.345"));
        p.setShippingUserCny(new BigDecimal("1.11"));

        PricedAmount precio = pricingService.priceFor(p);

        BigDecimal suma = BigDecimal.ZERO;
        for (String linea : List.of(precio.baseFormatted(), precio.margenInternoFormatted(), precio.shippingFormatted(),
                precio.surchargeFormatted(), precio.margenGananciaFormatted(), precio.shippingUserFormatted(),
                precio.dutyUserFormatted(), precio.etiquetadoFormatted(), precio.reempaquetadoFormatted())) {
            suma = suma.add(new BigDecimal(linea));
        }
        assertThat(suma.setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal(precio.displayFormatted()));
        // Y cada servicio es una línea de verdad, no cero.
        assertThat(new BigDecimal(precio.etiquetadoFormatted())).isPositive();
        assertThat(new BigDecimal(precio.reempaquetadoFormatted())).isPositive();
    }

    private WarehouseServiceSettingService almacenCon(Importes importes) {
        WarehouseServiceSettingService s = mock(WarehouseServiceSettingService.class);
        Mockito.lenient().when(s.importesCny()).thenReturn(importes);
        return s;
    }

    private static ProductEntity producto(String coste, BigDecimal etiquetado, BigDecimal reempaquetado) {
        BigDecimal precio = new BigDecimal(coste);
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(precio).currency("CNY")
                .margenInternoPct(new BigDecimal("50")).surchargePct(BigDecimal.ZERO).build();
        p.setEtiquetadoCny(etiquetado);
        p.setReempaquetadoCny(reempaquetado);
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(precio).stock(5)
                .options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }
}
