package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.VariantView;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.SupplierMapper;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.WarehouseServiceSettingService;
import com.nx036.dropshipping.pricing.SaleTaxes;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import org.junit.jupiter.api.BeforeEach;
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
 * El envío nacional chino viaja POR VARIANTE, y tiene que llegar hasta lo que se pinta.
 *
 * <p>El scraper lo calcula por tramos de peso —6 CNY por debajo de 500 g, 10 hasta 1 kg, 16 por
 * encima— porque una misma ficha tiene tallas que pesan el doble que otras. Antes de esto el
 * ecommerce sólo conocía el envío del PRODUCTO, así que a la talla pesada se le cobraba el flete
 * de la ligera.
 *
 * <p>Lo que se rompería si estas pruebas fallasen: el importe llega a la base de datos, nadie lo
 * pinta, y el panel sigue enseñando un único envío para todas las variantes. Es el fallo más caro
 * de detectar, porque no hay error en ninguna parte — simplemente falta un número en la pantalla.
 */
class DomesticShippingPerVariantTest {

    private ProductMapper productMapper;

    @BeforeEach
    void setup() {
        SupplierMapper supplierMapper = mock(SupplierMapper.class);

        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        MarginService marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(inv -> new MarginService.PriceWithMargin(inv.getArgument(0), inv.getArgument(0), null,
                        BigDecimal.ZERO));

        CustomsValuationService customs = mock(CustomsValuationService.class);
        lenient().when(customs.perArticleFeeUsdCents(any())).thenReturn(0);
        PromotionService noPromotions = withoutPromotions();
        PricingService pricingService = new PricingService(currencyService, noPromotions, marginService, customs,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class), SaleTaxes.none());

        productMapper = new ProductMapper(supplierMapper, pricingService, currencyService,
                mock(com.nx036.dropshipping.catalog.application.service.EuComplianceService.class));
    }

    @Test
    void whatIsShownForAVariantCarriesItsOwnShipping() {
        ProductVariantEntity v = variantWith(new BigDecimal("10"), 800);

        VariantView view = productMapper.toVariantView(v.getProduct(), v, "es");

        assertThat(view.shippingCny()).isEqualByComparingTo("10");
    }

    @Test
    void twoVariantsOfTheSameProductShowDifferentAmounts() {
        // EL caso que motivó todo: una talla de 800 g y otra de 1,2 kg no cuestan lo mismo de
        // enviar. Si esta prueba fallase volveríamos a un único importe por ficha y la diferencia
        // la pagaría el vendedor en cada pedido de la talla grande.
        ProductVariantEntity light = variantWith(new BigDecimal("10"), 800);
        ProductVariantEntity heavy = variantWith(new BigDecimal("16"), 1200);

        VariantView lightView = productMapper.toVariantView(light.getProduct(), light, "es");
        VariantView heavyView = productMapper.toVariantView(heavy.getProduct(), heavy, "es");

        assertThat(lightView.shippingCny()).isEqualByComparingTo("10");
        assertThat(heavyView.shippingCny()).isEqualByComparingTo("16");
    }

    @Test
    void aVariantWithoutItsOwnShippingShowsEmptyNotZero() {
        // Un cero dice "el envío es gratis" y un vacío dice "esta variante no declara envío
        // propio". Confundirlos haría que las 225.959 variantes ya cargadas —que no traen el
        // campo— apareciesen como envío gratuito en el panel.
        ProductVariantEntity v = variantWith(null, 300);

        VariantView view = productMapper.toVariantView(v.getProduct(), v, "es");

        assertThat(view.shippingCny()).isNull();
    }

    /** Sin promociones, pero con un descuento neutro: un mock a secas devuelve null y revienta. */
    private static PromotionService withoutPromotions() {
        PromotionService p = mock(PromotionService.class);
        lenient().when(p.applyAutomatic(any(), any(), any())).thenAnswer(inv -> {
            BigDecimal price = inv.getArgument(1);
            return new PromotionService.Discounted(price, price, BigDecimal.ZERO, null, null);
        });
        return p;
    }

    @Test
    void theBackendExportDoesNotLoseEachVariantShipping() {
        // Lo que se rompería: el backend re-exporta el catálogo en el mismo formato bulk que
        // importa, y ese volcado es lo que se vuelve a subir. Si el envío por variante no sale,
        // cada ida y vuelta lo borra en silencio — y el dato sólo se echa de menos cuando llega la
        // factura del transportista.
        ProductVariantEntity v = variantWith(new java.math.BigDecimal("16"), 1200);

        com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn exported = new com.nx036.dropshipping.catalog.api.mapper.ProductBulkExportMapper()
                .toBulk(v.getProduct(), List.of(), List.of(), List.of(), List.of());

        assertThat(exported.getVariants().get(0).getShippingCny()).isEqualByComparingTo("16");
    }

    private static ProductVariantEntity variantWith(BigDecimal shipment, Integer weightGrams) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(new BigDecimal("10"))
                .currency("CNY").build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("10"))
                .stock(5).options(Map.of("Talla", "M")).weightGrams(weightGrams).shippingCny(shipment).active(true)
                .build();
        p.setVariants(List.of(v));
        return v;
    }
}
