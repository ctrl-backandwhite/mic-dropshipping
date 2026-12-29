package com.nx036.dropshipping.catalog.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** La dirección de un producto no puede llevar a la oferta de donde sale (10-dic-2026). */
class ProductSlugTest {

    @Test
    void comesFromTheTitleWithARandomSuffix() {
        assertThat(ProductSlug.de("Botín de mujer, marrón")).matches("botin-de-mujer-marron-[0-9a-f]{8}");
        assertThat(ProductSlug.de("Botín")).isNotEqualTo(ProductSlug.de("Botín"));
    }

    @Test
    void withoutLatinLettersItIsProvisionalAndFitsTheColumn() {
        assertThat(ProductSlug.esProvisional(ProductSlug.de("破洞牛仔裤"))).isTrue();
        assertThat(ProductSlug.esProvisional(ProductSlug.de(null))).isTrue();
        assertThat(ProductSlug.de("x".repeat(400))).hasSizeLessThan(220);
    }

    @Test
    void aReadableOneIsNotRegenerated() {
        assertThat(ProductSlug.esProvisional("botin-de-mujer-1a2b3c4d")).isFalse();
        assertThat(ProductSlug.esProvisional("product-857520402373")).isFalse();
        assertThat(ProductSlug.esProvisional("-954159512484")).isTrue();
    }

    /** «2026», «V» o «temu» sueltos en un título chino no son una dirección: así salieron 2026-8ad05bc7 y temu-d141e50b. */
    @ParameterizedTest
    @ValueSource(strings = {"2026新款连帽针织开衫", "V领坑条套装", "跨境TEMU爆款女包", "24-28牛仔裤 jeans"})
    void latinScrapsOfAChineseTitleAreStillProvisional(String chineseTitle) {
        assertThat(ProductSlug.de(chineseTitle)).matches("product-[0-9a-f]{8}");
    }

    @Test
    void aReadableTitleKeepsItsDigits() {
        assertThat(ProductSlug.de("Pack de 3 camisetas con cuello en V"))
                .matches("pack-de-3-camisetas-con-cuello-en-v-[0-9a-f]{8}");
    }
}
