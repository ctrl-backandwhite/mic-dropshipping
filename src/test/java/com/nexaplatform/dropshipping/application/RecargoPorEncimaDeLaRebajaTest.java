package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * La cuenta del precio, tal como la escribió el titular el 27-sep-2026.
 *
 * <pre>
 *     Base            20,00
 *     Envío china      1,00
 *     Margen interno   5,20
 *     Recargo          1,72
 *     -------------------------
 *                     27,92   «precio base al cual aplicar los descuentos, campañas
 *                              y cualquier rebaja»
 * </pre>
 *
 * <p>Dos reglas salen de ahí y las dos se fijan aquí:
 *
 * <ol>
 * <li>El PORCENTAJE se calcula sobre los 27,92, con el recargo dentro. Las dos bolsas de subvención
 * quedan fuera —esa es la regla hermana, en {@code RebajaNoTocaLosSubsidiosTest}—.
 * <li>El SUELO es base + envío + recargo, así que lo único que una campaña puede llegar a regalar es
 * el margen interno.
 * </ol>
 *
 * <p><b>Por qué hizo falta tocar el suelo.</b> Era solo la base, y con la campaña global del 30 % el
 * descuento caía por debajo de ella en casi todo el catálogo: el suelo recortaba, el precio quedaba
 * clavado en la base y daba EXACTAMENTE igual lo que se escribiera en el recargo. Medido en
 * preproducción sobre una ficha de ¥199 con el 7 % del producto y tramos al 15 % y al 5 %: los tres
 * tramos costaban lo mismo que sin recargo ninguno. El dueño escribía un porcentaje, veía la etiqueta
 * «Recargo 15 %» en la tarjeta del tramo, y el precio no se movía un céntimo. Nada lo decía.
 */
class RecargoPorEncimaDeLaRebajaTest {

    /** La campaña global que estaba viva cuando se destapó esto. */
    private static final BigDecimal REBAJA = new BigDecimal("0.70");

    private PricingService conCampana;
    private PricingService sinCampana;

    @BeforeEach
    void setup() {
        conCampana = servicioCon(true);
        sinCampana = servicioCon(false);
    }

    /** La hoja, línea a línea: el desglose tiene que dar sus cuatro cifras y sumar 27,92. */
    @Test
    @DisplayName("el precio base se compone como la hoja del titular: 20 + 1 + 5,20 + 1,72 = 27,92")
    void elPrecioBaseEsElDeLaHoja() {
        PricingService.PricedAmount precio = sinCampana.priceFor(productoDeLaHoja(new BigDecimal("8.600")));

        assertThat(precio.baseRetailUsd()).isEqualByComparingTo("20.00");
        assertThat(precio.shippingUsd()).isEqualByComparingTo("1.00");
        assertThat(precio.margenInternoUsd()).isEqualByComparingTo("5.20");
        assertThat(precio.surchargeUsd()).isEqualByComparingTo("1.72");
        assertThat(precio.displayAmount()).isEqualByComparingTo("27.92");
    }

    /**
     * EL FALLO que reportó el titular: subir el recargo no movía el precio.
     *
     * <p>Sin esta prueba, la forma fácil de «simplificar» el suelo es devolverlo a la base, y el
     * recargo volvería a ser decorativo en cuanto hubiera campaña.
     */
    @Test
    @DisplayName("con campaña viva, subir el recargo sigue subiendo el precio")
    void subirElRecargoMueveElPrecioAunqueHayaCampana() {
        BigDecimal conOchoComaSeis = conCampana.priceFor(productoDeLaHoja(new BigDecimal("8.600"))).displayAmount();
        BigDecimal conVeinte = conCampana.priceFor(productoDeLaHoja(new BigDecimal("20.000"))).displayAmount();

        // El 30 % sobre 27,92 son 19,54, por debajo del suelo 22,72 (20 + 1 + 1,72): se cobra el suelo.
        assertThat(conOchoComaSeis).isEqualByComparingTo("22.72");
        // Con el 20 % el recargo son 4,00 y el suelo sube a 25,00. Antes las dos cifras eran 20,00.
        assertThat(conVeinte).isEqualByComparingTo("25.00");
    }

    /** Y lo mismo por TRAMO, que es el caso concreto que reportó. */
    @Test
    @DisplayName("con campaña viva, el recargo del tramo mueve el precio de ese tramo")
    void elRecargoDelTramoMueveSuPrecio() {
        ProductEntity p = productoDeLaHoja(new BigDecimal("8.600"));
        List<ProductPriceTierEntity> conQuince = List.of(tramo(p, 1, "20.00", null), tramo(p, 10, "20.00", "15.000"));
        List<ProductPriceTierEntity> heredando = List.of(tramo(p, 1, "20.00", null), tramo(p, 10, "20.00", null));

        BigDecimal quince = conCampana.priceFor(p, p.getVariants().get(0), 10, conQuince).displayAmount();
        BigDecimal heredado = conCampana.priceFor(p, p.getVariants().get(0), 10, heredando).displayAmount();

        // El 15 % de 20 son 3,00 y el 8,6 % heredado 1,72: 1,28 de diferencia. Antes era CERO.
        assertThat(quince.subtract(heredado)).isEqualByComparingTo("1.28");
    }

