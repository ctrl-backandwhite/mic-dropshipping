package com.nexaplatform.dropshipping.application.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** La dirección de un producto no puede llevar a la oferta de donde sale (10-dic-2026). */
class SlugDeProductoTest {

    @Test
    void saleDelTituloConUnSufijoAlAzar() {
        assertThat(SlugDeProducto.de("Botín de mujer, marrón")).matches("botin-de-mujer-marron-[0-9a-f]{8}");
        assertThat(SlugDeProducto.de("Botín")).isNotEqualTo(SlugDeProducto.de("Botín"));
    }

    @Test
    void sinLetrasLatinasEsProvisionalYCabeEnLaColumna() {
        assertThat(SlugDeProducto.esProvisional(SlugDeProducto.de("破洞牛仔裤"))).isTrue();
        assertThat(SlugDeProducto.esProvisional(SlugDeProducto.de(null))).isTrue();
        assertThat(SlugDeProducto.de("x".repeat(400))).hasSizeLessThan(220);
    }

    @Test
    void unoLegibleNoSeRehace() {
        assertThat(SlugDeProducto.esProvisional("botin-de-mujer-1a2b3c4d")).isFalse();
        assertThat(SlugDeProducto.esProvisional("product-857520402373")).isFalse();
        assertThat(SlugDeProducto.esProvisional("-954159512484")).isTrue();
    }
}
