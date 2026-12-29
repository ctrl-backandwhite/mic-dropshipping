package com.nx036.dropshipping.orders.api.controller;

import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.orders.application.service.CheckoutPreviewService;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.NoShippingReason;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La cotización publica las formas de envío entre las que el cliente puede elegir, y recotiza con la
 * que elija.
 *
 * <p>Cada opción viaja con su importe YA FORMATEADO en la divisa del comprador, como el resto de los
 * precios del checkout: el navegador no convierte ni redondea nada. Lo que NO viaja es el nombre del
 * canal del transportista —«云途全球服装专线挂号»—: el código es un identificador interno para poder
 * emitir la guía por el mismo canal que se cotizó, y el texto que ve el cliente lo pone el front.
 */
class ShippingQuoteOptionsControllerTest {

    private static final List<ShippingOption> OPTIONS = List.of(
            new ShippingOption("FZZXR", "Apparel line", 785, 5, 8, "YUNEXPRESS", LineType.ROPA),
            new ShippingOption("THPHR", "Global line", 821, 6, 10, "YUNEXPRESS", LineType.GENERAL));

    private final CheckoutPreviewService checkoutPreview = mock(CheckoutPreviewService.class);
    private final ShippingQuoteService shippingQuoteService = mock(ShippingQuoteService.class);
    private final CountryTaxService countryTaxService = mock(CountryTaxService.class);
    private final PricingService pricingService = mock(PricingService.class);
    private final CurrencyRateService currencyService = mock(CurrencyRateService.class);

    private final ShippingQuoteController controller = new ShippingQuoteController(checkoutPreview,
            shippingQuoteService, countryTaxService, pricingService, currencyService);

    /** Vista previa mínima con las dos opciones cotizadas y {@code elegida} como la aplicada. */
    private static CheckoutPreviewService.Preview preview(ShippingOption chosen) {
        ShippingQuote quote = new ShippingQuote(true, "ES", 785, "Standard Shipping", "Standard Shipping", 5, 8, "EU",
                OPTIONS);
        CustomsValuation customs = new CustomsValuation("ES", TaxMode.DDP, 1000, false, null, 0, false, "150 EUR",
                true);
        CheckoutTotalsService.CheckoutTotals totals = new CheckoutTotalsService.CheckoutTotals(785, 0, 785, 375, 2100,
                customs);
        return new CheckoutPreviewService.Preview(quote, 1000, 0, 785, 375, 2100, new BigDecimal("10.00"),
                BigDecimal.ZERO, new BigDecimal("7.85"), new BigDecimal("3.75"), new BigDecimal("21.60"), totals, null,
                null, null, List.of(), chosen, 0);
    }

