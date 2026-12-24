package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Retirar de una cotización las líneas que no pueden llevar el pedido. */
class ShippingOptionResolverWithoutTest {

    private static final ShippingOption CHEAP = new ShippingOption("QC", "Standard", 400, 15, 17, "FOURPX");
    private static final ShippingOption EXPENSIVE = new ShippingOption("THPHR", "Global", 700, 5, 25, "YUNEXPRESS");

    private static ShippingQuote quote(ShippingOption... options) {
        return new ShippingQuote(true, "RS", 400, "4PX", "4PX", 15, 17, "EU", List.of(options));
    }

    @Test
    @DisplayName("al retirar la más barata, la cotización pasa a ser la de la siguiente")
    void whenTheCheapOneIsRemovedTheNextOnePrevails() {
        // Si la cabecera siguiera siendo la de la opción retirada, el resumen cobraría un porte que ya
        // no se ofrece.
        ShippingQuote remaining = ShippingOptionResolver.without(quote(CHEAP, EXPENSIVE), List.of(CHEAP));

        assertThat(remaining.options()).containsExactly(EXPENSIVE);
        assertThat(remaining.amountUsdCents()).isEqualTo(700);
        assertThat(remaining.etaMinDays()).isEqualTo(5);
        assertThat(ShippingOptionResolver.resolve(remaining, "QC", null)).as("la retirada ya no se puede elegir")
                .isEqualTo(EXPENSIVE);
    }

    @Test
    @DisplayName("si no quedaría ninguna, no se retira nada: lo rechaza el cálculo del total")
    void ifNoneWouldRemainNothingIsRemoved() {
        // Una cotización sin opciones se lee como «tarifa de zonas, sin canal» y se cobraría un porte sin
        // línea por la que despachar.
        ShippingQuote original = quote(CHEAP);

        assertThat(ShippingOptionResolver.without(original, List.of(CHEAP))).isSameAs(original);
    }

    @Test
    @DisplayName("sin nada que retirar, la cotización no se toca")
    void withoutRemovalsNothingChanges() {
        ShippingQuote original = quote(CHEAP, EXPENSIVE);

        assertThat(ShippingOptionResolver.without(original, List.of())).isSameAs(original);
        assertThat(ShippingOptionResolver.without(original, null)).isSameAs(original);
        assertThat(ShippingOptionResolver.without(null, List.of(CHEAP))).isNull();
    }
}
