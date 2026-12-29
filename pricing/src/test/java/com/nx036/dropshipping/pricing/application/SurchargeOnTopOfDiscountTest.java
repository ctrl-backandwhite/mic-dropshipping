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
 * quedan fuera —esa es la regla hermana, en {@code DiscountDoesNotTouchSubsidiesTest}—.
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
class SurchargeOnTopOfDiscountTest {

    /** La campaña global que estaba viva cuando se destapó esto: treinta PUNTOS de margen. */
    private static final BigDecimal POINTS = new BigDecimal("30");

    private PricingService withCampaign;
    private PricingService withoutCampaign;

    @BeforeEach
    void setup() {
        withCampaign = serviceWith(true);
        withoutCampaign = serviceWith(false);
    }

    /** La hoja, línea a línea: el desglose tiene que dar sus cuatro cifras y sumar 27,92. */
    @Test
    @DisplayName("el precio base se compone como la hoja del titular: 20 + 1 + 5,20 + 1,72 = 27,92")
    void theBasePriceIsTheSheetOne() {
        PricedAmount price = withoutCampaign.priceFor(productFromTheSheet(new BigDecimal("8.600")));

        // Se leen las LÍNEAS DEL DESGLOSE, que son las que ve el administrador y las que suman el
        // precio base. Los campos en dólares siguen llevando el margen dentro: son el importe que se
        // cobra, no la línea que se enseña.
        assertThat(new BigDecimal(price.baseFormatted())).isEqualByComparingTo("20.00");
        assertThat(new BigDecimal(price.shippingFormatted())).isEqualByComparingTo("1.00");
        assertThat(new BigDecimal(price.internalMarginFormatted())).isEqualByComparingTo("5.20");
        assertThat(new BigDecimal(price.surchargeFormatted())).isEqualByComparingTo("1.72");
        assertThat(new BigDecimal(price.basePriceFormatted())).isEqualByComparingTo("27.92");
    }

    /**
     * EL FALLO que reportó el titular: subir el recargo no movía el precio.
     *
     * <p>Sin esta prueba, la forma fácil de «simplificar» el suelo es devolverlo a la base, y el
     * recargo volvería a ser decorativo en cuanto hubiera campaña.
     */
    @Test
    @DisplayName("con campaña viva, subir el recargo sigue subiendo el precio")
    void raisingTheSurchargeMovesThePriceEvenWithACampaign() {
        BigDecimal withEightPointSix = withCampaign.priceFor(productFromTheSheet(new BigDecimal("8.600")))
                .displayAmount();
        BigDecimal withTwenty = withCampaign.priceFor(productFromTheSheet(new BigDecimal("20.000"))).displayAmount();

        // Con el 8,6 % el precio base es 27,92 (20 + 1 + 5,20 + 1,72) y la campaña de treinta puntos se
        // come el margen entero: se cobra el precio base.
        assertThat(withEightPointSix).isEqualByComparingTo("27.92");
        // Con el 20 % el recargo pasa a 4,00 y el precio base a 30,20. Antes las dos cifras coincidían.
        assertThat(withTwenty).isEqualByComparingTo("30.20");
        assertThat(withTwenty.subtract(withEightPointSix)).isEqualByComparingTo("2.28");
    }

