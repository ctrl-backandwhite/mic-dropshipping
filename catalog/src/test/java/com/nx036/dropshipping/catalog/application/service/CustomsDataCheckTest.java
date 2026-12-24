package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.application.service.CustomsDataCheck.CustomsField;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regla única de los cinco datos aduaneros obligatorios.
 *
 * <p>Estos cinco datos los exige el transportista en CADA línea declarada y hasta ahora solo se
 * comprobaban al transmitir la guía, cuando el pedido ya estaba cobrado. Al vivir la regla en un solo
 * sitio, el catálogo y el despacho no pueden discrepar sobre qué es «completo»: el producto que el admin
 * da por listo para vender es exactamente el que el transportista va a aceptar.
 */
class CustomsDataCheckTest {

    private static ProductTranslationEntity translation(String language, String title) {
        ProductTranslationEntity t = new ProductTranslationEntity();
        t.setLanguage(language);
        t.setTitle(title);
        return t;
    }

    /** Producto con TODO lo obligatorio: es el punto de partida al que cada test le quita una cosa. */
    private static ProductEntity completeProduct() {
        ProductEntity p = new ProductEntity();
        p.setTitleZh("男士石英手表");
        p.setHsCode("9102190000");
        p.setWeightGrams(300);
        p.setBasePrice(new BigDecimal("12.50"));
        p.setTranslations(List.of(translation("en", "Men's quartz watch"), translation("zh", "男士石英手表长方形表壳")));
        return p;
    }

    @Test
    @DisplayName("un producto con los cinco datos no tiene nada que reprochar")
    void aCompleteProductHasNothingMissing() {
        assertThat(CustomsDataCheck.missingOf(completeProduct())).isEmpty();
    }

    @Test
    @DisplayName("sin partida arancelaria se señala HSCode")
    void withoutTariffLineHsCodeIsReported() {
        ProductEntity p = completeProduct();
        p.setHsCode("  ");

        assertThat(CustomsDataCheck.missingOf(p)).containsExactly(CustomsField.HS_CODE);
    }

    @Test
    @DisplayName("sin traducción al inglés se señala EName")
    void withoutEnglishTranslationTheNameIsReported() {
        ProductEntity p = completeProduct();
        p.setTranslations(List.of(translation("zh", "男士石英手表长方形表壳")));

        assertThat(CustomsDataCheck.missingOf(p)).containsExactly(CustomsField.ENGLISH_NAME);
    }

    @Test
    @DisplayName("un nombre chino escrito en alfabeto latino cuenta como ausente")
    void aChineseNameInLatinAlphabetCountsAsMissing() {
        // Es el fallo real del catálogo: title_zh quedó poblado con el título en español, así que el dato
        // «está» pero YunExpress lo rechaza. Mirar solo si el campo viene relleno no detecta nada.
        ProductEntity p = completeProduct();
        p.setTitleZh("Reloj de pulsera para hombre");
        p.setTranslations(
                List.of(translation("en", "Men's quartz watch"), translation("zh", "Reloj de pulsera para hombre")));

        assertThat(CustomsDataCheck.missingOf(p)).containsExactly(CustomsField.CHINESE_NAME);
    }

    @Test
    @DisplayName("sin peso en el producto ni en todas sus variantes se señala UnitWeight")
    void withoutWeightOnProductOrAllVariantsTheWeightIsReported() {
        // El peso se declara por la variante COMPRADA, así que basta con que una sola variante no lo
        // tenga para que ese pedido concreto salga con la declaración coja.
        ProductEntity p = completeProduct();
        p.setWeightGrams(null);
        p.setVariants(List.of(variant(250), variant(null)));

        assertThat(CustomsDataCheck.missingOf(p)).containsExactly(CustomsField.UNIT_WEIGHT);
    }

    @Test
    @DisplayName("el peso de las variantes sirve cuando el producto no lo lleva")
    void theVariantWeightIsEnoughWhenTheProductHasNone() {
        ProductEntity p = completeProduct();
        p.setWeightGrams(null);
        p.setVariants(List.of(variant(250), variant(400)));

        assertThat(CustomsDataCheck.missingOf(p)).isEmpty();
    }

    @Test
    @DisplayName("sin precio base ni precio de variante se señala el valor declarado")
    void withoutPriceTheDeclaredValueIsReported() {
        ProductEntity p = completeProduct();
        p.setBasePrice(BigDecimal.ZERO);

        assertThat(CustomsDataCheck.missingOf(p)).containsExactly(CustomsField.DECLARED_VALUE);
    }

    @Test
    @DisplayName("se acumulan todos los datos que faltan, no solo el primero")
    void allMissingDataAccumulate() {
        // El admin tiene que poder arreglarlo de una pasada: enseñarle los fallos de uno en uno obliga a
        // guardar, reintentar y descubrir el siguiente.
        ProductEntity p = new ProductEntity();

        assertThat(CustomsDataCheck.missingOf(p)).containsExactlyInAnyOrder(CustomsField.ENGLISH_NAME,
                CustomsField.CHINESE_NAME, CustomsField.HS_CODE, CustomsField.UNIT_WEIGHT, CustomsField.DECLARED_VALUE);
    }

    @Test
    @DisplayName("la descripción para el admin nombra el producto y cada dato que falta")
    void theDescriptionNamesTheProductAndEveryMissingDatum() {
        String phrase = CustomsDataCheck.describe("Reloj de pulsera (SKU-1)",
                List.of(CustomsField.HS_CODE, CustomsField.CHINESE_NAME));

        assertThat(phrase).contains("Reloj de pulsera (SKU-1)").contains("partida arancelaria (HSCode)")
                .contains("nombre en chino (CName)");
    }

    @Test
    @DisplayName("reconoce ideogramas y rechaza texto latino o numérico")
    void recognizesIdeogramsAndRejectsLatinOrNumericText() {
        assertThat(CustomsDataCheck.hasIdeograms("男士石英手表")).isTrue();
        assertThat(CustomsDataCheck.hasIdeograms("2024新款 T恤")).isTrue();
        assertThat(CustomsDataCheck.hasIdeograms("Reloj de pulsera")).isFalse();
        assertThat(CustomsDataCheck.hasIdeograms("123456")).isFalse();
        assertThat(CustomsDataCheck.hasIdeograms("")).isFalse();
        assertThat(CustomsDataCheck.hasIdeograms(null)).isFalse();
    }

    private static ProductVariantEntity variant(Integer grams) {
        ProductVariantEntity v = new ProductVariantEntity();
        v.setWeightGrams(grams);
        v.setPrice(new BigDecimal("12.50"));
        return v;
    }
}
