package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantOptionEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** La variante comprada traducida al idioma que se pide, no al de la petición que cargó el pedido. */
class VariantLabelTest {

    private final UUID variantId = UUID.randomUUID();
    private ProductVariantRepository variants;
    private VariantLabel label;

    @BeforeEach
    void setUp() {
        variants = mock(ProductVariantRepository.class);
        label = new VariantLabel(variants);
    }

    private static VariantValueEntity valor(String zh, Map<String, String> translations) {
        VariantValueEntity v = VariantValueEntity.builder().valueZh(zh).value(zh).build();
        List<VariantValueTranslationEntity> ts = new ArrayList<>();
        translations.forEach(
                (l, t) -> ts.add(VariantValueTranslationEntity.builder().variantValue(v).language(l).value(t).build()));
        v.setTranslations(ts);
        return v;
    }

    /** Las botas del reembolso del 8-dic-2026: «黑色加绒 / 38». */
    private void boots() {
        VariantOptionEntity color = VariantOptionEntity.builder().name("Color").nameZh("颜色").build();
        color.setValues(new ArrayList<>(
                List.of(valor("黑色加绒", Map.of("es", "Negro con forro polar", "en", "Black fleece lined")))));
        VariantOptionEntity sizeValue = VariantOptionEntity.builder().name("Talla").nameZh("尺码").build();
        sizeValue.setValues(new ArrayList<>(List.of(valor("38", Map.of()))));
        ProductEntity product = new ProductEntity();
        product.setVariantOptions(new ArrayList<>(List.of(color, sizeValue)));
        Map<String, String> opciones = new LinkedHashMap<>();
        opciones.put("颜色", "黑色加绒");
        opciones.put("尺码", "38");
        ProductVariantEntity v = ProductVariantEntity.builder().product(product).options(opciones).build();
        when(variants.findById(variantId)).thenReturn(Optional.of(v));
    }

    @Test
    void theVariantComesOutInTheRequestedLanguage() {
        boots();

        assertThat(label.inLanguage(variantId, "es")).contains("Negro con forro polar / 38");
        assertThat(label.inLanguage(variantId, "en")).contains("Black fleece lined / 38");
    }

    @Test
    void withoutTranslationForTheLanguageTheSupplierTextStays() {
        boots();

        assertThat(label.inLanguage(variantId, "zh")).contains("黑色加绒 / 38");
    }

    @Test
    void withoutVariantOrIfItNoLongerExistsThereIsNoLabel() {
        assertThat(label.inLanguage(null, "es")).isEmpty();
        when(variants.findById(variantId)).thenReturn(Optional.empty());
        assertThat(label.inLanguage(variantId, "es")).isEmpty();
    }
}
