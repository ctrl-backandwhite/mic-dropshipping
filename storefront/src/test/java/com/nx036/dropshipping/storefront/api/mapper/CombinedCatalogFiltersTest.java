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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Los filtros del catálogo COMBINADOS devuelven lo que dicen (13-dic-2026).
 *
 * <p>Medido en PRE antes del arreglo: «Zapatos» + «Verificado: No» devolvía zapatos verificados; cualquier
 * búsqueda de texto daba un total clavado en 1000; y sin texto, con filtro de precio, solo se miraban las
 * 5.000 primeras filas del catálogo. Cada prueba fija uno de esos fallos.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CombinedCatalogFiltersTest {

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

    @BeforeEach
    void setUp() {
        when(promotionService.reachFilter(any())).thenReturn(Optional.empty());
        when(pricingService.priceFor(any(ProductEntity.class))).thenReturn(price(BigDecimal.ONE));
        when(productMapper.toSummary(any(), anyString(), any())).thenAnswer(inv -> summary(inv.getArgument(0)));
        when(productMapper.toSummary(any(), anyString())).thenAnswer(inv -> summary(inv.getArgument(0)));
    }

    @Test
    void with_text_the_verified_filter_reaches_the_query() {
        // Lo que se veía en PRE: «Zapatos» + «Verificado: No» devolvía zapatos verificados, porque la
        // consulta por identificadores del buscador no recibía el filtro.
        ProductEntity shoe = product();
        when(productSearchService.searchRelevantIds("zapatos", "es")).thenReturn(Optional.of(List.of(shoe.getId())));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(shoe));

        service.productListFull(0, 24, "es", filters("zapatos", null, false), null);

        verify(productRepository).searchStorefrontByIds(eq(ProductStatus.ACTIVE), anyList(), any(), any(), any(), any(),
                any(), any(), any(), any(), eq(false), isNull());
    }

    @Test
    void with_thousands_of_hits_they_are_queried_in_batches_and_the_total_is_the_real_one() {
        // El buscador devolvía como mucho 1000 identificadores y la pantalla decía «/ 1000» aunque hubiera
        // más. Ahora devuelve todos, y la base de datos se consulta por tandas para no mandar miles de
        // parámetros en una sola sentencia.
        List<ProductEntity> shoes = IntStream.range(0, 2500).mapToObj(i -> product()).toList();
        List<UUID> ids = shoes.stream().map(ProductEntity::getId).toList();
        when(productSearchService.searchRelevantIds("zapatos", "es")).thenReturn(Optional.of(ids));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenAnswer(inv -> {
                    List<UUID> batchRun = inv.getArgument(1);
                    return shoes.stream().filter(p -> batchRun.contains(p.getId())).toList();
                });

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 24, "es",
                filters("zapatos", null, null), null);

        assertThat(currentPage.totalElements()).isEqualTo(2500);
        verify(productRepository, times(3)).searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), isNull());
    }

    @Test
    void without_price_filter_or_sort_only_the_page_is_priced() {
        // Quitar el tope de 1000 solo es viable si no se calcula el precio de miles de productos que no se
        // van a enseñar: sin filtro ni orden por precio, el precio se resuelve al pintar la página.
        List<ProductEntity> shoes = IntStream.range(0, 300).mapToObj(i -> product()).toList();
        when(productSearchService.searchRelevantIds("zapatos", "es"))
                .thenReturn(Optional.of(shoes.stream().map(ProductEntity::getId).toList()));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(shoes);

        service.productListFull(0, 24, "es", filters("zapatos", null, null), null);

        verify(pricingService, never()).priceFor(any(ProductEntity.class));
        verify(productMapper, times(24)).toSummary(any(), anyString());
    }

    @Test
    void without_text_the_price_filter_walks_the_whole_catalog_not_just_5000() {
        // El barrido traía una sola página de 5.000 filas: lo que cumplía el filtro más allá de esa fila no
        // aparecía nunca. Con 6.500 productos baratos tienen que salir los 6.500.
        List<ProductEntity> catalog = new ArrayList<>(IntStream.range(0, 6500).mapToObj(i -> product()).toList());
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenAnswer(inv -> {
                    Pageable pg = inv.getArgument(17);
                    int from = (int) Math.min(pg.getOffset(), catalog.size());
                    int until = Math.min(from + pg.getPageSize(), catalog.size());
                    return new PageImpl<>(catalog.subList(from, until), pg, catalog.size());
                });

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 24, "es", new ProductListFilters(null,
                null, null, null, new BigDecimal("10"), null, null, null, null, null, null, null, null, null, null),
                null);

        assertThat(currentPage.totalElements()).isEqualTo(6500);
    }

    @Test
    void if_filters_empty_the_strict_pass_it_retries_broadly() {
        // La base de datos reintenta en amplio cuando el resultado YA FILTRADO sale vacío; el buscador solo
        // lo hacía si la pasada estricta no traía nada. Texto + categoría salía vacío con el buscador y no
        // sin él.
        UUID category = UUID.randomUUID();
        ProductEntity fromAnotherCategory = product();
        ProductEntity fromTheCategory = product();
        when(productSearchService.searchRelevantIds("zapatos", "es"))
                .thenReturn(Optional.of(List.of(fromAnotherCategory.getId())));
        when(productSearchService.searchWideIds("zapatos", "es"))
                .thenReturn(Optional.of(List.of(fromTheCategory.getId())));
        when(productRepository.searchStorefrontByIds(any(), anyList(), eq(category), any(), any(), any(), any(), any(),
                any(), any(), any(), any())).thenAnswer(inv -> {
                    List<UUID> batchRun = inv.getArgument(1);
                    return batchRun.contains(fromTheCategory.getId()) ? List.of(fromTheCategory) : List.of();
                });

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 24, "es",
                ProductListFilters.basic("zapatos", category, null, null, null), null);

        assertThat(currentPage.totalElements()).isEqualTo(1);
        assertThat(currentPage.items().get(0).id()).isEqualTo(fromTheCategory.getId());
    }

    @Test
    void the_text_reaches_the_search_engine_without_like_escapes() {
        // `t_shirt` se escapaba para el LIKE del SQL (`t\_shirt`) antes de mandarlo al buscador, que no usa LIKE.
        when(productSearchService.searchRelevantIds(anyString(), anyString())).thenReturn(Optional.of(List.of()));

        service.productListFull(0, 24, "es", filters("t_shirt", null, null), null);

        verify(productSearchService).searchRelevantIds("t_shirt", "es");
    }

    @Test
    void the_country_reaches_the_search_query_by_ids() {
        // Texto + país: OpenSearch decide qué casa y la BD aplica el país. Si el país no llegase aquí,
        // «zapatillas» + España devolvería zapatillas de cualquier país.
        ProductEntity shoe = product();
        when(productSearchService.searchRelevantIds("zapatos", "es")).thenReturn(Optional.of(List.of(shoe.getId())));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(shoe));

        service.productListFull(0, 24, "es", filters("zapatos", null, null).withStockCountry("es"), null);

        verify(productRepository).searchStorefrontByIds(eq(ProductStatus.ACTIVE), anyList(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), eq("ES"));
    }

    @Test
    void the_country_reaches_the_listing_query_and_the_price_sweep() {
        // Sin texto, el país entra por `searchStorefront`; con un rango de precio el listado pasa por el barrido en
        // memoria, que llama a la MISMA consulta: el país tiene que viajar también por ahí.
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<ProductEntity>(List.of(), inv.getArgument(17), 0));
        ProductListFilters withPrice = new ProductListFilters(null, null, null, null, new BigDecimal("10"), null, null,
                null, null, null, null, null, null, null, null);

        service.productListFull(0, 24, "es", ProductListFilters.none().withStockCountry("CN"), null);
        service.productListFull(0, 24, "es", withPrice.withStockCountry("CN"), null);

        verify(productRepository, times(2)).searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), eq("CN"), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class));
    }

    @Test
    void without_country_the_query_gets_null_and_the_listing_is_the_usual_one() {
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<ProductEntity>(List.of(), inv.getArgument(17), 0));

        service.productListFull(0, 24, "es", ProductListFilters.none(), null);
        service.productListFull(0, 24, "es", ProductListFilters.none().withStockCountry("  "), null);

        verify(productRepository, times(2)).searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), isNull(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class));
    }

    @Test
    void the_country_count_is_requested_only_for_active_products_and_returned_typed() {
        // El recuento tiene que ser sobre lo que el listado puede enseñar: la consulta ya exige imagen espejada y
        // categorías visibles; aquí se fija que se pide ACTIVE y que las filas se traducen a {code, count}.
        when(productRepository.countVisibleByStockCountry(ProductStatus.ACTIVE))
                .thenReturn(List.<Object[]>of(new Object[]{"CN", 7L}, new Object[]{"ES", 2L}));

        var countries = service.stockCountries();

        assertThat(countries).extracting("code", "count").containsExactly(org.assertj.core.groups.Tuple.tuple("CN", 7L),
                org.assertj.core.groups.Tuple.tuple("ES", 2L));
    }

    private static ProductListFilters filters(String q, UUID category, Boolean verifiedOnly) {
        return new ProductListFilters(q, category, null, null, null, null, null, null, null, null, null, null,
                verifiedOnly, null, null);
    }

    private static ProductEntity product() {
        ProductEntity p = ProductEntity.builder().slug("p").titleZh("p").status(ProductStatus.ACTIVE)
                .basePrice(BigDecimal.ONE).build();
        p.setId(UUID.randomUUID());
        return p;
    }

    private static PricedAmount price(BigDecimal displayAmount) {
        return new PricedAmount(null, null, displayAmount, "EUR", "€", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static ProductSummaryView summary(ProductEntity p) {
        return new ProductSummaryView(p.getId(), p.getSlug(), p.getSlug(), null, null, "CNY", null, 0, 0, null,
                "ACTIVE", null, BigDecimal.ONE, "EUR", "€", null, null, null, false);
    }
}