    /** Y lo mismo por TRAMO, que es el caso concreto que reportó. */
    @Test
    @DisplayName("con campaña viva, el recargo del tramo mueve el precio de ese tramo")
    void theTierSurchargeMovesItsPrice() {
        ProductEntity p = productFromTheSheet(new BigDecimal("8.600"));
        List<ProductPriceTierEntity> withFifteen = List.of(tier(p, 1, "20.00", null), tier(p, 10, "20.00", "15.000"));
        List<ProductPriceTierEntity> inheriting = List.of(tier(p, 1, "20.00", null), tier(p, 10, "20.00", null));

        BigDecimal fifteen = withCampaign.priceFor(p, p.getVariants().get(0), 10, withFifteen).displayAmount();
        BigDecimal inherited = withCampaign.priceFor(p, p.getVariants().get(0), 10, inheriting).displayAmount();

        // El tramo con el 15 % propio sale MÁS BARATO que el que hereda, y esa es la regla nueva del
        // 28-sep-2026: su porcentaje sustituye a los del producto —margen interno del 26 % y recargo
        // del 8,6 %— en vez de sumarse al recargo. Antes la diferencia era +1,28; ahora es -3,92.
        //
        // Lo que importa no es la cifra sino el signo: escribir un porcentaje MENOR abarata. Con la
        // suma encarecía, y la tabla de cantidades se leía al revés.
        assertThat(fifteen.subtract(inherited)).isEqualByComparingTo("-3.92");
        assertThat(fifteen).isLessThan(inherited);
    }

    /**
     * Lo que una campaña SÍ puede regalar: el margen interno, y nada más.
     *
     * <p>Es la otra cara del suelo y conviene tenerla escrita: si alguien lo sube hasta incluir el
     * margen interno, las campañas dejarían de descontar nada y el escaparate anunciaría rebajas que
     * no existen.
     */
    @Test
    @DisplayName("la campaña regala el margen de ganancia y se para en el precio base")
    void theCampaignOnlyGivesAwayTheProfitMargin() {
        PricedAmount withIt = withCampaign.priceFor(productFromTheSheet(new BigDecimal("8.600")));
        PricedAmount withoutIt = withoutCampaign.priceFor(productFromTheSheet(new BigDecimal("8.600")));

        // Con campaña se paga el precio base pelado; sin ella, el precio base más el margen.
        assertThat(withIt.displayAmount()).isEqualByComparingTo("27.92");
        assertThat(withoutIt.displayAmount()).isGreaterThan(withIt.displayAmount());
        // Y lo regalado es EXACTAMENTE el margen de ganancia que enseña el desglose, ni un céntimo más.
        assertThat(withoutIt.displayAmount().subtract(withIt.displayAmount()))
                .isEqualByComparingTo(new BigDecimal(withoutIt.profitMarginFormatted()));
    }

    /**
     * EL CONTROL, y hace falta: sin campaña el suelo no pinta nada y el precio es la suma limpia.
     *
     * <p>Si el arreglo hubiera tocado la composición en vez del suelo, aquí se vería —y movería el
     * precio de todo el catálogo que no está en campaña—.
     */
    @Test
    @DisplayName("sin campaña el precio no se mueve ni un céntimo")
    void withoutCampaignNothingChanges() {
        PricedAmount price = withoutCampaign.priceFor(productFromTheSheet(new BigDecimal("8.600")));

        // 20 + 1 + 5,20 + 1,72 = 27,92 de precio base, y el margen de ganancia entero encima.
        assertThat(new BigDecimal(price.basePriceFormatted())).isEqualByComparingTo("27.92");
        assertThat(price.displayAmount()).isGreaterThan(new BigDecimal("27.92"));
        assertThat(price.discounted()).isFalse();
    }

    /**
     * La bolsa de subvención sigue fuera del porcentaje Y fuera del suelo.
     *
     * <p>Va en la misma docena de líneas que todo lo anterior: si alguien rehace el bloque, esta
     * prueba impide que se lleve por delante la regla hermana.
     */
    @Test
    @DisplayName("la bolsa de envío se cobra entera y no entra en la rebaja")
    void thePotStaysIntact() {
        ProductEntity withPot = productFromTheSheet(new BigDecimal("8.600"));
        withPot.setShippingUserCny(new BigDecimal("4.00"));

        BigDecimal withIt = withCampaign.priceFor(withPot).displayAmount();
        BigDecimal withoutIt = withCampaign.priceFor(productFromTheSheet(new BigDecimal("8.600"))).displayAmount();

        assertThat(withIt.subtract(withoutIt)).isEqualByComparingTo("4.00");
    }

