package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.VariantOptionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.VariantValueEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.VariantValueTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductVariantRepository;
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
class EtiquetaDeVarianteTest {

    private final UUID variantId = UUID.randomUUID();
    private ProductVariantRepository variantes;
    private EtiquetaDeVariante etiqueta;

    @BeforeEach
    void setUp() {
        variantes = mock(ProductVariantRepository.class);
        etiqueta = new EtiquetaDeVariante(variantes);
    }

    private static VariantValueEntity valor(String zh, Map<String, String> traducciones) {
        VariantValueEntity v = VariantValueEntity.builder().valueZh(zh).value(zh).build();
        List<VariantValueTranslationEntity> ts = new ArrayList<>();
        traducciones.forEach(
                (l, t) -> ts.add(VariantValueTranslationEntity.builder().variantValue(v).language(l).value(t).build()));
        v.setTranslations(ts);
        return v;
    }

    /** Las botas del reembolso del 8-dic-2026: «黑色加绒 / 38». */
    private void botas() {
        VariantOptionEntity color = VariantOptionEntity.builder().name("Color").nameZh("颜色").build();
        color.setValues(new ArrayList<>(
                List.of(valor("黑色加绒", Map.of("es", "Negro con forro polar", "en", "Black fleece lined")))));
        VariantOptionEntity talla = VariantOptionEntity.builder().name("Talla").nameZh("尺码").build();
        talla.setValues(new ArrayList<>(List.of(valor("38", Map.of()))));
        ProductEntity producto = new ProductEntity();
        producto.setVariantOptions(new ArrayList<>(List.of(color, talla)));
        Map<String, String> opciones = new LinkedHashMap<>();
        opciones.put("颜色", "黑色加绒");
        opciones.put("尺码", "38");
        ProductVariantEntity v = ProductVariantEntity.builder().product(producto).options(opciones).build();
        when(variantes.findById(variantId)).thenReturn(Optional.of(v));
    }

    @Test
    void la_variante_sale_en_el_idioma_que_se_pide() {
        botas();

        assertThat(etiqueta.enIdioma(variantId, "es")).contains("Negro con forro polar / 38");
        assertThat(etiqueta.enIdioma(variantId, "en")).contains("Black fleece lined / 38");
    }

    @Test
    void sin_traduccion_al_idioma_se_queda_el_texto_del_proveedor() {
        botas();

        assertThat(etiqueta.enIdioma(variantId, "zh")).contains("黑色加绒 / 38");
    }

    @Test
    void sin_variante_o_si_ya_no_existe_no_hay_etiqueta() {
        assertThat(etiqueta.enIdioma(null, "es")).isEmpty();
        when(variantes.findById(variantId)).thenReturn(Optional.empty());
        assertThat(etiqueta.enIdioma(variantId, "es")).isEmpty();
    }
}