    /**
     * Lo que una campaña SÍ puede regalar: el margen interno, y nada más.
     *
     * <p>Es la otra cara del suelo y conviene tenerla escrita: si alguien lo sube hasta incluir el
     * margen interno, las campañas dejarían de descontar nada y el escaparate anunciaría rebajas que
     * no existen.
     */
    @Test
    @DisplayName("la campaña puede llegar a regalar el margen interno entero, pero no más")
    void laCampanaSoloPuedeRegalarElMargenInterno() {
        // Un margen interno enorme deja sitio para que el 30 % no toque el suelo.
        ProductEntity generoso = productoDeLaHoja(new BigDecimal("8.600"));
        generoso.setMargenInternoPct(new BigDecimal("200.000"));

        PricingService.PricedAmount precio = conCampana.priceFor(generoso);

        // 20 + 1 + 40 + 1,72 = 62,72; el 30 % deja 43,90, muy por encima del suelo de 22,72.
        assertThat(precio.displayAmount()).isEqualByComparingTo("43.90");
        assertThat(precio.discountPercent()).isEqualTo(30);
    }

    /**
     * EL CONTROL, y hace falta: sin campaña el suelo no pinta nada y el precio es la suma limpia.
     *
     * <p>Si el arreglo hubiera tocado la composición en vez del suelo, aquí se vería —y movería el
     * precio de todo el catálogo que no está en campaña—.
     */
    @Test
    @DisplayName("sin campaña el precio no se mueve ni un céntimo")
    void sinCampanaNadaCambia() {
        assertThat(sinCampana.priceFor(productoDeLaHoja(new BigDecimal("8.600"))).displayAmount())
                .isEqualByComparingTo("27.92");
    }

    /**
     * La bolsa de subvención sigue fuera del porcentaje Y fuera del suelo.
     *
     * <p>Va en la misma docena de líneas que todo lo anterior: si alguien rehace el bloque, esta
     * prueba impide que se lleve por delante la regla hermana.
     */
    @Test
    @DisplayName("la bolsa de envío se cobra entera y no entra en la rebaja")
    void laBolsaSigueIntacta() {
        ProductEntity conBolsa = productoDeLaHoja(new BigDecimal("8.600"));
        conBolsa.setShippingUserCny(new BigDecimal("4.00"));

        BigDecimal conElla = conCampana.priceFor(conBolsa).displayAmount();
        BigDecimal sinElla = conCampana.priceFor(productoDeLaHoja(new BigDecimal("8.600"))).displayAmount();

        assertThat(conElla.subtract(sinElla)).isEqualByComparingTo("4.00");
    }

    /* ------------------ montaje ------------------ */

    /**
     * La moneda es la identidad y el margen comercial es 1, así que los números de las afirmaciones
     * son LOS DE LA HOJA y se pueden leer sin traducir nada.
     */
    private static PricingService servicioCon(boolean campanaViva) {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        MarginService marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(
                i -> new MarginService.PriceWithMargin(i.getArgument(0), i.getArgument(0), null, BigDecimal.ZERO));

        CustomsValuationService aduanas = mock(CustomsValuationService.class);
        lenient().when(aduanas.perArticleFeeUsdCents(any())).thenReturn(0);

        // El simulacro reproduce el SUELO de PromotionService.applyBest, que es la pieza que hacía
        // desaparecer el recargo: sin él, este fallo no se reproduce.
        PromotionService promociones = mock(PromotionService.class);
        lenient().when(promociones.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal precio = i.getArgument(1);
            BigDecimal suelo = i.getArgument(2);
            if (!campanaViva || precio == null || precio.signum() <= 0) {
                return new PromotionService.Discounted(precio, precio, BigDecimal.ZERO, null, null);
            }
            BigDecimal rebajado = precio.multiply(REBAJA).setScale(2, RoundingMode.HALF_UP);
            boolean recortada = suelo != null && suelo.signum() > 0 && rebajado.compareTo(suelo) < 0;
            if (recortada) {
                rebajado = suelo;
            }
            if (rebajado.compareTo(precio) >= 0) {
                return new PromotionService.Discounted(precio, precio, BigDecimal.ZERO, null, null);
            }
            BigDecimal pct = recortada
                    ? precio.subtract(rebajado).multiply(BigDecimal.valueOf(100)).divide(precio, 0, RoundingMode.DOWN)
                    : new BigDecimal("30");
            return new PromotionService.Discounted(precio, rebajado, pct, "Rebaja global", null);
        });

        return new PricingService(currencyService, promociones, marginService, aduanas);
    }

    /** La ficha de la hoja: base 20, porte del proveedor 1, margen interno 26 % (= 5,20). */
    private static ProductEntity productoDeLaHoja(BigDecimal recargoPct) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("HOJA").basePrice(new BigDecimal("20.00"))
                .currency("CNY").shippingCny(BigDecimal.ONE).margenInternoPct(new BigDecimal("26.000"))
                .surchargePct(recargoPct).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("20.00"))
                .stock(5).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static ProductPriceTierEntity tramo(ProductEntity p, int minQty, String unitPrice, String recargoPct) {
        return ProductPriceTierEntity.builder().product(p).minQty(minQty).unitPrice(new BigDecimal(unitPrice))
                .surchargePct(recargoPct != null ? new BigDecimal(recargoPct) : null).build();
    }
}
