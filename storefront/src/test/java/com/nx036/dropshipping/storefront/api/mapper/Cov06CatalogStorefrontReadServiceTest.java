package com.nx036.dropshipping.storefront.api.mapper;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryBreadcrumb;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SupplierView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.VariantView;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService.IndexedSupplier;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.SupplierRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.storefront.application.service.ProductViewHistoryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Proyección de lectura del escaparate (categorías, proveedores, variantes y listado de productos).
 * Todo lo que aquí se decide lo ve el comprador: qué nombre lleva la categoría en su idioma, qué
 * variantes puede elegir y qué productos entran en el rango de precio de SU divisa.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov06CatalogStorefrontReadServiceTest {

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

    /** Sin cabecera de la app la regla no oculta nada: el mock responde «no oculto». */
    @Mock
    AppHiddenCategories hiddenInAppOnes;

    @InjectMocks
    CatalogStorefrontReadService service;

    /**
     * Precio de venta por defecto para cualquier variante: los tests de imagen/opciones/sku no miran
     * el precio, pero variantView SIEMPRE precia (nunca sirve el coste CNY del proveedor).
     */
    @org.junit.jupiter.api.BeforeEach
    void defaultSalePrice() {
        // El listado consulta reachFilter en cada llamada; sin promoción activa devuelve vacío (sin filtro).
        org.mockito.Mockito.lenient().when(promotionService.reachFilter(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.Optional.empty());
        PricedAmount sale = org.mockito.Mockito.mock(PricedAmount.class);
        org.mockito.Mockito.lenient().when(sale.displayAmount()).thenReturn(java.math.BigDecimal.ONE);
        org.mockito.Mockito.lenient().when(pricingService.priceFor(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(ProductVariantEntity.class))).thenReturn(sale);
    }

    /* ============================ nombre traducido ============================ */

    /** El idioma se compara sin distinguir mayúsculas: "ES" y "es" son el mismo idioma. */
    @Test
    void theCategoryNameUsesRequestedLanguageCaseInsensitively() {
        CategoryEntity c = category("moda", "服装", 0);
        c.setTranslations(new ArrayList<>(List.of(translation(c, "es", "Moda"), translation(c, "en", "Fashion"))));

        assertThat(CatalogStorefrontReadService.translatedName(c, "ES")).isEqualTo("Moda");
        assertThat(CatalogStorefrontReadService.translatedName(c, "en")).isEqualTo("Fashion");
    }

    /** Sin traducción para ese idioma se enseña el nombre chino: nunca una celda vacía en el menú. */
    @Test
    void withoutTranslationItFallsBackToTheChineseName() {
        CategoryEntity c = category("moda", "服装", 0);

        assertThat(CatalogStorefrontReadService.translatedName(c, "nl")).isEqualTo("服装");
    }

    /* ============================ resolución de categoría ============================ */

    /** La ruta admite id o slug: si el texto es un UUID se busca por id, si no, por slug. */
    @Test
    void theCategoryIsResolvedByIdOrSlug() {
        UUID id = UUID.randomUUID();
        CategoryEntity byId = category("moda", "服装", 0);
        CategoryEntity bySlug = category("zapatos", "鞋", 1);
        when(categoryRepository.findById(id)).thenReturn(Optional.of(byId));
        when(categoryRepository.findBySlug("zapatos")).thenReturn(Optional.of(bySlug));

        assertThat(service.resolveCategory(id.toString())).isSameAs(byId);
        assertThat(service.resolveCategory("zapatos")).isSameAs(bySlug);
    }

    @Test
    void aMissingSlugIs404() {
        when(categoryRepository.findBySlug("no-existe")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolveCategory("no-existe")).isInstanceOf(NotFoundException.class);
    }

    /** Un id con forma de UUID que no está en la tabla NO debe reintentarse como slug: es un 404. */
    @Test
    void aMissingUuidShapedIdIs404WithoutSlugLookup() {
        UUID id = UUID.randomUUID();
        String idAsText = id.toString();
        when(categoryRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolveCategory(idAsText)).isInstanceOf(NotFoundException.class);
        verify(categoryRepository, never()).findBySlug(anyString());
    }

    /* ============================ migas y árbol ============================ */

    /** Las migas van de la RAÍZ a la categoría pedida: al revés, el usuario navegaría hacia atrás. */
    @Test
    void breadcrumbsGoFromRootToTheRequestedCategory() {
        CategoryEntity root = category("moda", "服装", 0);
        CategoryEntity child = category("mujer", "女装", 0);
        child.setParent(root);
        CategoryEntity grandchild = category("vestidos", "连衣裙", 0);
        grandchild.setParent(child);
        when(categoryRepository.findBySlug("vestidos")).thenReturn(Optional.of(grandchild));

        List<CategoryBreadcrumb> breadcrumbs = service.categoryBreadcrumb("vestidos", "es");

        assertThat(breadcrumbs).extracting(CategoryBreadcrumb::slug).containsExactly("moda", "mujer", "vestidos");
    }

    /** El árbol se arma en memoria: raíces e hijos ordenados por posición y con su número de productos. */
    @Test
    void theCategoryTreeIsSortedByPositionAndCarriesCounts() {
        CategoryEntity rootB = category("b", "B", 2);
        CategoryEntity rootA = category("a", "A", 1);
        CategoryEntity childA2 = category("a2", "A2", 5);
        childA2.setParent(rootA);
        CategoryEntity childA1 = category("a1", "A1", 1);
        childA1.setParent(rootA);
        when(categoryRepository.findAllWithTranslations()).thenReturn(List.of(rootB, childA2, rootA, childA1));
        when(categoryRepository.productCountByCategory())
                .thenReturn(List.<Object[]>of(new Object[]{rootA.getId(), 9L}));

        List<CategoryView> tree = service.categoriesTree("es");

        assertThat(tree).extracting(CategoryView::slug).containsExactly("a", "b");
        assertThat(tree.get(0).directProductCount()).isEqualTo(9);
        assertThat(tree.get(0).children()).extracting(CategoryView::slug).containsExactly("a1", "a2");
        assertThat(tree.get(1).directProductCount()).isZero(); // sin fila en el GROUP BY → 0, no nulo
    }

    /** El listado plano solo devuelve las raíces (el menú de primer nivel), no el árbol entero. */
    @Test
    void theFlatListOnlyReturnsRoots() {
        CategoryEntity root = category("moda", "服装", 0);
        when(categoryRepository.findByParentIsNullOrderByPositionAsc()).thenReturn(List.of(root));
        when(categoryRepository.productCountByCategory()).thenReturn(List.of());

        List<CategoryView> plano = service.categoriesFlat("es");

        assertThat(plano).hasSize(1);
        assertThat(plano.get(0).children()).isEmpty();
    }

    /* ============================ proveedores ============================ */

    /** Con el índice disponible los proveedores salen de ahí y no se toca la base de datos. */
    @Test
    void suppliersAreServedFromTheIndexWhenAvailable() {
        IndexedSupplier fila = new IndexedSupplier(UUID.randomUUID(), "ext", "Fábrica", "工厂", "CN", "Yiwu",
                new BigDecimal("4.5"), 6, true, false, 21);
        when(supplierSearchService.listFromIndex(null)).thenReturn(Optional.of(List.of(fila)));

        List<SupplierView> vistas = service.suppliers();

        assertThat(vistas).hasSize(1);
        assertThat(vistas.get(0).productCount()).isEqualTo(21);
        verify(supplierRepository, never()).findAll();
    }

    /** Índice caído: se listan de la BD ordenados por nombre SIN distinguir mayúsculas. */
    @Test
    void withoutIndexSuppliersAreSortedByNameIgnoringCase() {
        SupplierEntity zeta = supplier("zeta");
        SupplierEntity alpha = supplier("Alfa");
        when(supplierSearchService.listFromIndex(null)).thenReturn(Optional.empty());
        when(supplierRepository.findAll()).thenReturn(List.of(zeta, alpha));

        List<SupplierView> vistas = service.suppliers();

        assertThat(vistas).extracting(SupplierView::name).containsExactly("Alfa", "zeta");
    }

    @Test
    void theDetailOfAMissingSupplierIs404() {
        UUID id = UUID.randomUUID();
        when(supplierRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.supplierDetail(id)).isInstanceOf(NotFoundException.class);
    }

    /* ============================ variantes ============================ */

    /** Una variante desactivada no se puede comprar: no aparece entre las opciones del producto. */
    @Test
    void disabledVariantsAreNotOffered() {
        UUID productId = UUID.randomUUID();
        when(variantRepository.findByProductId(productId))
                .thenReturn(List.of(variant("SKU-A", true), variant("SKU-B", false)));

        List<VariantView> vistas = service.variantsForProduct(productId);

        assertThat(vistas).extracting(VariantView::sku).containsExactly("SKU-A");
    }

    /** La foto espejada en nuestro almacenamiento manda sobre la del proveedor (la de origen caduca). */
    @Test
    void theVariantImageComesFromOurStorageIfMirrored() {
        ProductVariantEntity mirrored = variant("SKU-A", true);
        mirrored.setImageCdnUrl("https://cdn/propia.jpg");
        mirrored.setImageSourceUrl("https://1688/origen.jpg");
        ProductVariantEntity sourceOnly = variant("SKU-B", true);
        sourceOnly.setImageSourceUrl("https://1688/origen.jpg");

        assertThat(service.variantView(mirrored).imageUrl()).isEqualTo("https://cdn/propia.jpg");
        assertThat(service.variantView(sourceOnly).imageUrl()).isEqualTo("https://1688/origen.jpg");
    }

    /** Sin opciones no se devuelve null: el front recorre el mapa sin comprobarlo. */
    @Test
    void aVariantWithoutOptionsReturnsAnEmptyMap() {
        ProductVariantEntity v = variant("SKU-A", true);
        v.setOptions(null);

        assertThat(service.variantView(v).options()).isEmpty();
    }

    /** La búsqueda por SKU acepta también el identificador externo, y sin distinguir mayúsculas. */
    @Test
    void theVariantIsFoundBySkuOrExternalId() {
        UUID productId = UUID.randomUUID();
        ProductVariantEntity v = variant("SKU-A", true);
        v.setExternalId("EXT-77");
        when(variantRepository.findByProductId(productId)).thenReturn(List.of(v));

        assertThat(service.variantBySku(productId, "sku-a").sku()).isEqualTo("SKU-A");
        assertThat(service.variantBySku(productId, "ext-77").sku()).isEqualTo("SKU-A");
    }

    @Test
    void aMissingSkuIs404() {
        UUID productId = UUID.randomUUID();
        when(variantRepository.findByProductId(productId)).thenReturn(List.of(variant("SKU-A", true)));

        assertThatThrownBy(() -> service.variantBySku(productId, "SKU-Z")).isInstanceOf(NotFoundException.class);
    }

    /* ============================ orden del listado ============================ */

    /**
     * Cada criterio ordena por su columna Y TERMINA EN {@code id}.
     *
     * <p>El desempate no es cosmético: los campos por los que se ordena empatan en masa —5.181 de 5.485
     * productos comparten {@code trendScore = 0}—, y sin un criterio final estable PostgreSQL devuelve las
     * filas empatadas en el orden que le convenga, que cambia entre consultas. El efecto medido era que la
     * misma página del catálogo devolvía productos distintos, así que al comprador le salían repetidos unos
     * y otros no le salían nunca. Si alguien quita el desempate, estos casos fallan.
     */
    @Test
    void eachSortCriterionMapsToItsColumnAndBreaksTiesById() {
        Sort id = Sort.by(Sort.Direction.ASC, "id");
        assertThat(service.sortFor("price_asc")).isEqualTo(Sort.by(Sort.Direction.ASC, "basePrice").and(id));
        assertThat(service.sortFor("price_desc")).isEqualTo(Sort.by(Sort.Direction.DESC, "basePrice").and(id));
        assertThat(service.sortFor("newest")).isEqualTo(Sort.by(Sort.Direction.DESC, "createdAt").and(id));
        assertThat(service.sortFor("sales")).isEqualTo(Sort.by(Sort.Direction.DESC, "monthlySales").and(id));
        assertThat(service.sortFor("lists")).isEqualTo(Sort.by(Sort.Direction.DESC, "monthlySales").and(id));
        assertThat(service.sortFor("rating")).isEqualTo(Sort.by(Sort.Direction.DESC, "rating").and(id));
        assertThat(service.sortFor("inventory")).isEqualTo(Sort.by(Sort.Direction.DESC, "inventoryCount").and(id));
    }

    /**
     * Con semilla, el criterio NO cambia: lo que se baraja es el desempate.
     *
     * <p>Es la diferencia entre «enseñar variedad» y «romper la ordenación». Si el azar entrara en el
     * criterio, pedir «precio ascendente» dejaría de ordenar por precio.
     */
    @Test
    void theSeedShufflesTiesButRespectsTheCriterion() {
        Sort withSeed = service.sortFor("price_asc", 7);

        assertThat(withSeed).hasSize(2);
        assertThat(withSeed.iterator().next()).isEqualTo(Sort.Order.asc("basePrice"));
        // El segundo ya no es `id`: es la expresión barajada.
        assertThat(withSeed.getOrderFor("id")).isNull();
    }

    /** Sin semilla se mantiene EXACTAMENTE el orden fijo de siempre: el cambio no toca a quien no la manda. */
    @Test
    void withoutSeedTheOrderStaysTheUsualOne() {
        assertThat(service.sortFor("price_asc", null)).isEqualTo(service.sortFor("price_asc"));
    }

    /**
     * La misma semilla da SIEMPRE el mismo orden, y semillas distintas dan órdenes distintos.
     *
     * <p>Lo primero es lo que sostiene la paginación: con el scroll infinito, si la página 3 se pidiera con
     * otro orden que la 2, al comprador le saldrían productos repetidos y otros no le saldrían nunca.
     */
    @Test
    void theSameSeedAlwaysGivesTheSameOrder() {
        assertThat(service.sortFor("best_match", 7)).isEqualTo(service.sortFor("best_match", 7));
        assertThat(service.sortFor("best_match", 7)).isNotEqualTo(service.sortFor("best_match", 8));
    }

    /**
     * Cualquier entero cae dentro de las 32 barajas, incluidos los negativos y los enormes.
     *
     * <p>La semilla la manda el navegador, así que llega texto de fuera hasta la consulta. No se sanea con
     * una expresión regular: se recibe como {@code int} y se reduce con {@code floorMod}, de modo que lo
     * que se interpola solo puede ser un número entre 0 y 31. Aquí se comprueba que no hay valor —ni
     * negativo, ni desbordado— que se escape de ese rango.
     */
    @Test
    void anyIntegerFallsWithinTheDecks() {
        assertThat(service.sortFor("best_match", -5)).isEqualTo(service.sortFor("best_match", 27));
        assertThat(service.sortFor("best_match", 32)).isEqualTo(service.sortFor("best_match", 0));
        assertThat(service.sortFor("best_match", Integer.MIN_VALUE))
                .isEqualTo(service.sortFor("best_match", Math.floorMod(Integer.MIN_VALUE, 32)));
        // Y en ningún caso la expresión lleva algo que no sean dígitos entre las comillas.
        assertThat(service.sortFor("best_match", Integer.MAX_VALUE).toString()).matches(".*'\\d+'.*");
    }

    /**
     * «Variado» deja que mande la baraja: no hay criterio por delante.
     *
     * <p>Es lo que hace que el catálogo enseñe cosas distintas al recargar. Con cualquier otro orden el
     * azar solo rompe EMPATES, y el orden por defecto del escaparate era «más recientes», donde cada
     * producto tiene su fecha y no empata con nadie: la baraja no cambiaba nada. Se detectó mirando el
     * catálogo en el navegador, no en las pruebas, porque estas lo ejercitaban por relevancia —donde
     * 5.181 de 5.485 productos empatan— y allí sí barajaba.
     */
    @Test
    void theMixedOrderIsDecidedByTheDeck() {
        Sort mixed = service.sortFor("random", 7);

        assertThat(mixed).hasSize(1);
        assertThat(mixed.getOrderFor("createdAt")).isNull();
        assertThat(mixed.getOrderFor("trendScore")).isNull();
        assertThat(mixed).isNotEqualTo(service.sortFor("random", 8));
    }

    /** Sin semilla, «variado» cae al orden estable por id: nunca a un orden que PostgreSQL decida. */
    @Test
    void theMixedOrderWithoutSeedIsStillStable() {
        assertThat(service.sortFor("random", null)).isEqualTo(Sort.by(Sort.Direction.ASC, "id"));
    }

    /** Sin criterio (o con uno desconocido) manda la relevancia: nunca un orden arbitrario. */
    @Test
    void withoutASortCriterionRelevanceRules() {
        Sort expected = Sort.by(Sort.Direction.DESC, "trendScore").and(Sort.by(Sort.Direction.ASC, "id"));
        assertThat(service.sortFor(null)).isEqualTo(expected);
        assertThat(service.sortFor("inventado")).isEqualTo(expected);
    }

    /* ============================ listado de productos ============================ */

    /** El tamaño de página se acota a 100 aunque lo pidan mayor. */
    @Test
    void theListingPageSizeIsCappedAtOneHundred() {
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 100), 0));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 5000, "es", ProductListFilters.none(),
                null);

        assertThat(currentPage.size()).isEqualTo(100);
    }

    /**
     * El filtro de precio se aplica sobre el precio YA convertido a la divisa del usuario: filtrarlo en
     * SQL (que solo conoce el precio en yuanes) daría rangos sin sentido para quien navega en euros.
     * Un producto sin precio queda fuera cuando hay filtro.
     */
    @Test
    void thePriceFilterWorksOnThePriceInUserCurrency() {
        ProductEntity cheap = product("barato");
        ProductEntity expensive = product("caro");
        ProductEntity withoutPrice = product("sin-precio");
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(List.of(cheap, expensive, withoutPrice)));
        when(pricingService.priceFor(cheap)).thenReturn(price(new BigDecimal("10.00")));
        when(productMapper.toSummary(eq(cheap), eq("es"), any()))
                .thenReturn(summary("barato", new BigDecimal("10.00")));
        when(pricingService.priceFor(expensive)).thenReturn(price(new BigDecimal("90.00")));
        when(productMapper.toSummary(eq(expensive), eq("es"), any()))
                .thenReturn(summary("caro", new BigDecimal("90.00")));
        when(pricingService.priceFor(withoutPrice)).thenReturn(price(null));
        when(productMapper.toSummary(eq(withoutPrice), eq("es"), any())).thenReturn(summary("sin-precio", null));

        ProductListFilters filters = ProductListFilters.basic(null, null, null, new BigDecimal("5.00"),
                new BigDecimal("50.00"));
        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters, null);

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("barato");
        assertThat(currentPage.totalElements()).isEqualTo(1);
    }

    /**
     * Con filtro de precio NO se construye el resumen de todo el barrido, solo el de la pagina.
     *
     * <p>Esto es lo que costaba 25 segundos. El filtro de precio no se puede delegar al SQL —el numero
     * que se ve sale de coste → margen → recargo → subvenciones → divisa, y la base solo guarda el coste
     * en CNY— asi que se barren hasta 5.000 productos. El fallo no era el barrido: era que el filtro iba
     * DESPUES de mapear, de modo que se construia el resumen de los 5.000 para quedarse con 36, y
     * construir un resumen toca tres colecciones perezosas por producto.
     *
     * <p>Medido en preproduccion con 11.963 referencias: sin filtro 0,57 s; con un filtro que no casa
     * nada y va ANTES del mapeo 0,69 s; con el de precio 9,5 s, y de 21 a 27 s en frio. Los tres numeros
     * dicen que traer las filas vale medio segundo y que el coste estaba en hidratarlas para tirarlas.
     *
     * <p>Se afirma sobre el NUMERO DE RESUMENES, que es la causa, y no sobre el tiempo: una prueba de
     * reloj mide la maquina que la corre y falla sola el dia que la maquina va cargada.
     */
    @Test
    void withAPriceFilterOnlyThePageSummaryIsBuilt() {
        List<ProductEntity> sweep = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            ProductEntity p = product("p" + i);
            sweep.add(p);
            when(pricingService.priceFor(p)).thenReturn(price(new BigDecimal("10.00")));
            when(productMapper.toSummary(eq(p), eq("es"), any())).thenReturn(summary("p" + i, new BigDecimal("10.00")));
        }
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(sweep));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 10, "es",
                ProductListFilters.basic(null, null, null, null, new BigDecimal("50.00")), null);

        // Los 50 pasan el filtro, pero solo caben 10: el total los cuenta a todos.
        assertThat(currentPage.items()).hasSize(10);
        assertThat(currentPage.totalElements()).isEqualTo(50);
        // Y SOLO esos 10 se han convertido en vista. Antes eran los 50.
        verify(productMapper, times(10)).toSummary(any(ProductEntity.class), eq("es"), any());
        verify(productMapper, never()).toSummary(any(ProductEntity.class), anyString());
    }

    /**
     * «Precio más bajo» ordena por el precio que se VE, también sin filtro de precio.
     *
     * <p>El listado sin filtros ordenaba en SQL por {@code basePrice}, que es el coste del proveedor
     * en CNY. Entre el coste y el precio mostrado median el margen interno, el recargo y las bolsas
     * de subvención —por producto—, así que el orden del coste no es el orden del precio. Medido en
     * preproducción el 22-oct-2026: pedir {@code price_asc} devolvía una página que NO estaba
     * ordenada por el precio que se pinta en cada tarjeta.
     *
     * <p>Aquí el coste dice «a, b, c» y el precio mostrado dice «c, a, b»: lo que tiene que salir es
     * lo segundo.
     */
    @Test
    void priceSortWithoutFilterUsesTheShownPriceNotTheCost() {
        ProductEntity a = product("a");
        ProductEntity b = product("b");
        ProductEntity c = product("c");
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(List.of(a, b, c)));
        when(pricingService.priceFor(a)).thenReturn(price(new BigDecimal("20.00")));
        when(pricingService.priceFor(b)).thenReturn(price(new BigDecimal("30.00")));
        when(pricingService.priceFor(c)).thenReturn(price(new BigDecimal("10.00")));
        for (ProductEntity p : List.of(a, b, c)) {
            String slug = p.getSlug();
            when(productMapper.toSummary(eq(p), eq("es"), any()))
                    .thenAnswer(inv -> summary(slug, ((PricedAmount) inv.getArgument(2)).displayAmount()));
        }

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es",
                ProductListFilters.basic(null, null, null, null, null), "price_asc");

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("c", "a", "b");
    }

    /** Los extremos del rango entran: el usuario que filtra "hasta 90" espera ver el de 90. */
    @Test
    void thePriceRangeIncludesItsBounds() {
        ProductEntity exact = product("justo");
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(List.of(exact)));
        when(pricingService.priceFor(exact)).thenReturn(price(new BigDecimal("90.00")));
        when(productMapper.toSummary(eq(exact), eq("es"), any())).thenReturn(summary("justo", new BigDecimal("90.00")));

        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es",
                ProductListFilters.basic(null, null, null, null, new BigDecimal("90.00")), null);

        assertThat(currentPage.items()).hasSize(1);
    }

    /** Filtro de certificación: coincidencia parcial y sin distinguir mayúsculas ("ce" encuentra "CE-EMC"). */
    @Test
    void theCertificationFilterIsPartialAndCaseInsensitive() {
        ProductEntity withCe = product("con-ce");
        withCe.setCertifications(List.of("CE-EMC"));
        ProductEntity withoutCert = product("sin-cert");
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(List.of(withCe, withoutCert)));
        // Sin filtro ni orden por precio, el precio se resuelve al pintar la página (resumen de dos argumentos).
        when(productMapper.toSummary(eq(withCe), eq("es"))).thenReturn(summary("con-ce", new BigDecimal("10")));

        ProductListFilters filters = new ProductListFilters(null, null, null, null, null, null, null, null, null, null,
                null, "ce", null, null, null);
        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", filters, null);

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("con-ce");
    }

    /**
     * El filtro de verificados viaja a la CONSULTA, no se aplica en memoria.
     *
     * <p>Antes se filtraba sobre el resultado, y para eso el servicio tomaba un atajo: cargaba las primeras
     * 5.000 filas y filtraba sobre ellas. Con un catálogo mayor —hoy son 5.491 productos— los de fuera del
     * corte no se filtraban NUNCA, así que «Verificado: No» devolvía cero sin que nada fallara. Y como el
     * orden no era estable, qué 5.000 entraban cambiaba en cada consulta: el filtro funcionaba en un
     * entorno y no en otro. Lo que se fija aquí es que el valor llega al repositorio.
     */
    @Test
    void theVerifiedFilterTravelsToTheQuery() {
        ProductEntity pending = product("pendiente");
        pending.setVerified(null);
        when(productRepository.searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class))).thenReturn(new PageImpl<>(List.of(pending)));
        when(productMapper.toSummary(pending, "es")).thenReturn(summary("pendiente", new BigDecimal("10")));

        ProductListFilters onlyPending = new ProductListFilters(null, null, null, null, null, null, null, null, null,
                null, null, null, Boolean.FALSE, null, null);
        PageResponse<ProductSummaryView> currentPage = service.productListFull(0, 20, "es", onlyPending, null);

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("pendiente");
        // El 13.º argumento es `verified`: tiene que llegar FALSE, no null.
        ArgumentCaptor<Boolean> captor = ArgumentCaptor.forClass(Boolean.class);
        verify(productRepository).searchStorefront(eq(ProductStatus.ACTIVE), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), captor.capture(), isNull(), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class));
        assertThat(captor.getValue()).isFalse();
    }

    /* ============================ favoritos ============================ */

    @Test
    void withoutFavouritesThePageIsEmptyAndTheCatalogIsNotQueried() {
        PageResponse<ProductSummaryView> currentPage = service.favorites(List.of(), 0, 20, "es");

        assertThat(currentPage.items()).isEmpty();
        assertThat(currentPage.totalElements()).isZero();
        verify(productRepository, never()).findAllById(any());
    }

    /**
     * Los favoritos se devuelven en el ORDEN en que llegan (del más reciente al más antiguo) y los
     * productos que ya no están activos se omiten en vez de enseñarse como comprables.
     */
    @Test
    void favouritesKeepTheirOrderAndSkipInactiveOnes() {
        ProductEntity recent = product("reciente");
        ProductEntity old = product("antiguo");
        ProductEntity withdrawn = product("retirado");
        withdrawn.setStatus(ProductStatus.DRAFT);
        List<UUID> ids = List.of(recent.getId(), withdrawn.getId(), old.getId());
        when(productRepository.findAllById(ids)).thenReturn(List.of(old, withdrawn, recent));
        when(productMapper.toSummary(recent, "es")).thenReturn(summary("reciente", new BigDecimal("1")));
        when(productMapper.toSummary(old, "es")).thenReturn(summary("antiguo", new BigDecimal("1")));

        PageResponse<ProductSummaryView> currentPage = service.favorites(ids, 0, 20, "es");

        assertThat(currentPage.items()).extracting(ProductSummaryView::slug).containsExactly("reciente", "antiguo");
        assertThat(currentPage.totalElements()).isEqualTo(2);
    }

    /** Pedir una página más allá del final devuelve vacío, no una excepción de índice. */
    @Test
    void anOutOfRangeFavouritesPageReturnsEmpty() {
        ProductEntity one = product("uno");
        List<UUID> ids = List.of(one.getId());
        when(productRepository.findAllById(ids)).thenReturn(List.of(one));
        when(pricingService.priceFor(one)).thenReturn(price(new BigDecimal("1")));
        when(productMapper.toSummary(eq(one), eq("es"), any())).thenReturn(summary("uno", new BigDecimal("1")));

        PageResponse<ProductSummaryView> currentPage = service.favorites(ids, 5, 20, "es");

        assertThat(currentPage.items()).isEmpty();
        assertThat(currentPage.totalElements()).isEqualTo(1);
    }

    /* ============================ vista de categoría con hijos ============================ */

    /** El detalle de una categoría cuenta sus productos con un COUNT indexado, no cargando la tabla. */
    @Test
    void theCategoryDetailCarriesItsCountAndChildren() {
        CategoryEntity root = category("moda", "服装", 0);
        CategoryEntity child = category("mujer", "女装", 0);
        child.setParent(root);
        when(categoryRepository.findBySlug("moda")).thenReturn(Optional.of(root));
        when(categoryRepository.findByParent_IdOrderByPositionAsc(root.getId())).thenReturn(List.of(child));
        when(categoryRepository.findByParent_IdOrderByPositionAsc(child.getId())).thenReturn(List.of());
        when(productRepository.countByCategoryId(root.getId())).thenReturn(15L);
        when(productRepository.countByCategoryId(child.getId())).thenReturn(4L);

        CategoryView vista = service.categoryDetail("moda", "es");

        assertThat(vista.directProductCount()).isEqualTo(15);
        assertThat(vista.children()).hasSize(1);
        assertThat(vista.children().get(0).directProductCount()).isEqualTo(4);
        assertThat(vista.parentId()).isNull();
    }

    /** Los hijos de una categoría se devuelven SIN sus propios descendientes (el menú los carga al abrir). */
    @Test
    void categoryChildrenComeWithoutDescendants() {
        CategoryEntity root = category("moda", "服装", 0);
        CategoryEntity child = category("mujer", "女装", 0);
        child.setParent(root);
        when(categoryRepository.findBySlug("moda")).thenReturn(Optional.of(root));
        when(categoryRepository.findByParent_IdOrderByPositionAsc(root.getId())).thenReturn(List.of(child));

        List<CategoryView> children = service.categoryChildren("moda", "es");

        assertThat(children).hasSize(1);
        assertThat(children.get(0).children()).isEmpty();
        assertThat(children.get(0).parentId()).isEqualTo(root.getId());
    }

    /* ============================ helpers ============================ */

    private static CategoryEntity category(String slug, String nameZh, int position) {
        CategoryEntity c = CategoryEntity.builder().slug(slug).nameZh(nameZh).position(position).active(true)
                .translations(new ArrayList<>()).build();
        c.setId(UUID.randomUUID());
        return c;
    }

    private static CategoryTranslationEntity translation(CategoryEntity c, String lang, String name) {
        return CategoryTranslationEntity.builder().category(c).language(lang).name(name).build();
    }

    private static SupplierEntity supplier(String name) {
        SupplierEntity s = SupplierEntity.builder().name(name).externalId("ext-" + name).source("1688").build();
        s.setId(UUID.randomUUID());
        return s;
    }

    private static ProductVariantEntity variant(String sku, boolean active) {
        ProductVariantEntity v = ProductVariantEntity.builder().sku(sku).active(active).stock(5)
                .price(new BigDecimal("10")).options(Map.of("color", "rojo")).build();
        v.setId(UUID.randomUUID());
        return v;
    }

    private static ProductEntity product(String slug) {
        ProductEntity p = ProductEntity.builder().slug(slug).titleZh(slug).status(ProductStatus.ACTIVE).build();
        p.setId(UUID.randomUUID());
        return p;
    }

    /**
     * Un precio tal como lo devuelve el motor, con solo el importe mostrado relleno.
     *
     * <p>El filtro de precio del listado mira el PRECIO, no la vista: desde el 22-oct-2026 se
     * tarifica antes de construir el resumen para no construir 5.000 y quedarse con 36.
     */
    private static PricedAmount price(BigDecimal displayAmount) {
        return new PricedAmount(null, null, displayAmount, "EUR", "\u20ac", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static ProductSummaryView summary(String slug, BigDecimal displayPrice) {
        return new ProductSummaryView(UUID.randomUUID(), slug, slug, null, null, "CNY", null, 0, 0, null, "ACTIVE",
                null, displayPrice, "EUR", "€", null, null, null, false);
    }

    /**
     * La variante se sirve a PRECIO DE VENTA. v.getPrice() es el coste CNY del proveedor, y servirlo
     * por el API público regalaba el margen a cualquier usuario logueado (y a los partners).
     */
    @Test
    void theVariantNeverShowsTheSupplierCost() {
        ProductVariantEntity v = variant("SKU-A", true);
        v.setPrice(new java.math.BigDecimal("5.38")); // coste CNY 1688
        PricedAmount sale = org.mockito.Mockito.mock(PricedAmount.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(sale.displayAmount()).thenReturn(new java.math.BigDecimal("2.70"));
        when(pricingService.priceFor(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(v)))
                .thenReturn(sale);

        assertThat(service.variantView(v).price()).isEqualByComparingTo("2.70");
    }

    /* ============================ historial de visitas ============================ */

    /**
     * El precio guardado con la visita solo vale si está en la MONEDA ACTIVA.
     *
     * <p>Guardar el importe que vio la persona ahorra cincuenta conversiones por página, pero quien
     * cambia de divisa —o quien abrió fichas antes de cambiarla— se encontraba el historial con unos
     * precios en dólares y otros en euros, uno al lado del otro en la misma rejilla.
     */
    @Test
    @DisplayName("el historial no reutiliza el precio guardado en otra moneda")
    void theHistoryDoesNotReuseThePriceStoredInAnotherCurrency() {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setStatus(ProductStatus.ACTIVE);
        org.mockito.Mockito.when(productRepository.findAllById(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(p));
        ProductViewHistoryService.ViewedProduct enEuros = new ProductViewHistoryService.ViewedProduct(p.getId(),
                new java.math.BigDecimal("3.08"), "EUR", "3,08 €");

        CurrencyHolder.set("USD");
        try {
            service.history(List.of(enEuros), 0, 24, "es");
        } finally {
            CurrencyHolder.clear();
        }

        // Precio a null = se vuelve a calcular en la moneda de hoy, en vez de pintar los euros de ayer.
        org.mockito.Mockito.verify(productMapper).toSummary(org.mockito.ArgumentMatchers.eq(p),
                org.mockito.ArgumentMatchers.eq("es"), org.mockito.ArgumentMatchers.isNull());
        org.mockito.Mockito.verify(pricingService, org.mockito.Mockito.never()).alreadySeenPrice(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("en la misma moneda sí se reutiliza, que es lo que hace rápida la página")
    void inTheSameCurrencyItIsReused() {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setStatus(ProductStatus.ACTIVE);
        org.mockito.Mockito.when(productRepository.findAllById(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(p));
        ProductViewHistoryService.ViewedProduct inDollars = new ProductViewHistoryService.ViewedProduct(p.getId(),
                new java.math.BigDecimal("7.78"), "usd", "$7.78");

        CurrencyHolder.set("USD");
        try {
            service.history(List.of(inDollars), 0, 24, "es");
        } finally {
            CurrencyHolder.clear();
        }

        org.mockito.Mockito.verify(pricingService).alreadySeenPrice(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("usd"), org.mockito.ArgumentMatchers.eq("$7.78"));
    }

    /**
     * Todos los listados de producto comparten el mismo bucket de caché y el mismo precio detrás, así que
     * todos tienen que componer su clave con el MISMO generador. Componerla a mano en SpEL es lo que dejó
     * fuera el canal y el rol en dos de ellos: `productsByCategory` y `productsBySupplier` los sirven a la
     * vez el escaparate (margen 150%) y /api/v1/partner/catalog (margen 75%), de modo que compartían
     * entrada y un comprador podía llevarse el precio de integración —y al revés—. Sin el rol, además, un
     * admin dejaba cacheada la página CON el coste de proveedor para el siguiente anónimo.
     *
     * <p>Se comprueba la anotación y no el resultado a propósito: la clave la compone Spring por proxy, y
     * lo que hay que impedir es justamente que alguien vuelva a escribirla a mano.
     */
    @Test
    @DisplayName("ningún listado de producto compone su clave de caché a mano")
    void noProductListingBuildsItsCacheKeyByHand() {
        for (Method method : CatalogStorefrontReadService.class.getDeclaredMethods()) {
            Cacheable annotation = method.getAnnotation(Cacheable.class);
            if (annotation == null || !List.of(annotation.value()).contains(CacheNames.CACHE_PRODUCT_LIST)) {
                continue;
            }
            assertThat(annotation.key())
                    .as("%s escribe su clave en SpEL; debe delegar en el generador canónico", method.getName())
                    .isEmpty();
            assertThat(annotation.keyGenerator()).as("%s no usa el generador canónico de clave", method.getName())
                    .isEqualTo("currencyAwareKeyGenerator");
        }
    }
}