    /* ------------------ montaje ------------------ */

    /**
     * La moneda es la identidad y el margen comercial es 1, así que los números de las afirmaciones
     * son LOS DE LA HOJA y se pueden leer sin traducir nada.
     */
    private static PricingService serviceWith(boolean liveCampaign) {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");
        // Formateo parseable: estas pruebas comparan importes leyendo las líneas del desglose, que es
        // como las lee el administrador. Sin esto vuelven null y revientan al construir el BigDecimal.
        lenient().when(currencyService.formatDisplay(Mockito.any(), Mockito.anyString()))
                .thenAnswer(i -> i.getArgument(0) == null
                        ? null
                        : ((BigDecimal) i.getArgument(0)).setScale(2, RoundingMode.HALF_UP).toPlainString());

        // UN 30 % DE MARGEN COMERCIAL, y hace falta: la campaña resta PUNTOS DE MARGEN, así que sin
        // margen no hay nada que recortar y estas pruebas medirían un precio que nadie rebaja.
        MarginService marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(i -> {
            BigDecimal cost = i.getArgument(0);
            return new MarginService.PriceWithMargin(cost, cost.multiply(new BigDecimal("1.30")), null,
                    new BigDecimal("30"));
        });

        CustomsValuationService customs = mock(CustomsValuationService.class);
        lenient().when(customs.perArticleFeeUsdCents(any())).thenReturn(0);

        // El simulacro reproduce el SUELO de PromotionService.applyBest, que es la pieza que hacía
        // desaparecer el recargo: sin él, este fallo no se reproduce.
        PromotionService promotions = mock(PromotionService.class);
        lenient().when(promotions.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal price = i.getArgument(1);
            BigDecimal floor = i.getArgument(2);
            if (!liveCampaign || price == null || price.signum() <= 0) {
                return new PromotionService.Discounted(price, price, BigDecimal.ZERO, null, null);
            }
            // PUNTOS DE MARGEN, igual que PromotionService desde el 27-sep-2026: se resta el
            // porcentaje del SUELO, no del precio. Con la fórmula vieja el simulacro dejaba el precio
            // por debajo del precio base y esta prueba medía algo que ya no ocurre.
            BigDecimal points = (floor != null && floor.signum() > 0 ? floor : price).multiply(POINTS)
                    .divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
            BigDecimal discounted = price.subtract(points).setScale(2, RoundingMode.HALF_UP);
            boolean trimmedOne = floor != null && floor.signum() > 0 && discounted.compareTo(floor) < 0;
            if (trimmedOne) {
                discounted = floor;
            }
            if (discounted.compareTo(price) >= 0) {
                return new PromotionService.Discounted(price, price, BigDecimal.ZERO, null, null);
            }
            BigDecimal pct = trimmedOne
                    ? price.subtract(discounted).multiply(BigDecimal.valueOf(100)).divide(price, 0, RoundingMode.DOWN)
                    : new BigDecimal("30");
            return new PromotionService.Discounted(price, discounted, pct, "Rebaja global", null);
        });

        return new PricingService(currencyService, promotions, marginService, customs,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class), SaleTaxes.none());
    }

    /** La ficha de la hoja: base 20, porte del proveedor 1, margen interno 26 % (= 5,20). */
    private static ProductEntity productFromTheSheet(BigDecimal surchargePct) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("HOJA").basePrice(new BigDecimal("20.00"))
                .currency("CNY").shippingCny(BigDecimal.ONE).internalMarginPct(new BigDecimal("26.000"))
                .surchargePct(surchargePct).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("20.00"))
                .stock(5).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static ProductPriceTierEntity tier(ProductEntity p, int minQty, String unitPrice, String surchargePct) {
        return ProductPriceTierEntity.builder().product(p).minQty(minQty).unitPrice(new BigDecimal(unitPrice))
                .surchargePct(surchargePct != null ? new BigDecimal(surchargePct) : null).build();
    }
}
