package com.nx036.dropshipping.extras.application;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.application.usecase.impl.PodDesignUseCaseImpl;
import com.nx036.dropshipping.extras.domain.model.PodBlankProduct;
import com.nx036.dropshipping.extras.domain.model.PodDesign;
import com.nx036.dropshipping.extras.domain.repository.PodDesignRepository;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Catálogo de "productos base" de impresión bajo demanda y propiedad de los diseños. La regla dura es
 * que el flag {@code podEnabled} NO basta: el semillero lo activa en todas las categorías y sin la
 * lista blanca se colarían artículos no imprimibles (cuchillos, cosmética, electrónica).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov07PodDesignBlanksTest {

    @Mock
    PodDesignRepository podDesignRepository;
    @Mock
    ProductRepository productRepository;
    @Mock
    PricingService pricingService;

    @InjectMocks
    PodDesignUseCaseImpl useCase;

    @BeforeEach
    void salePrice() {
        PricedAmount sale = mock(PricedAmount.class);
        when(sale.displayAmount()).thenReturn(new BigDecimal("24.90"));
        when(sale.displayCurrency()).thenReturn("EUR");
        when(pricingService.priceFor(any(ProductEntity.class))).thenReturn(sale);
    }

    /* ==================== productos base ==================== */

    @Test
    void onlyPrintablesWithActivePodAreBlankProducts() {
        ProductEntity valid = product(true, "fashion-apparel");
        ProductEntity nonPrintableCategory = product(true, "cocina");
        ProductEntity podDisabled = product(false, "fashion-apparel");
        ProductEntity podNull = product(null, "fashion-apparel");
        ProductEntity withoutCategory = product(true, null);
        when(productRepository.findAll())
                .thenReturn(List.of(valid, nonPrintableCategory, podDisabled, podNull, withoutCategory));

        List<PodBlankProduct> blanks = useCase.blanks("es");

        assertThat(blanks).hasSize(1);
        assertThat(blanks.get(0).getId()).isEqualTo(valid.getId());
        assertThat(blanks.get(0).getSlug()).isEqualTo(valid.getSlug());
        // El precio de VENTA, nunca el coste del proveedor (9,99 CNY en la ficha).
        assertThat(blanks.get(0).getPrice()).isEqualByComparingTo("24.90");
        assertThat(blanks.get(0).getCurrency()).isEqualTo("EUR");
    }

    @Test
    void aCategoryWithoutSlugIsNotPrintable() {
        ProductEntity withoutSlug = product(true, "fashion-apparel");
        withoutSlug.getCategory().setSlug(null);
        when(productRepository.findAll()).thenReturn(List.of(withoutSlug));

        assertThat(useCase.blanks("es")).isEmpty();
    }

    @Test
    void theCategorySlugIsComparedCaseInsensitively() {
        when(productRepository.findAll()).thenReturn(List.of(product(true, "FASHION-APPAREL")));

        assertThat(useCase.blanks("es")).hasSize(1);
    }

    @Test
    void theCardTitleUsesTheTranslationOfTheRequestedLanguage() {
        ProductEntity p = product(true, "fashion-apparel");
        p.getTranslations().add(translation("en", "Linen shirt"));
        p.getTranslations().add(translation("es", "Camisa de lino"));
        when(productRepository.findAll()).thenReturn(List.of(p));

        assertThat(useCase.blanks("es").get(0).getTitle()).isEqualTo("Camisa de lino");
    }

    @Test
    void withoutTranslationItFallsBackToEnglishThenChinese() {
        ProductEntity englishOnly = product(true, "fashion-apparel");
        englishOnly.getTranslations().add(translation("en", "Linen shirt"));
        ProductEntity withoutTranslations = product(true, "fashion-apparel");
        when(productRepository.findAll()).thenReturn(List.of(englishOnly));
        assertThat(useCase.blanks("de").get(0).getTitle()).isEqualTo("Linen shirt");

        when(productRepository.findAll()).thenReturn(List.of(withoutTranslations));
        // Último recurso: el título chino original, antes que dejar la tarjeta sin nombre.
        assertThat(useCase.blanks("de").get(0).getTitle()).isEqualTo("亚麻衬衫");
    }

    @Test
    void aTranslationWithoutTitleDoesNotHideTheOthers() {
        ProductEntity p = product(true, "fashion-apparel");
        p.getTranslations().add(translation("es", null));
        p.getTranslations().add(translation("en", "Linen shirt"));
        when(productRepository.findAll()).thenReturn(List.of(p));

        assertThat(useCase.blanks("es").get(0).getTitle()).isEqualTo("Linen shirt");
    }

    @Test
    void theCardImageIsOnlyTheOneFromOurStorage() {
        ProductEntity withCdn = product(true, "fashion-apparel");
        withCdn.getImages().add(image("http://origen/1.jpg", "http://cdn/1.jpg"));
        ProductEntity sourceOnly = product(true, "fashion-apparel");
        sourceOnly.getImages().add(image("http://origen/2.jpg", "  "));
        ProductEntity withoutImages = product(true, "fashion-apparel");
        when(productRepository.findAll()).thenReturn(List.of(withCdn, sourceOnly, withoutImages));

        List<PodBlankProduct> blanks = useCase.blanks("es");

        assertThat(blanks.get(0).getMainImage()).isEqualTo("http://cdn/1.jpg");
        // Un cdnUrl en blanco cuenta como "no espejada": si no, la tarjeta pintaría una imagen rota.
        assertThat(blanks.get(1).getMainImage()).isNull();
        assertThat(blanks.get(2).getMainImage()).isNull();
    }

    /* ==================== propiedad de los diseños ==================== */

    @Test
    void nobodyRenamesOrDeletesAnotherUsersDesign() {
        UUID id = UUID.randomUUID();
        PodDesign someoneElses = PodDesign.builder().id(id).userId(UUID.randomUUID()).name("suyo").build();
        when(podDesignRepository.getById(id)).thenReturn(someoneElses);
        UUID intruder = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.renameDesign(intruder, id, "mío")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.deleteDesign(intruder, id)).isInstanceOf(NotFoundException.class);
        verify(podDesignRepository, never()).delete(id);
        verify(podDesignRepository, never()).update(someoneElses);
    }

    @Test
    void anUnknownDesignIsTreatedAsNotFound() {
        UUID id = UUID.randomUUID();
        when(podDesignRepository.getById(id)).thenReturn(null);
        UUID userId = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.renameDesign(userId, id, "x")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.deleteDesign(userId, id)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void theOwnerCanRenameAndDeleteTheirDesign() {
        UUID id = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        PodDesign own = PodDesign.builder().id(id).userId(userId).name("viejo").build();
        when(podDesignRepository.getById(id)).thenReturn(own);
        when(podDesignRepository.update(own)).thenReturn(own);

        PodDesign renamed = useCase.renameDesign(userId, id, "nuevo");
        useCase.deleteDesign(userId, id);

        assertThat(renamed.getName()).isEqualTo("nuevo");
        verify(podDesignRepository).delete(id);
    }

    @Test
    void ownDesignsAreQueriedByUser() {
        UUID userId = UUID.randomUUID();
        PodDesign design = PodDesign.builder().id(UUID.randomUUID()).userId(userId).build();
        when(podDesignRepository.findByUserId(userId)).thenReturn(List.of(design));

        assertThat(useCase.myDesigns(userId)).containsExactly(design);
    }

    /* ==================== mockups ==================== */

    @Test
    void theMockupIsTheSameForTheSameDesignName() {
        UUID productId = UUID.randomUUID();
        when(productRepository.existsById(productId)).thenReturn(true);
        when(podDesignRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        PodDesign one = useCase.create(UUID.randomUUID(),
                PodDesign.builder().productId(productId).name("gatos").build());
        PodDesign dos = useCase.create(UUID.randomUUID(),
                PodDesign.builder().productId(productId).name("gatos").build());

        // Determinista a propósito: el diseño tiene que conservar su mockup entre recargas.
        assertThat(one.getMockupUrl()).isEqualTo(dos.getMockupUrl()).startsWith("https://images.unsplash.com/");
    }

    @Test
    void aiGenerationWithNullPromptReturnsAnEmptyPrompt() {
        assertThat(useCase.aiGenerate(null).getPrompt()).isEmpty();
        assertThat(useCase.aiGenerate(null).getMockupUrl()).isNotNull();
        assertThat(useCase.aiGenerate("gatos").getMockupUrl()).isEqualTo(useCase.aiGenerate("gatos").getMockupUrl());
    }

    /* ==================== helpers ==================== */

    private static ProductEntity product(Boolean podEnabled, String categorySlug) {
        ProductEntity p = ProductEntity.builder().slug("camisa-lino").titleZh("亚麻衬衫").basePrice(new BigDecimal("9.99"))
                .podEnabled(podEnabled).build();
        p.setId(UUID.randomUUID());
        if (categorySlug != null) {
            CategoryEntity category = new CategoryEntity();
            category.setId(UUID.randomUUID());
            category.setSlug(categorySlug);
            p.setCategory(category);
        }
        return p;
    }

    private static ProductTranslationEntity translation(String language, String title) {
        return ProductTranslationEntity.builder().language(language).title(title).build();
    }

    private static ProductImageEntity image(String sourceUrl, String cdnUrl) {
        return ProductImageEntity.builder().position(0).sourceUrl(sourceUrl).cdnUrl(cdnUrl).build();
    }
}
