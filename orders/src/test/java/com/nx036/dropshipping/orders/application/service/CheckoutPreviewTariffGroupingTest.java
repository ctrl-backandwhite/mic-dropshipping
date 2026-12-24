package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.orders.application.service.CheckoutPreviewService.Line;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * La vista previa del checkout tiene que contar el arancel con la descripción con la que se va a
 * declarar de verdad, no con el título del producto.
 *
 * <p>Es el primero de los tres sitios que TIENEN que coincidir —vista previa, pedido y despacho—. Si
 * uno clasifica distinto que otro, el cliente ve un importe y se le cobra otro; ese descuadre ya ocurrió
 * una vez y por eso el conteo se hace por la terna completa.
 */
class CheckoutPreviewTariffGroupingTest {

    private final ShippingQuoteService shipping = mock(ShippingQuoteService.class, RETURNS_DEEP_STUBS);
    private final CheckoutTotalsService totals = mock(CheckoutTotalsService.class, RETURNS_DEEP_STUBS);
    private final PricingService pricing = mock(PricingService.class, RETURNS_DEEP_STUBS);
    private final CurrencyRateService currency = mock(CurrencyRateService.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final ReferralProgram affiliate = mock(ReferralProgram.class);
    private final PromotionService promotions = mock(PromotionService.class);
    private final CustomsDutyLinesService dutyLines = new CustomsDutyLinesService(null);
    private final OrderAmounts orderAmounts = new OrderAmounts(currency);
    private final CustomsDeclarationGroupService declarationGroups = mock(CustomsDeclarationGroupService.class);

    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    private final ProductPriceTierRepository tiers = mock(ProductPriceTierRepository.class);

    private final CheckoutPreviewService service = new CheckoutPreviewService(shipping, totals, subsidies(), pricing,
            currency, products, tiers, dutyLines, affiliate, promotions, orderAmounts, declarationGroups);

    private final UUID sneakers = UUID.randomUUID();
    private final UUID boxers = UUID.randomUUID();

    @Test
    void twoProductsOfTheSameGroupAreDeclaredAlikeAndPayOneDutyOnly() {
        // 3 EUR por LÍNEA de declaración: dos productos que viajan con la misma descripción son UNA
        // línea. Es lo que convierte los 5,99 EUR de un carrito de dos artículos en 3,00 EUR.
        catalogue(sneakers, "640520", "EVA slippers");
        catalogue(boxers, "620343", "Cotton boxers");
        when(declarationGroups.describeFor(any(), eq("ES"))).thenReturn("Men's knitted cotton garment");

        List<CustomsDutyLinesService.Line> lineas = service.customsLines(carrito(), "ES");

        assertThat(lineas).hasSize(2).extracting(CustomsDutyLinesService.Line::description)
                .containsOnly("Men's knitted cotton garment");
    }

    @Test
    void withoutApprovedGroupEachProductKeepsItsDescription() {
        catalogue(sneakers, "640520", "EVA slippers");
        catalogue(boxers, "620343", "Cotton boxers");
        when(declarationGroups.describeFor(any(), eq("ES")))
                .thenAnswer(inv -> DeclarationLine.descriptionOf(inv.getArgument(0)));

        List<CustomsDutyLinesService.Line> lineas = service.customsLines(carrito(), "ES");

        assertThat(lineas).extracting(CustomsDutyLinesService.Line::description)
                .containsExactlyInAnyOrder("EVA slippers", "Cotton boxers");
    }

    @Test
    void theDESTINATIONCountryReachesTheResolution() {
        // Sin el país no se pueden aplicar los apagados: un destino sacado de la agrupación seguiría
        // agrupando y cobraríamos de menos.
        catalogue(sneakers, "640520", "EVA slippers");
        when(declarationGroups.describeFor(any(), eq("FR"))).thenReturn("EVA slippers");

        service.customsLines(List.of(new Line(sneakers, null, 1)), "FR");

        org.mockito.Mockito.verify(declarationGroups).describeFor(any(), eq("FR"));
    }

    private List<Line> carrito() {
        return List.of(new Line(sneakers, null, 1), new Line(boxers, null, 1));
    }

    private void catalogue(UUID id, String hs, String titleEn) {
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setHsCode(hs);
        p.setCountryOfOrigin("CN");
        ProductTranslationEntity en = new ProductTranslationEntity();
        en.setLanguage("en");
        en.setTitle(titleEn);
        p.setTranslations(List.of(en));
        lenient().when(products.findById(id)).thenReturn(Optional.of(p));
        lenient().when(pricing.priceFor(any(), any()).retailUsd()).thenReturn(java.math.BigDecimal.ONE);
    }

    /**
     * La bolsa de subvención del envío, real y con su suelo puesto.
     *
     * <p>Real y no simulada a propósito: estas pruebas miden importes, y un doble que devolviera cero
     * escondería justo el descuento que hoy forma parte del desglose.
     */
    private static com.nx036.dropshipping.pricing.application.service.ProductSubsidyService subsidies() {
        com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService currency = org.mockito.Mockito
                .mock(com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService.class);
        org.mockito.Mockito.lenient()
                .when(currency.toUsd(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new java.math.BigDecimal("5.85"));
        // El país del precio cobra el cargo por partida (UE): el subsidio de arancel va en el precio.
        com.nx036.dropshipping.customs.application.service.CustomsValuationService customs = org.mockito.Mockito
                .mock(com.nx036.dropshipping.customs.application.service.CustomsValuationService.class);
        org.mockito.Mockito.lenient().when(customs.perArticleFeeUsdCents(org.mockito.ArgumentMatchers.any()))
                .thenReturn(500);
        return new com.nx036.dropshipping.pricing.application.service.ProductSubsidyService(currency, customs);
    }
}
