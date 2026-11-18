package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Retirar de una cotización las líneas que no pueden llevar el pedido. */
class ShippingOptionResolverSinTest {

    private static final ShippingOption BARATA = new ShippingOption("QC", "Standard", 400, 15, 17, "FOURPX");
    private static final ShippingOption CARA = new ShippingOption("THPHR", "Global", 700, 5, 25, "YUNEXPRESS");

    private static ShippingQuote cotizacion(ShippingOption... opciones) {
        return new ShippingQuote(true, "RS", 400, "4PX", "4PX", 15, 17, "EU", List.of(opciones));
    }

    @Test
    @DisplayName("al retirar la más barata, la cotización pasa a ser la de la siguiente")
    void alRetirarLaBarataMandaLaSiguiente() {
        // Si la cabecera siguiera siendo la de la opción retirada, el resumen cobraría un porte que ya
        // no se ofrece.
        ShippingQuote queda = ShippingOptionResolver.sin(cotizacion(BARATA, CARA), List.of(BARATA));

        assertThat(queda.options()).containsExactly(CARA);
        assertThat(queda.amountUsdCents()).isEqualTo(700);
        assertThat(queda.etaMinDays()).isEqualTo(5);
        assertThat(ShippingOptionResolver.resolve(queda, "QC", null)).as("la retirada ya no se puede elegir")
                .isEqualTo(CARA);
    }

    @Test
    @DisplayName("si no quedaría ninguna, no se retira nada: lo rechaza el cálculo del total")
    void siNoQuedaNingunaNoSeRetira() {
        // Una cotización sin opciones se lee como «tarifa de zonas, sin canal» y se cobraría un porte sin
        // línea por la que despachar.
        ShippingQuote original = cotizacion(BARATA);

        assertThat(ShippingOptionResolver.sin(original, List.of(BARATA))).isSameAs(original);
    }

    @Test
    @DisplayName("sin nada que retirar, la cotización no se toca")
    void sinRetiradasNoCambia() {
        ShippingQuote original = cotizacion(BARATA, CARA);

        assertThat(ShippingOptionResolver.sin(original, List.of())).isSameAs(original);
        assertThat(ShippingOptionResolver.sin(original, null)).isSameAs(original);
        assertThat(ShippingOptionResolver.sin(null, List.of(BARATA))).isNull();
    }
}
