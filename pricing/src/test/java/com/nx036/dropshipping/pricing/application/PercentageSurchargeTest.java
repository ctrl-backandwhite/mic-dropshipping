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
 * El recargo, en porcentaje sobre el coste del proveedor.
 *
 * <p>Regla del titular (25-sep-2026): «el recargo por tramos debe aplicar por encima de cualquier
 * regla de precios, y si no hay nada aplica el global; y debe ser en porcentajes también, como el
 * margen interno».
 *
 * <p><b>Por qué se cambió.</b> Guardado como importe fijo en yuanes, el recargo no seguía al coste:
 * si el proveedor subía el precio, el recargo se quedaba donde estaba y había que rehacerlo a mano
 * producto a producto, o se desfasaba en silencio. Es el mismo defecto que tenía el margen interno
 * antes de la v174, y se arregla igual.
 *
 * <p>Medido sobre preproducción antes de trasladarlo: los 257 productos con recargo iban del 59 % al
 * 250 % de la base, así que —al revés que el margen interno, que valía 50 % clavado— el traslado tuvo
 * que ser producto a producto. Un porcentaje único habría movido el precio de casi todos.
 */
class PercentageSurchargeTest {

    private PricingService pricingService;

    @BeforeEach
    void setup() {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        MarginService marginService = mock(MarginService.class);
        // Sin margen comercial encima: así lo que se mide es EXACTAMENTE lo que aporta el recargo, sin
        // que el factor de la regla de precio lo enmascare.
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

    /**
     * LO QUE MOTIVÓ EL CAMBIO: el recargo sigue al coste solo.
     *
     * <p>Con el importe fijo, un producto que pasa de costar 10 a costar 20 seguía llevando el mismo
     * recargo: el cargo que el dueño había calibrado sobre un coste se quedaba a la mitad en
     * proporción, y nada avisaba. Esta prueba es la que se pondría roja si alguien volviera a guardar
     * un importe.
     */
    @Test
    @DisplayName("el recargo sigue al coste del proveedor sin que nadie lo toque")
    void theSurchargeFollowsTheCost() {
        ProductEntity cheap = productWith(new BigDecimal("10.00"), new BigDecimal("30.00"));
        ProductEntity expensive = productWith(new BigDecimal("20.00"), new BigDecimal("30.00"));

        assertThat(pricingService.priceFor(cheap).surchargeUsd()).isEqualByComparingTo("3.00");
        assertThat(pricingService.priceFor(expensive).surchargeUsd()).isEqualByComparingTo("6.00");
    }

    /**
     * EL CONTROL del sitio donde se suma: el recargo NO lleva margen encima.
     *
     * <p>Es un cargo directo que decide quien administra, no un coste de proveedor sobre el que se
     * gane. Si se multiplicara por el factor de margen —como sí hacen la base y el envío— el dueño
     * escribiría un 30 % y el cliente pagaría bastante más, sin que el desglose lo explicara.
     */
    @Test
    @DisplayName("el recargo se suma sin margen encima")
    void theSurchargeCarriesNoMargin() {
        ProductEntity p = productWith(new BigDecimal("10.00"), new BigDecimal("30.00"));

        PricedAmount price = pricingService.priceFor(p);

        // 10,00 de base + 3,00 de recargo = 13,00 exactos.
        assertThat(price.surchargeUsd()).isEqualByComparingTo("3.00");
        assertThat(price.displayAmount()).isEqualByComparingTo("13.00");
    }

    /**
     * EL RECARGO DEL TRAMO MANDA, que es lo que pidió el titular: por encima de cualquier otra regla.
     *
     * <p>El tramo de cien unidades declara el suyo y se aplica ese, aunque el producto tenga otro.
     */
    @Test
    @DisplayName("el recargo del tramo manda sobre el global del producto")
    void theTierSurchargeWins() {
        ProductEntity p = productWith(new BigDecimal("10.00"), new BigDecimal("30.00"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, new BigDecimal("10.00"), null),
                tier(p, 100, new BigDecimal("10.00"), new BigDecimal("5.00")));

        PricedAmount hundred = pricingService.priceFor(p, p.getVariants().get(0), 100, ladder);

        // El 5 % del tramo sobre un coste de 10,00 son 0,50; con el 30 % del producto serían 3,00.
        //
        // Desde el 28-sep-2026 ese 5 % viaja en el MARGEN INTERNO y no en el recargo: manda el
        // porcentaje más inmediato, así que el del tramo sustituye a los del producto en vez de
        // sumarse. La línea de recargo queda a cero y el importe es el mismo 0,50 de siempre.
        assertThat(hundred.surchargeUsd()).isEqualByComparingTo("0");
        assertThat(hundred.displayAmount()).isEqualByComparingTo("10.50");
    }

    @Test
    @DisplayName("sin recargo propio, el tramo hereda el global")
    void withoutOwnSurchargeTheTierInherits() {
        // EL control de la precedencia: «nulo no es cero». Si el tramo sin recargo propio se tomara
        // como un cero, los 3.240 tramos que hoy heredan dejarían de cobrar el recargo del producto.
        ProductEntity p = productWith(new BigDecimal("10.00"), new BigDecimal("30.00"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, new BigDecimal("10.00"), null),
                tier(p, 100, new BigDecimal("10.00"), null));

        PricedAmount hundred = pricingService.priceFor(p, p.getVariants().get(0), 100, ladder);

        assertThat(hundred.surchargeUsd()).isEqualByComparingTo("3.00");
    }

    @Test
    @DisplayName("un cero en el tramo anula el recargo del producto")
    void aZeroOnTheTierCancelsTheGlobalOne() {
        // Cero y nulo dicen cosas distintas, y aquí se ve la diferencia: cero es una decisión —«este
        // tramo no lleva cargo»— y tiene que poder escribirse aunque el producto sí lo tenga.
        ProductEntity p = productWith(new BigDecimal("10.00"), new BigDecimal("30.00"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, new BigDecimal("10.00"), null),
                tier(p, 100, new BigDecimal("10.00"), BigDecimal.ZERO));

        PricedAmount hundred = pricingService.priceFor(p, p.getVariants().get(0), 100, ladder);

        assertThat(hundred.surchargeUsd()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("un producto sin porcentaje no paga recargo, y no se le inventa uno")
    void withoutPercentageThereIsNoSurcharge() {
        // Nulo aporta CERO. Lo contrario —un porcentaje por defecto— encarecería en silencio a
        // cualquier producto al que le falte el dato, que es justo lo que no puede hacer un cambio
        // que solo pretende cambiar la unidad en la que se guarda un número.
        ProductEntity p = productWith(new BigDecimal("10.00"), null);

        PricedAmount price = pricingService.priceFor(p);

        assertThat(price.surchargeUsd()).isEqualByComparingTo("0");
        assertThat(price.displayAmount()).isEqualByComparingTo("10.00");
    }

    /**
     * En la tabla de cantidades el recargo BAJA con el tramo, igual que el coste.
     *
     * <p>Es la consecuencia de calcularlo sobre el importe que se está tarificando, y es lo que se
     * espera de un porcentaje: quien compra al por mayor no paga el recargo del precio unitario.
     */
    @Test
    @DisplayName("el recargo baja con el tramo en la misma proporción que el coste")
    void theSurchargeDropsWithTheTier() {
        ProductEntity p = productWith(new BigDecimal("10.00"), new BigDecimal("30.00"));
        List<ProductPriceTierEntity> ladder = List.of(tier(p, 1, new BigDecimal("10.00"), null),
                tier(p, 100, new BigDecimal("8.00"), null));

        PricedAmount one = pricingService.priceFor(p, p.getVariants().get(0), 1, ladder);
        PricedAmount hundred = pricingService.priceFor(p, p.getVariants().get(0), 100, ladder);

        // El coste baja de 10,00 a 8,00 —el 80 %— y el recargo de 3,00 a 2,40, el mismo 80 %.
        assertThat(one.surchargeUsd()).isEqualByComparingTo("3.00");
        assertThat(hundred.surchargeUsd()).isEqualByComparingTo("2.40");
    }

    /**
     * El recargo REAL más alto del catálogo, que es de cuatro cifras.
     *
     * <p>Lo destapó el despliegue a preproducción: la columna se declaró `numeric(6,3)` copiando la del
     * margen interno, y el traslado abortó entero con «numeric field overflow». La causa de fondo fue
     * medir mal —se tomaron los diez porcentajes MÁS FRECUENTES por los extremos del rango—, y el
     * máximo de verdad es una ficha de base ¥7,10 con ¥78 de recargo: el 1.098,6 %.
     *
     * <p>Esta prueba fija que un recargo de cuatro cifras se tarifica sin perder precisión. La anchura
     * de la columna la fija la v176 con `numeric(9,3)`.
     */
    @Test
    @DisplayName("un recargo de cuatro cifras, como el mayor del catálogo, se cobra entero")
    void aFourDigitSurcharge() {
        ProductEntity p = productWith(new BigDecimal("7.10"), new BigDecimal("1098.592"));

        PricedAmount price = pricingService.priceFor(p);

        // El importe que tenía esa ficha eran 78,00, y vuelve a salir 78,00 AL CÉNTIMO. No al bit: el
        // traslado guarda el porcentaje con tres decimales —1.098,592 en vez de 1.098,59154929…— y esa
        // poda deja un residuo de 0,000032. Se lo come el redondeo a céntimos con el que se compone el
        // total, así que el precio no se mueve; pero conviene saber que el traslado es exacto al
        // céntimo y no más, porque «no se mueve ni un céntimo» es lo que promete la v176.
        assertThat(price.surchargeUsd().setScale(2, java.math.RoundingMode.HALF_UP)).isEqualByComparingTo("78.00");
    }

    private static ProductEntity productWith(BigDecimal cost, BigDecimal surchargePct) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(cost).currency("CNY")
                .surchargePct(surchargePct).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(cost).stock(5)
                .options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static ProductPriceTierEntity tier(ProductEntity p, int minQty, BigDecimal unitPrice,
            BigDecimal surchargePct) {
        return ProductPriceTierEntity.builder().product(p).minQty(minQty).unitPrice(unitPrice)
                .surchargePct(surchargePct).build();
    }
}
