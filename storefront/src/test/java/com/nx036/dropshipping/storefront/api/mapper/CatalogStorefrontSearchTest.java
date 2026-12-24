package com.nx036.dropshipping.storefront.api.mapper;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.SupplierRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CustomsDeclarationGroupEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CustomsDeclarationGroupRepository;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.storefront.infrastructure.integration.search.ProductSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El texto libre del escaparate resuelto por el buscador.
 *
 * <p>Lo que se protege: que la búsqueda use el motor cuando está disponible, que respete el orden de
 * relevancia que éste devuelve, que el usuario pueda imponer su propio orden, y —sobre todo— que si el
 * buscador no responde el comprador siga viendo productos en vez de una página vacía.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CatalogStorefrontSearchTest {

    @Mock
    ProductRepository productRepository;
    @Mock
    CategoryRepository categoryRepository;
    @Mock
    SupplierRepository supplierRepository;
    @Mock
    SupplierSearchService supplierSearchService;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    ProductMapper productMapper;
    @Mock
    PricingService pricingService;
    @Mock
    PromotionService promotionService;
    @Mock
    ProductSearchService productSearchService;
    @Mock
    CustomsDeclarationGroupRepository declarationGroupRepository;

    @InjectMocks
    CatalogStorefrontReadService service;

    private final Map<UUID, String> names = new java.util.HashMap<>();

    @BeforeEach
    void withoutActivePromotion() {
        when(promotionService.reachFilter(any())).thenReturn(Optional.empty());
        when(pricingService.priceFor(any(ProductEntity.class))).thenReturn(price(BigDecimal.ONE));
        // Los DOS: el camino del buscador tarifica antes de mapear y pide el resumen con el precio ya
        // resuelto; el de respaldo por SQL —sin filtros que resolver en memoria— lo sigue pidiendo sin el.
        when(productMapper.toSummary(any(), anyString(), any()))
                .thenAnswer(inv -> summary(inv.getArgument(0), BigDecimal.ONE));
        when(productMapper.toSummary(any(), anyString()))
                .thenAnswer(inv -> summary(inv.getArgument(0), BigDecimal.ONE));
    }

    /** Con el buscador disponible manda él: el SQL solo materializa los identificadores que devuelve. */
    @Test
    void freeTextIsResolvedBySearchEngineNotBySqlScan() {
        ProductEntity boots = product("botas");
        when(productSearchService.searchRelevantIds("botas", "es")).thenReturn(Optional.of(List.of(boots.getId())));
        when(productRepository.searchStorefrontByIds(eq(ProductStatus.ACTIVE), eq(List.of(boots.getId())), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(List.of(boots));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters("botas"), null);

        assertThat(currentPage.totalElements()).isEqualTo(1);
        verify(productRepository, never()).searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), isNull(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class));
    }

    /** El orden del buscador ES la relevancia: la base de datos devuelve las filas en cualquier orden. */
    @Test
    void relevanceOrderIsKeptEvenIfTheDatabaseReturnsAnother() {
        ProductEntity first = product("mas-relevante");
        ProductEntity second = product("menos-relevante");
        when(productSearchService.searchRelevantIds("botas", "es"))
                .thenReturn(Optional.of(List.of(first.getId(), second.getId())));
        when(productRepository.searchStorefrontByIds(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(second, first));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters("botas"), null);

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("mas-relevante",
                "menos-relevante");
    }

    /** Si el usuario elige "precio más bajo", su elección gana a la relevancia. */
    @Test
    void orderChosenByUserWinsOverRelevance() {
        ProductEntity expensive = product("caro");
        ProductEntity cheap = product("barato");
        when(productSearchService.searchRelevantIds("botas", "es"))
                .thenReturn(Optional.of(List.of(expensive.getId(), cheap.getId())));
        when(productRepository.searchStorefrontByIds(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(expensive, cheap));
        doReturn(price(new BigDecimal("50"))).when(pricingService).priceFor(eq(expensive));
        doReturn(summary(expensive, new BigDecimal("50"))).when(productMapper).toSummary(eq(expensive), anyString(),
                any());
        doReturn(price(new BigDecimal("5"))).when(pricingService).priceFor(eq(cheap));
        doReturn(summary(cheap, new BigDecimal("5"))).when(productMapper).toSummary(eq(cheap), anyString(), any());

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters("botas"),
                "price_asc");

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("barato", "caro");
    }

    /**
     * El precio por el que se ordena es el que VE el usuario, no el coste en CNY: entre uno y otro median
     * el margen (variable por producto) y la conversión de divisa, así que el orden no es el mismo.
     */
    @Test
    void sortByPriceUsesTheDisplayedPriceNotTheCost() {
        ProductEntity lowCost = product("coste-bajo");
        ProductEntity costeAlto = product("coste-alto");
        lowCost.setBasePrice(new BigDecimal("10"));
        costeAlto.setBasePrice(new BigDecimal("90"));
        when(productSearchService.searchRelevantIds("botas", "es"))
                .thenReturn(Optional.of(List.of(lowCost.getId(), costeAlto.getId())));
        when(productRepository.searchStorefrontByIds(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(lowCost, costeAlto));
        // El del coste MÁS BAJO se vende MÁS CARO (margen distinto) → ordenar por coste daría el orden inverso.
        doReturn(price(new BigDecimal("99"))).when(pricingService).priceFor(eq(lowCost));
        doReturn(summary(lowCost, new BigDecimal("99"))).when(productMapper).toSummary(eq(lowCost), anyString(), any());
        doReturn(price(new BigDecimal("20"))).when(pricingService).priceFor(eq(costeAlto));
        doReturn(summary(costeAlto, new BigDecimal("20"))).when(productMapper).toSummary(eq(costeAlto), anyString(),
                any());

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters("botas"),
                "price_asc");

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("coste-alto",
                "coste-bajo");
    }

    /** Buscador caído ⇒ se busca por SQL. La tienda nunca se queda sin catálogo por un fallo del índice. */
    @Test
    void ifSearchEngineDoesNotRespondItSearchesViaSql() {
        ProductEntity boots = product("botas");
        when(productSearchService.searchRelevantIds("botas", "es")).thenReturn(Optional.empty());
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(boots)));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters("botas"), null);

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("botas");
    }

    /** El buscador responde "no hay nada": es una respuesta, no un fallo — no se reintenta por SQL. */
    @Test
    void noResultsAreNotRetriedViaSql() {
        when(productSearchService.searchRelevantIds("zzz", "es")).thenReturn(Optional.of(List.of()));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters("zzz"), null);

        assertThat(currentPage.totalElements()).isZero();
        assertThat(currentPage.items()).isEmpty();
        verify(productRepository, never()).searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), isNull(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class));
    }

    /** Sin texto no se molesta al buscador: navegar el catálogo es cosa del SQL. */
    @Test
    void withoutTextTheSearchEngineIsNotUsed() {
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(product("cualquiera"))));

        service.productListFull(0, 20, "es", ProductListFilters.none(), null);

        verify(productSearchService, never()).searchRelevantIds(any(), any());
    }

    /**
     * El filtro «ver los que no suman arancel» se resuelve a la TERNA del grupo, no a una columna del
     * producto: es la terna la que hace que dos productos se declaren igual y la aduana los cuente como una
     * sola línea.
     */
    @Test
    void declarationGroupFilterListsOnlyThoseOfItsTriple() {
        ProductEntity dress = product("vestido");
        UUID group = UUID.randomUUID();
        when(declarationGroupRepository.findById(group)).thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder()
                .id(group).hs6("620443").material("POLYESTER").usageCode("DRESS").build()));
        when(productRepository.idsForCustomsTriple(ProductStatus.ACTIVE, "620443", "POLYESTER", "DRESS", null))
                .thenReturn(List.of(dress.getId()));
        when(productRepository.searchStorefrontByIds(eq(ProductStatus.ACTIVE), eq(List.of(dress.getId())), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(List.of(dress));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", byGroup(group), null);

        assertThat(currentPage.totalElements()).isEqualTo(1);
    }

    @Test
    void aNonexistentGroupReturnsAnEmptyPageNotTheWholeCatalog() {
        // Es la diferencia entre «no hay nada que cumpla esto» y «toma, todo»: lo segundo enseñaría bajo la
        // etiqueta «no suman arancel» productos que sí lo suman.
        UUID group = UUID.randomUUID();
        when(declarationGroupRepository.findById(group)).thenReturn(Optional.empty());

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", byGroup(group), null);

        assertThat(currentPage.items()).isEmpty();
        assertThat(currentPage.totalElements()).isZero();
    }

    @Test
    void withTextAndGroupOnlyWhatIsInBOTHRemains() {
        // El buscador manda en QUÉ casa; el grupo manda en qué se puede prometer. Un producto que casa con
        // el texto pero no comparte terna abriría línea nueva en la aduana y no puede salir bajo la etiqueta.
        ProductEntity ofGroup = product("vestido-azul");
        ProductEntity outsideGroup = product("camiseta-azul");
        UUID group = UUID.randomUUID();
        when(productSearchService.searchRelevantIds("azul", "es"))
                .thenReturn(Optional.of(List.of(outsideGroup.getId(), ofGroup.getId())));
        when(declarationGroupRepository.findById(group)).thenReturn(Optional.of(CustomsDeclarationGroupEntity.builder()
                .id(group).hs6("620443").material("POLYESTER").usageCode("DRESS").build()));
        when(productRepository.idsForCustomsTriple(ProductStatus.ACTIVE, "620443", "POLYESTER", "DRESS", null))
                .thenReturn(List.of(ofGroup.getId()));
        when(productRepository.searchStorefrontByIds(eq(ProductStatus.ACTIVE), eq(List.of(ofGroup.getId())), any(),
                any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(List.of(ofGroup));

        PageResponse<ProductSummaryView> currentPage = service
                .productListFull(
                        0, 20, "es", new ProductListFilters("azul", null, null, null, null, null, null, null, null,
                                null, null, null, null, null, List.of(new ProductListFilters.DutyLine(group, null))),
                        null);

        assertThat(currentPage.totalElements()).isEqualTo(1);
    }

    private ProductListFilters byGroup(UUID group) {
        return new ProductListFilters(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, List.of(new ProductListFilters.DutyLine(group, null)));
    }

    private ProductListFilters filters(String q) {
        return ProductListFilters.basic(q, null, null, null, null);
    }

    private ProductEntity product(String slug) {
        ProductEntity p = ProductEntity.builder().slug(slug).titleZh(slug).status(ProductStatus.ACTIVE)
                .basePrice(BigDecimal.ONE).build();
        p.setId(UUID.randomUUID());
        names.put(p.getId(), slug);
        return p;
    }

    /** Un precio del motor con solo el importe mostrado: es lo unico que mira el filtro. */
    private static PricedAmount price(BigDecimal displayAmount) {
        return new PricedAmount(null, null, displayAmount, "EUR", "\u20ac", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private ProductSummaryView summary(ProductEntity p, BigDecimal displayPrice) {
        String slug = names.getOrDefault(p.getId(), p.getSlug());
        return new ProductSummaryView(p.getId(), slug, slug, null, null, "CNY", null, 0, 0, null, "ACTIVE", null,
                displayPrice, "EUR", "€", null, null, null, false);
    }
}