    @BeforeEach
    void euroCurrency() {
        lenient().when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        lenient().when(currencyService.usdToDisplay(any(BigDecimal.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.formatDisplay(any(BigDecimal.class), anyString()))
                .thenAnswer(i -> i.<BigDecimal>getArgument(0).toPlainString() + " €");
        lenient().when(checkoutPreview.compute(anyString(), nullable(String.class), any(),
                nullable(java.util.UUID.class), nullable(String.class), nullable(String.class), nullable(String.class)))
                .thenReturn(preview(OPTIONS.getFirst()));
    }

    private ShippingQuoteController.QuoteResponse quote(String shippingOptionCode) {
        return controller
                .quote(new ShippingQuoteController.QuoteRequest("ES", null, List.of(), null, shippingOptionCode, null),
                        null)
                .getBody();
    }

    @Test
    @DisplayName("cada opción dice qué empresa lleva el paquete, con un nombre presentable")
    void eachOptionSaysWhoCarriesIt() {
        // Decisión del dueño (19-ago-2026): el cliente ve con quién viaja su pedido. Se enseña el nombre
        // de la EMPRESA, no el código del canal («FZZXR» o «1868922929754472449» no le dicen nada a
        // nadie), y lo compone el backend: si lo maquillara el navegador, cada pantalla acabaría
        // llamándolo de una manera.
        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options().getFirst().carrierName()).isEqualTo("YunExpress");
    }

    @Test
    @DisplayName("cada opción lleva el identificador del transportista y su tipo de línea")
    void eachOptionExposesItsCarrierAndLineType() {
        // El front casa la opción por (transportista, código) y rotula «Línea de ropa · YunExpress» con
        // el tipo: ninguno de los dos puede deducirlo de carrierName, que es solo el nombre visible.
        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::carrier)
                .containsExactly("YUNEXPRESS", "YUNEXPRESS");
        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::lineType)
                .containsExactly(LineType.ROPA, LineType.GENERAL);
        assertThat(res.selectedShippingCarrier()).isEqualTo("YUNEXPRESS");
    }

    @Test
    @DisplayName("el transportista elegido llega a la vista previa junto con el código")
    void theChosenCarrierIsPassedToTheCalculation() {
        controller.quote(new ShippingQuoteController.QuoteRequest("ES", null, List.of(), null, "QC", "FOURPX"), null);

        ArgumentCaptor<String> carrier = ArgumentCaptor.forClass(String.class);
        verify(checkoutPreview).compute(anyString(), nullable(String.class), any(), nullable(java.util.UUID.class),
                nullable(String.class), nullable(String.class), carrier.capture());
        assertThat(carrier.getValue()).isEqualTo("FOURPX");
    }

    @Test
    @DisplayName("sin ningún canal para la mercancía, la respuesta dice por qué")
    void theResponseExposesTheBlockingReason() {
        ShippingQuote withoutChannel = ShippingQuote.unsupported("ES", NoShippingReason.PRODUCTO_SIN_PARTIDA);
        CustomsValuation customs = new CustomsValuation("ES", TaxMode.DDP, 1000, false, null, 0, false, "150 EUR",
                true);
        CheckoutTotalsService.CheckoutTotals totals = new CheckoutTotalsService.CheckoutTotals(0, 0, 0, 0, 1000,
                customs);
        when(checkoutPreview.compute(anyString(), nullable(String.class), any(), nullable(java.util.UUID.class),
                nullable(String.class), nullable(String.class), nullable(String.class)))
                .thenReturn(new CheckoutPreviewService.Preview(withoutChannel, 1000, 0, 0, 0, 0,
                        new BigDecimal("10.00"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        new BigDecimal("10.00"), totals, null, null, null, List.of(), null, 0));

        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.supported()).isFalse();
        assertThat(res.shippingBlockedReason()).isEqualTo(NoShippingReason.PRODUCTO_SIN_PARTIDA);
        assertThat(res.selectedShippingCarrier()).isNull();
    }

    @Test
    @DisplayName("un transportista sin nombre conocido no deja la opción sin rótulo")
    void unknownCarrier() {
        // Si mañana se añade un tercero y nadie se acuerda de darle nombre, la opción tiene que seguir
        // siendo comprensible en vez de enseñar un hueco o un identificador interno.
        ShippingQuote quote = new ShippingQuote(true, "ES", 785, "Standard Shipping", "Standard Shipping", 5, 8, "EU",
                List.of(new ShippingOption("X", "Otra", 785, 5, 8, "TRANSPORTISTA_NUEVO")));
        CustomsValuation customs = new CustomsValuation("ES", TaxMode.DDP, 1000, false, null, 0, false, "150 EUR",
                true);
        CheckoutTotalsService.CheckoutTotals totals = new CheckoutTotalsService.CheckoutTotals(785, 0, 785, 375, 2100,
                customs);
        lenient().when(checkoutPreview.compute(anyString(), nullable(String.class), any(),
                nullable(java.util.UUID.class), nullable(String.class), nullable(String.class), nullable(String.class)))
                .thenReturn(new CheckoutPreviewService.Preview(quote, 1000, 0, 785, 375, 2100, new BigDecimal("10.00"),
                        BigDecimal.ZERO, new BigDecimal("7.85"), new BigDecimal("3.75"), new BigDecimal("21.60"),
                        totals, null, null, null, List.of(), null, 0));

        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options().getFirst().carrierName()).isNotBlank();
    }

    /** Vista previa con una bolsa de envío de {@code bolsa} céntimos y la primera opción aplicada. */
    private void withShippingAllowance(int bag) {
        ShippingQuote quote = new ShippingQuote(true, "ES", 785, "Standard Shipping", "Standard Shipping", 5, 8, "EU",
                OPTIONS);
        CustomsValuation customs = new CustomsValuation("ES", TaxMode.DDP, 1000, false, null, 0, false, "150 EUR",
                true);
        int spent = Math.min(bag, 785);
        CheckoutTotalsService.CheckoutTotals totals = new CheckoutTotalsService.CheckoutTotals(785, 0, 785 - spent, 375,
                2100, customs, spent, 0);
        when(checkoutPreview.compute(anyString(), nullable(String.class), any(), nullable(java.util.UUID.class),
                nullable(String.class), nullable(String.class), nullable(String.class)))
                .thenReturn(new CheckoutPreviewService.Preview(quote, 1000, 0, 785 - spent, 375, 2100,
                        new BigDecimal("10.00"), BigDecimal.ZERO,
                        BigDecimal.valueOf(totals.saleTax().grossCents(785 - spent), 2), new BigDecimal("3.75"),
                        new BigDecimal("21.60"), totals, null, null, null, List.of(), OPTIONS.getFirst(), bag));
    }

    @Test
    @DisplayName("cada opción publica lo que el comprador paga por ella, con la bolsa de envío ya descontada")
    void eachOptionExposesItsNetPrice() {
        // Decisión del titular (19-nov-2026): el checkout enseña UN precio de envío, el que se paga. La
        // tarjeta de la opción decía «5,61 €» y el resumen «a pagar 2,34 €»: dos cifras para lo mismo. El
        // neto de cada opción no lo puede deducir el navegador, porque necesita la bolsa entera y no lo
        // gastado en la opción elegida.
        withShippingAllowance(327);

        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::netAmountUsdCents)
                .containsExactly(458, 494);
        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::netAmountFormatted)
                .containsExactly("5.54 €", "5.98 €");
        // El bruto sigue viajando: la app móvil y los socios lo leen.
        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::amountUsdCents)
                .containsExactly(785, 821);
    }

    @Test
    @DisplayName("el neto de la opción aplicada es el mismo importe que la línea de envío del resumen")
    void theNetOfTheAppliedOptionMatchesTheSummary() {
        // Si divergieran, la tarjeta y el resumen volverían a enseñar dos precios para el mismo envío.
        withShippingAllowance(327);

        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options().getFirst().netAmountFormatted()).isEqualTo(res.shippingNetFormatted());
    }

    @Test
    @DisplayName("una bolsa mayor que el porte deja la opción en cero, nunca en negativo")
    void theAllowanceDoesNotMakeShippingNegative() {
        // La bolsa cubre la opción barata entera y sobra: lo que sobra se descuenta de la cara, pero
        // ninguna puede bajar de cero —el sobrante es ganancia, no dinero a devolver—.
        withShippingAllowance(800);

        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::netAmountUsdCents)
                .containsExactly(0, 21);
        assertThat(res.options().getFirst().netAmountFormatted()).isEqualTo("0.00 €");
    }

    @Test
    @DisplayName("sin bolsa de envío el neto de cada opción es su precio íntegro")
    void withoutAllowanceTheNetEqualsTheGross() {
        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::netAmountUsdCents)
                .containsExactly(785, 821);
        assertThat(res.options()).extracting(ShippingQuoteController.ShippingOptionOut::netAmountFormatted)
                .containsExactly("9.50 €", "9.93 €");
    }

    @Test
    @DisplayName("la cotización publica el TOTAL en céntimos de dólar, no solo formateado")
    void exposesTheTotalInUsdCents() {
        // El checkout tiene que decidir si el monedero llega para pagar, y el saldo vive en céntimos de
        // DÓLAR. Con solo el total formateado («21,60 €») la única salida sería que el navegador
        // convirtiera o interpretara ese texto, que es justo lo que la norma de precios prohíbe: el
        // front pinta, no calcula. Publicando el canónico, comparar es restar dos números de la misma
        // unidad, sin que nadie los toque por el camino.
        ShippingQuoteController.QuoteResponse res = quote(null);

        // 1.000 de producto + 785 de envío + 375 de impuesto.
        assertThat(res.totalUsdCents()).isEqualTo(2160);
    }

    @Test
    @DisplayName("el total en céntimos incluye envío e impuesto, no es el subtotal")
    void theTotalIsNotTheSubtotal() {
        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.totalUsdCents())
                .as("comparar el saldo contra el SUBTOTAL deja pasar pedidos que el cobro luego rechaza: "
                        + "el cliente confirma, se crea el pedido y el cargo falla")
                .isGreaterThan(res.subtotalUsdCents());
    }

    @Test
    @DisplayName("con el IVA dentro no se manda impuesto que sumar: la app publicada pintaría una línea de más")
    void includedTaxIsNotPublishedAsAnAmount() {
        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.saleTax().mode()).isEqualTo("INCLUDED");
        assertThat(res.saleTax().rateBps()).isZero();
        assertThat(res.saleTax().amountFormatted()).isNull();
        assertThat(res.taxRateBps()).isZero();
        assertThat(res.taxFormatted()).isEmpty();
    }

    @Test
    @DisplayName("cada opción viaja con su precio ya formateado y su plazo, sin el nombre del canal")
    void optionsArePublishedFormatted() {
        ShippingQuoteController.QuoteResponse res = quote(null);

        assertThat(res.options()).hasSize(2);
        assertThat(res.options().getFirst().code()).isEqualTo("FZZXR");
        assertThat(res.options().getFirst().amountFormatted()).isEqualTo("9.50 €");
        assertThat(res.options().getFirst().etaMinDays()).isEqualTo(5);
        assertThat(res.options().getFirst().etaMaxDays()).isEqualTo(8);
    }

    @Test
    @DisplayName("el canal elegido llega a la vista previa para que el total se calcule con él")
    void theChosenChannelIsPassedToTheCalculation() {
        quote("THPHR");

        ArgumentCaptor<String> channel = ArgumentCaptor.forClass(String.class);
        verify(checkoutPreview).compute(anyString(), nullable(String.class), any(), nullable(java.util.UUID.class),
                nullable(String.class), channel.capture(), nullable(String.class));
        assertThat(channel.getValue()).isEqualTo("THPHR");
    }

    @Test
    @DisplayName("la respuesta dice qué opción se ha aplicado, que no siempre es la pedida")
    void theResponseEchoesTheAppliedOption() {
        // El caso que importa: se pide un canal que ya no cotiza y el servidor cobra la más barata. Sin
        // el eco, el checkout dejaría marcada la que el cliente eligió y el precio sería el de otra.
        when(checkoutPreview.compute(anyString(), nullable(String.class), any(), nullable(java.util.UUID.class),
                nullable(String.class), nullable(String.class), nullable(String.class)))
                .thenReturn(preview(OPTIONS.getFirst()));

        assertThat(quote("CNDWA").selectedShippingOptionCode()).isEqualTo("FZZXR");
    }

    @Test
    @DisplayName("sin canales cotizados no hay opción aplicada que anunciar")
    void withoutOptionsTheEchoIsEmpty() {
        when(checkoutPreview.compute(anyString(), nullable(String.class), any(), nullable(java.util.UUID.class),
                nullable(String.class), nullable(String.class), nullable(String.class))).thenReturn(preview(null));

        assertThat(quote(null).selectedShippingOptionCode()).isNull();
    }

    /**
     * El nombre del país, EN EL IDIOMA DE QUIEN PREGUNTA.
     *
     * <p>La tabla de zonas lo guarda en español —«Alemania»— y se servía así fuera cual fuera el
     * `X-Lang`: la aplicación móvil en inglés enseñaba «Estados Unidos» como país de registro y el
     * desplegable de la dirección salía entero en español.
     */
    @Test
    @DisplayName("los países se nombran en el idioma pedido, no en el que están guardados")
    void countriesAreNamedInTheRequestedLanguage() {
        when(shippingQuoteService.supportedCountries())
                .thenReturn(List.of(new ShippingCarrier.SupportedCountry("DE", "Alemania"),
                        new ShippingCarrier.SupportedCountry("US", "Estados Unidos")));

        LocaleHolder.set("en");
        try {
            List<ShippingCarrier.SupportedCountry> countries = controller.supportedCountries().getBody();

            assertThat(countries).extracting(ShippingCarrier.SupportedCountry::countryName).containsExactly("Germany",
                    "United States");
        } finally {
            LocaleHolder.clear();
        }
    }

    /** Un código que Java no reconoce se queda con el nombre guardado: mejor eso que dos letras. */
    @Test
    @DisplayName("un país que Java no conoce conserva el nombre que hubiera guardado")
    void anUnknownCountryKeepsItsName() {
        when(shippingQuoteService.supportedCountries())
                .thenReturn(List.of(new ShippingCarrier.SupportedCountry("XK", "Kosovo")));

        LocaleHolder.set("en");
        try {
            assertThat(controller.supportedCountries().getBody())
                    .extracting(ShippingCarrier.SupportedCountry::countryName).containsExactly("Kosovo");
        } finally {
            LocaleHolder.clear();
        }
    }

    /**
     * Traducir el nombre desordena la lista: el orden venía de la base de datos, alfabético en
     * español. En inglés, «Germany» salía la segunda —detrás de «Albania» y delante de «Argentina»—
     * y el desplegable de países parecía barajado.
     */
    @Test
    @DisplayName("los países salen ordenados por el nombre traducido, no por el guardado")
    void countriesComeOutSortedByTranslatedName() {
        when(shippingQuoteService.supportedCountries())
                .thenReturn(List.of(new ShippingCarrier.SupportedCountry("DE", "Alemania"),
                        new ShippingCarrier.SupportedCountry("SA", "Arabia Saudí"),
                        new ShippingCarrier.SupportedCountry("AR", "Argentina")));

        LocaleHolder.set("en");
        try {
            assertThat(controller.supportedCountries().getBody())
                    .extracting(ShippingCarrier.SupportedCountry::countryName)
                    .containsExactly("Argentina", "Germany", "Saudi Arabia");
        } finally {
            LocaleHolder.clear();
        }
    }
}
