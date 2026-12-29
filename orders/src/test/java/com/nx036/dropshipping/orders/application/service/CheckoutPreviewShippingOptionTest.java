package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * El resumen del checkout se cotiza con la forma de envío que el cliente ha elegido.
 *
 * <p>Sin esto, el selector enseñaría una opción más cara mientras el total sigue calculado con la más
 * barata: el cliente elige «exprés», ve el precio de «económico» y descubre la diferencia en el cargo.
 * El importe del envío entra además en la base del impuesto, así que la cuenta entera depende de qué
 * canal se aplique — por eso se resuelve aquí, en el servidor, y no restando en el navegador.
 *
 * <p>El código llega del navegador y se revalida contra la cotización recién hecha, igual que al cobrar
 * ({@link ShippingOptionResolver}): un canal que no cotiza no se cobra, se cae a la más barata.
 */
class CheckoutPreviewShippingOptionTest {

    /** Cotización real de España: la línea de ropa es más barata y más rápida que la generalista. */
    private static final List<ShippingOption> OPTIONS = List.of(new ShippingOption("FZZXR", "Apparel line", 785, 5, 8),
            new ShippingOption("THPHR", "Global line", 821, 6, 10));

    private final ShippingQuoteService shipping = mock(ShippingQuoteService.class);
    private final CheckoutTotalsService totals = mock(CheckoutTotalsService.class, RETURNS_DEEP_STUBS);
    private final PricingService pricing = mock(PricingService.class, RETURNS_DEEP_STUBS);
    private final CurrencyRateService currency = mock(CurrencyRateService.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final ReferralProgram affiliate = mock(ReferralProgram.class);
    private final PromotionService promotions = mock(PromotionService.class);
    private final CustomsDutyLinesService dutyLines = new CustomsDutyLinesService(null);
    private final OrderAmounts orderAmounts = new OrderAmounts(currency);
    /**
     * La agrupación arancelaria no es lo que miden estas pruebas: el doble devuelve el título de
     * siempre, que es como se declaraba antes de que existieran los grupos.
     */
    private final CustomsDeclarationGroupService declarationGroups = mock(CustomsDeclarationGroupService.class);

    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    private final ProductPriceTierRepository tiers = mock(ProductPriceTierRepository.class);

    private final CheckoutPreviewService service = new CheckoutPreviewService(shipping, totals, subsidies(), pricing,
            currency, products, tiers, dutyLines, affiliate, promotions, orderAmounts, declarationGroups);

    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void cartOfOneProductWithTwoQuotedChannels() {
        ProductEntity product = mock(ProductEntity.class, RETURNS_DEEP_STUBS);
        lenient().when(products.findById(productId)).thenReturn(Optional.of(product));
        lenient().when(pricing.priceFor(any(), any()).retailUsd()).thenReturn(new BigDecimal("10.00"));
        lenient().when(pricing.priceFor(any(), any()).displayAmount()).thenReturn(new BigDecimal("10.00"));
        lenient().when(currency.usdToDisplay(any(BigDecimal.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(currency.usdTo(any(BigDecimal.class), anyString())).thenReturn(BigDecimal.ZERO);
        lenient().when(currency.decimalsOf(anyString())).thenReturn(2);
        // El desglose se calcula con la opción cotizada (la recotización por tope de valor declarado solo
        // la cambia si el reparto en bultos cambia): el doble devuelve la misma opción que recibe.
        lenient()
                .when(totals.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), any(), any(),
                        any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(
                        mock(CheckoutTotalsService.CheckoutTotals.class, RETURNS_DEEP_STUBS), inv.getArgument(4), null,
                        List.of(), 0));
        lenient().when(affiliate.referralDiscountCents(any(), anyLong())).thenReturn(0L);
        lenient().when(shipping.quote(anyString(), any())).thenReturn(
                new ShippingQuote(true, "ES", 785, "Standard Shipping", "Standard Shipping", 5, 8, "EU", OPTIONS));
    }

    private CheckoutPreviewService.Preview previewWith(String shippingOptionCode) {
        return service.compute("ES", null, List.of(new CheckoutPreviewService.Line(productId, null, 1)), null, null,
                shippingOptionCode, null);
    }

    /** La tarifa que el desglose ha usado como base del envío (y, con ella, de la base del impuesto). */
    private int usedRate() {
        ArgumentCaptor<Integer> shipment = ArgumentCaptor.forClass(Integer.class);
        verify(totals).computeWithCap(anyString(), any(), anyInt(), anyInt(), any(), shipment.capture(), any(), any(),
                any(), any(), any());
        return shipment.getValue();
    }

    @Test
    @DisplayName("elegir un canal más caro cotiza el resumen con SU tarifa, no con la más barata")
    void chosenOptionPrevailsInTheSummary() {
        CheckoutPreviewService.Preview preview = previewWith("THPHR");

        assertThat(usedRate()).isEqualTo(821);
        assertThat(preview.shippingOption().code()).isEqualTo("THPHR");
    }

    @Test
    @DisplayName("el desglose se calcula con el transportista de la opción cotizada")
    void theOptionCarrierReachesTheTaxCalculation() {
        // El régimen fiscal lo decide quien lleva el paquete. Si la vista previa no pasara el
        // transportista, el impuesto volvería a salir del país y el resumen cobraría IVA en un envío
        // que viaja con el impuesto a cargo del destinatario.
        lenient().when(shipping.quote(anyString(), any())).thenReturn(new ShippingQuote(true, "RS", 1819, "4PX", "4PX",
                15, 17, "EU", List.of(new ShippingOption("QC", "Standard", 1819, 15, 17, "FOURPX"))));
        CheckoutPreviewService.Preview preview = previewWith("QC");

        ArgumentCaptor<CheckoutTotalsService.ShippingCharge> shipment = ArgumentCaptor
                .forClass(CheckoutTotalsService.ShippingCharge.class);
        verify(totals).computeWithCap(anyString(), any(), anyInt(), anyInt(), any(), anyInt(), any(), any(), any(),
                shipment.capture(), any());
        assertThat(shipment.getValue().carrier()).isEqualTo("FOURPX").isEqualTo(preview.shippingOption().carrier());
        assertThat(shipment.getValue().channel()).isEqualTo("QC");
    }

    @Test
    @DisplayName("sin elegir nada se cotiza la más barata")
    void withoutChoiceTheCheapestIsQuoted() {
        CheckoutPreviewService.Preview preview = previewWith(null);

        assertThat(usedRate()).isEqualTo(785);
        assertThat(preview.shippingOption().code()).isEqualTo("FZZXR");
    }

    @Test
    @DisplayName("un canal que no cotiza no rebaja el envío: se cae a la más barata")
    void aMadeUpChannelDoesNotMakeTheSummaryCheaper() {
        // El intento evidente: mandar un postal barato para que el checkout enseñe menos envío.
        CheckoutPreviewService.Preview preview = previewWith("CNDWA");

        assertThat(usedRate()).isEqualTo(785);
        assertThat(preview.shippingOption().code())
                .as("el checkout tiene que poder marcar la que de verdad se está cobrando").isEqualTo("FZZXR");
    }

    @Test
    @DisplayName("sin canales cotizados (tarifa de tabla de zonas) el envío sigue siendo el de la cotización")
    void withoutOptionsTheQuoteRateIsUsed() {
        lenient().when(shipping.quote(anyString(), any()))
                .thenReturn(new ShippingQuote(true, "ES", 750, "Standard Shipping", "Standard Shipping", 5, 12, "EU"));

        CheckoutPreviewService.Preview preview = previewWith("THPHR");

        assertThat(usedRate()).isEqualTo(750);
        assertThat(preview.shippingOption()).isNull();
    }

    @Test
    @DisplayName("un país sin cobertura no cobra envío aunque se pida un canal")
    void aCountryWithoutCoverageChargesNoShipping() {
        lenient().when(shipping.quote(anyString(), any()))
                .thenReturn(new ShippingQuote(false, "CU", 0, null, null, 0, 0, null));

        previewWith("THPHR");

        verify(totals).computeWithCap(anyString(), any(), anyInt(), anyInt(), any(), eq(0), any(), any(), any(), any(),
                any());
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

    @Test
    @DisplayName("el filtro previo del contrato mide cada bulto con el descuento ya conocido, no el subtotal de lista")
    void optionFilterMeasuresEachParcelNet() {
        // Qué se rompía: el filtro y el Envio recibían el subtotal de lista (10,00), sin el descuento (2,00), y comparaban el
        // PEDIDO con un tope que es por bulto.
        org.mockito.Mockito.when(affiliate.referralDiscountCents(any(), anyLong())).thenReturn(200L);
        ProductEntity withoutSubsidy = mock(ProductEntity.class, RETURNS_DEEP_STUBS);
        lenient().when(withoutSubsidy.getDutyUserEur()).thenReturn(null);
        lenient().when(products.findById(productId)).thenReturn(Optional.of(withoutSubsidy));
        lenient().when(pricing.priceFor(any(), any(), anyInt(), any()).retailUsd()).thenReturn(new BigDecimal("10.00"));
        lenient().when(pricing.priceFor(any(), any(), anyInt(), any()).displayAmount())
                .thenReturn(new BigDecimal("10.00"));

        service.compute("ES", null, List.of(new CheckoutPreviewService.Line(productId, null, 1)), UUID.randomUUID(),
                null, "THPHR", null);

        verify(totals, org.mockito.Mockito.atLeastOnce()).optionsNotAcceptingValuePerParcel(any(), anyString(), any(),
                org.mockito.ArgumentMatchers.eq(200));
        ArgumentCaptor<CheckoutTotalsService.ShippingCharge> shipment = ArgumentCaptor
                .forClass(CheckoutTotalsService.ShippingCharge.class);
        verify(totals).computeWithCap(anyString(), any(), anyInt(), anyInt(), any(), anyInt(), any(), any(), any(),
                shipment.capture(), any());
        assertThat(shipment.getValue().declaredValueCents()).isEqualTo(800);
    }
}
