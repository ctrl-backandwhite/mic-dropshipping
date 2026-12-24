package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.application.service.ProductDetailQueryService;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductAttributeEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductSpecificationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductAttributeRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductSpecificationRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductTagRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Consultas de la ficha de producto, extraídas del controlador del escaparate.
 *
 * <p>Además de mover las reglas fuera de la capa HTTP, se protege que "productos relacionados" NO cargue
 * el catálogo entero: se resolvía con findAll() sobre casi 4.000 productos para devolver ocho, en una
 * página que ve cada visitante.
 */
class ProductDetailQueryServiceTest {

    private ProductRepository products;
    private ProductSpecificationRepository specs;
    private ProductAttributeRepository attributes;
    private ProductDetailQueryService service;
    private ProductEntity base;
    private final UUID categoryId = UUID.randomUUID();

    private static ProductEntity product(UUID category, double trend) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setStatus(ProductStatus.ACTIVE);
        p.setTrendScore(BigDecimal.valueOf(trend));
        if (category != null) {
            CategoryEntity c = new CategoryEntity();
            c.setId(category);
            p.setCategory(c);
        }
        return p;
    }

    @BeforeEach
    void setUp() {
        products = mock(ProductRepository.class);
        specs = mock(ProductSpecificationRepository.class);
        attributes = mock(ProductAttributeRepository.class);
        service = new ProductDetailQueryService(products, specs, attributes, mock(ProductTagRepository.class));
        base = product(categoryId, 1.0);
        lenient().when(products.findById(base.getId())).thenReturn(Optional.of(base));
    }

    @Test
    void relatedOnesAreQueriedByCategoryWithoutLoadingTheWholeCatalog() {
        when(products.findByCategoryIdAndStatus(any(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(base, product(categoryId, 5.0), product(categoryId, 9.0))));

        List<ProductEntity> related = service.relatedProducts(base.getId(), 8);

        assertThat(related).hasSize(2);
        verify(products, never()).findAll();
    }

    @Test
    void relatedOnesComeSortedByTrendWithoutTheProductItself() {
        ProductEntity weak = product(categoryId, 2.0);
        ProductEntity strong = product(categoryId, 9.0);
        when(products.findByCategoryIdAndStatus(any(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(weak, base, strong)));

        List<ProductEntity> related = service.relatedProducts(base.getId(), 8);

        assertThat(related).containsExactly(strong, weak).doesNotContain(base);
    }

    @Test
    void aProductWithoutCategoryFallsBackToVisibleOnesInsteadOfNoRelated() {
        ProductEntity orphan = product(null, 1.0);
        when(products.findById(orphan.getId())).thenReturn(Optional.of(orphan));
        when(products.findVisibleByStatus(any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(product(categoryId, 3.0))));

        assertThat(service.relatedProducts(orphan.getId(), 8)).hasSize(1);
    }

    @Test
    void specsFallBackToTheRequestedLanguageThenToBaseWhenThereIsNothing() {
        UUID id = base.getId();
        ProductSpecificationEntity neutral = new ProductSpecificationEntity();
        neutral.setLocale(null);
        when(specs.findByProduct_IdOrderByPositionAsc(id)).thenReturn(List.of(neutral));

        // Sin la cascada, un producto no traducido se quedaría sin ficha técnica.
        assertThat(service.specifications(id, "de")).containsExactly(neutral);
    }

    @Test
    void specsFillUntranslatedPositionsWithTheBaseLanguage() {
        UUID id = base.getId();
        ProductSpecificationEntity es1 = spec("es", "Tipo de estilo", "Deportivo", 1);
        ProductSpecificationEntity en1 = spec("en", "Style type", "Sporty", 1);
        ProductSpecificationEntity en2 = spec("en", "Material", "Cotton", 2);
        ProductSpecificationEntity es3 = spec("es", "Origen", "China", 3);
        ProductSpecificationEntity en3 = spec("en", "Origin", "China", 3);
        when(specs.findByProduct_IdOrderByPositionAsc(id)).thenReturn(List.of(es1, en1, en2, es3, en3));

        // El idioma en tiene 3 filas y el es 2: la ficha en "en" debe salir completa en inglés,
        // sin huecos que el escaparate luego rellenase con español.
        List<ProductSpecificationEntity> result = service.specifications(id, "en");

        assertThat(result).extracting(ProductSpecificationEntity::getLocale).containsExactly("en", "en", "en");
        assertThat(result).extracting(ProductSpecificationEntity::getSpecKey).containsExactly("Style type", "Material",
                "Origin");
    }

    @Test
    void specsOfAnEmptyLanguageFallBackToEnglishAndFillFromBase() {
        UUID id = base.getId();
        ProductSpecificationEntity es1 = spec("es", "Tipo de estilo", "Deportivo", 1);
        ProductSpecificationEntity en1 = spec("en", "Style type", "Sporty", 1);
        ProductSpecificationEntity en2 = spec("en", "Material", "Cotton", 2);
        when(specs.findByProduct_IdOrderByPositionAsc(id)).thenReturn(List.of(es1, en1, en2));

        // "de" no tiene ninguna fila: primero se prueba con inglés (1 y 2) y el hueco 1 ya
        // está, el hueco que falta se completa con el idioma base.
        List<ProductSpecificationEntity> result = service.specifications(id, "de");

        assertThat(result).extracting(ProductSpecificationEntity::getSpecKey).containsExactly("Style type", "Material");
    }

    private static ProductSpecificationEntity spec(String locale, String key, String value, int position) {
        ProductSpecificationEntity s = new ProductSpecificationEntity();
        s.setLocale(locale);
        s.setSpecKey(key);
        s.setSpecValue(value);
        s.setPosition(position);
        return s;
    }

    @Test
    void theTranslatedAttributeOverridesTheNeutralButNeutralOnlyOnesAreKept() {
        UUID id = base.getId();
        ProductAttributeEntity color = new ProductAttributeEntity();
        color.setAttrKey("color");
        color.setAttrValue("Rojo");
        color.setLocale(null);
        ProductAttributeEntity colorEn = new ProductAttributeEntity();
        colorEn.setAttrKey("color");
        colorEn.setAttrValue("Red");
        colorEn.setLocale("en");
        ProductAttributeEntity soloNeutral = new ProductAttributeEntity();
        soloNeutral.setAttrKey("peso");
        soloNeutral.setAttrValue("300 g");
        soloNeutral.setLocale(null);
        when(attributes.findByProduct_Id(id)).thenReturn(List.of(color, colorEn, soloNeutral));

        Map<String, String> result = service.attributes(id, "en");

        assertThat(result).containsEntry("color", "Red").containsEntry("peso", "300 g");
    }
}
