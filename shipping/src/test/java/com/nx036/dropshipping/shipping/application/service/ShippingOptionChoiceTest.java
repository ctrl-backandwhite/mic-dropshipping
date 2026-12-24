package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La forma de envío que elige el cliente se revalida antes de cobrar.
 *
 * <p>El código de canal llega desde el navegador, así que no se puede usar tal cual: bastaría con
 * mandar el de un canal más barato para pagar de menos, o el de uno postal para colarse fuera del
 * régimen con IVA prepagado y romper el DDP. Se acepta solo si está entre las opciones que el
 * transportista cotiza AHORA para ese pedido, y el precio que se cobra es el de esa opción, nunca el
 * que venga del cliente.
 */
class ShippingOptionChoiceTest {

    private static final List<ShippingOption> QUOTED = List.of(new ShippingOption("FZZXR", "Apparel line", 785, 5, 8),
            new ShippingOption("THPHR", "Global line", 821, 6, 10));

    private static ShippingQuote quote() {
        return new ShippingQuote(true, "ES", 785, "Standard Shipping", "Standard Shipping", 5, 8, "EU", QUOTED);
    }

    @Test
    @DisplayName("elegir una opción cotizada cobra su precio y guarda su canal")
    void theChosenOptionPrevailsOverTheCheapest() {
        ShippingOption chosen = ShippingOptionResolver.resolve(quote(), "THPHR", null);

        assertThat(chosen.code()).isEqualTo("THPHR");
        assertThat(chosen.amountUsdCents()).isEqualTo(821);
    }

    @Test
    @DisplayName("sin elección se cobra la más barata")
    void withoutChoiceTheCheapestIsUsed() {
        assertThat(ShippingOptionResolver.resolve(quote(), null, null).code()).isEqualTo("FZZXR");
        assertThat(ShippingOptionResolver.resolve(quote(), "  ", null).code()).isEqualTo("FZZXR");
    }

    @Test
    @DisplayName("un canal que no cotiza se ignora: se cobra la más barata, no lo que pida el cliente")
    void aMadeUpChannelIsNotAccepted() {
        // El caso que importa: mandar `CNDWA` —postal, más barato, sin IOSS— para pagar menos.
        ShippingOption chosen = ShippingOptionResolver.resolve(quote(), "CNDWA", null);

        assertThat(chosen.code()).isEqualTo("FZZXR");
        assertThat(chosen.amountUsdCents()).isEqualTo(785);
    }

    @Test
    @DisplayName("sin opciones cotizadas no hay elección posible")
    void noOptionsReturnsNull() {
        // Tarifa de la tabla de zonas: no hay canales entre los que elegir.
        ShippingQuote withoutOptions = new ShippingQuote(true, "ES", 750, "Standard Shipping", "Standard Shipping", 5,
                12, "EU");

        assertThat(ShippingOptionResolver.resolve(withoutOptions, "THPHR", null)).isNull();
        assertThat(ShippingOptionResolver.resolve(withoutOptions, null, null)).isNull();
    }

    @Test
    @DisplayName("el código se compara sin distinguir mayúsculas ni espacios")
    void toleratesSpacesAndUpperCase() {
        assertThat(ShippingOptionResolver.resolve(quote(), " thphr ", null).code()).isEqualTo("THPHR");
    }

    @Test
    @DisplayName("una cotización nula no revienta")
    void toleratesAMissingQuote() {
        assertThat(ShippingOptionResolver.resolve(null, "THPHR", null)).isNull();
    }

    // ------------------------------------------------------------------ por (transportista, código)

    private static ShippingQuote withTheSameCodeInTwoCarriers() {
        List<ShippingOption> opciones = List.of(new ShippingOption("QC", "Standard", 500, 8, 15, "SEGUNDO"),
                new ShippingOption("QC", "Standard", 900, 5, 8, "YUNEXPRESS"));
        return new ShippingQuote(true, "ES", 500, "X", "X", 5, 15, "EU", opciones);
    }

    @Test
    @DisplayName("el mismo código en dos transportistas: casa el que pide el cliente, no el primero")
    void theSameCodeIsDistinguishedFromTheOtherCarrier() {
        // Lo que se rompía: casar solo por código devolvía siempre la primera —la más barata—. Elegir la
        // de YunExpress cobraba la de SEGUNDO, y el paquete salía por quien nadie había elegido.
        ShippingOption chosen = ShippingOptionResolver.resolve(withTheSameCodeInTwoCarriers(), "QC", "YUNEXPRESS");

        assertThat(chosen.carrier()).isEqualTo("YUNEXPRESS");
        assertThat(chosen.amountUsdCents()).isEqualTo(900);
    }

    @Test
    @DisplayName("el transportista se compara sin distinguir mayúsculas ni espacios")
    void theCarrierIsComparedCaseInsensitively() {
        assertThat(
                ShippingOptionResolver.resolve(withTheSameCodeInTwoCarriers(), " qc ", " yunexpress ").amountUsdCents())
                .isEqualTo(900);
    }

    @Test
    @DisplayName("sin transportista se conserva el comportamiento por código (el primero que casa)")
    void withoutCarrierItMatchesByCode() {
        assertThat(ShippingOptionResolver.resolve(withTheSameCodeInTwoCarriers(), "QC", null).carrier())
                .isEqualTo("SEGUNDO");
        assertThat(ShippingOptionResolver.resolve(withTheSameCodeInTwoCarriers(), "QC", "  ").carrier())
                .isEqualTo("SEGUNDO");
    }

    @Test
    @DisplayName("un transportista que no ofrece ese código no se toma por otro: cae a la más barata")
    void aCarrierWithoutThatCodeFallsBackToTheCheapest() {
        ShippingOption chosen = ShippingOptionResolver.resolve(withTheSameCodeInTwoCarriers(), "QC",
                "OTRO_TRANSPORTISTA");

        assertThat(chosen.carrier()).as("no se acepta lo que no cuadra por los dos lados").isEqualTo("SEGUNDO");
        assertThat(chosen.amountUsdCents()).isEqualTo(500);
    }
}
