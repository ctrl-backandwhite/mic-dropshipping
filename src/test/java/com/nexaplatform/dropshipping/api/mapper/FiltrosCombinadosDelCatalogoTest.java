package com.nexaplatform.dropshipping.api.mapper;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.integration.search.ProductSearchService;
import com.nexaplatform.dropshipping.infrastructure.integration.search.SupplierSearchService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.ProductMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CustomsDeclarationGroupRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductVariantRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierRepository;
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
class FiltrosCombinadosDelCatalogoTest {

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
    void montaje() {
        when(promotionService.reachFilter(any())).thenReturn(Optional.empty());
        when(pricingService.priceFor(any(ProductEntity.class))).thenReturn(precio(BigDecimal.ONE));
        when(productMapper.toSummary(any(), anyString(), any())).thenAnswer(inv -> resumen(inv.getArgument(0)));
        when(productMapper.toSummary(any(), anyString())).thenAnswer(inv -> resumen(inv.getArgument(0)));
    }

    @Test
    void con_texto_el_filtro_de_verificado_llega_a_la_consulta() {
        // Lo que se veía en PRE: «Zapatos» + «Verificado: No» devolvía zapatos verificados, porque la
        // consulta por identificadores del buscador no recibía el filtro.
        ProductEntity zapato = producto();
        when(productSearchService.searchRelevantIds("zapatos", "es")).thenReturn(Optional.of(List.of(zapato.getId())));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(zapato));

        service.productListFull(0, 24, "es", filtros("zapatos", null, false), null);

        verify(productRepository).searchStorefrontByIds(eq(ProductStatus.ACTIVE), anyList(), any(), any(), any(), any(),
                any(), any(), any(), any(), eq(false), isNull());
    }

    @Test
    void con_miles_de_aciertos_se_consultan_por_tandas_y_el_total_es_el_real() {
        // El buscador devolvía como mucho 1000 identificadores y la pantalla decía «/ 1000» aunque hubiera
        // más. Ahora devuelve todos, y la base de datos se consulta por tandas para no mandar miles de
        // parámetros en una sola sentencia.
        List<ProductEntity> zapatos = IntStream.range(0, 2500).mapToObj(i -> producto()).toList();
        List<UUID> ids = zapatos.stream().map(ProductEntity::getId).toList();
        when(productSearchService.searchRelevantIds("zapatos", "es")).thenReturn(Optional.of(ids));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenAnswer(inv -> {
                    List<UUID> tanda = inv.getArgument(1);
                    return zapatos.stream().filter(p -> tanda.contains(p.getId())).toList();
                });

        PageResponse<ProductSummaryView> pagina = service.productListFull(0, 24, "es", filtros("zapatos", null, null),
                null);

        assertThat(pagina.totalElements()).isEqualTo(2500);
        verify(productRepository, times(3)).searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), isNull());
    }

    @Test
    void sin_filtro_ni_orden_por_precio_solo_se_tarifica_la_pagina() {
        // Quitar el tope de 1000 solo es viable si no se calcula el precio de miles de productos que no se
        // van a enseñar: sin filtro ni orden por precio, el precio se resuelve al pintar la página.
        List<ProductEntity> zapatos = IntStream.range(0, 300).mapToObj(i -> producto()).toList();
        when(productSearchService.searchRelevantIds("zapatos", "es"))
                .thenReturn(Optional.of(zapatos.stream().map(ProductEntity::getId).toList()));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(zapatos);

        service.productListFull(0, 24, "es", filtros("zapatos", null, null), null);

        verify(pricingService, never()).priceFor(any(ProductEntity.class));
        verify(productMapper, times(24)).toSummary(any(), anyString());
    }

    @Test
    void sin_texto_el_filtro_de_precio_recorre_el_catalogo_entero_y_no_solo_5000() {
        // El barrido traía una sola página de 5.000 filas: lo que cumplía el filtro más allá de esa fila no
        // aparecía nunca. Con 6.500 productos baratos tienen que salir los 6.500.
        List<ProductEntity> catalogo = new ArrayList<>(IntStream.range(0, 6500).mapToObj(i -> producto()).toList());
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenAnswer(inv -> {
                    Pageable pg = inv.getArgument(17);
                    int desde = (int) Math.min(pg.getOffset(), catalogo.size());
                    int hasta = Math.min(desde + pg.getPageSize(), catalogo.size());
                    return new PageImpl<>(catalogo.subList(desde, hasta), pg, catalogo.size());
                });

        PageResponse<ProductSummaryView> pagina = service.productListFull(0, 24, "es", new ProductListFilters(null,
                null, null, null, new BigDecimal("10"), null, null, null, null, null, null, null, null, null, null),
                null);

        assertThat(pagina.totalElements()).isEqualTo(6500);
    }

    @Test
    void si_los_filtros_vacian_la_pasada_estricta_se_reintenta_en_amplio() {
        // La base de datos reintenta en amplio cuando el resultado YA FILTRADO sale vacío; el buscador solo
        // lo hacía si la pasada estricta no traía nada. Texto + categoría salía vacío con el buscador y no
        // sin él.
        UUID categoria = UUID.randomUUID();
        ProductEntity deOtraCategoria = producto();
        ProductEntity deLaCategoria = producto();
        when(productSearchService.searchRelevantIds("zapatos", "es"))
                .thenReturn(Optional.of(List.of(deOtraCategoria.getId())));
        when(productSearchService.searchWideIds("zapatos", "es"))
                .thenReturn(Optional.of(List.of(deLaCategoria.getId())));
        when(productRepository.searchStorefrontByIds(any(), anyList(), eq(categoria), any(), any(), any(), any(), any(),
                any(), any(), any(), any())).thenAnswer(inv -> {
                    List<UUID> tanda = inv.getArgument(1);
                    return tanda.contains(deLaCategoria.getId()) ? List.of(deLaCategoria) : List.of();
                });

        PageResponse<ProductSummaryView> pagina = service.productListFull(0, 24, "es",
                ProductListFilters.basic("zapatos", categoria, null, null, null), null);

        assertThat(pagina.totalElements()).isEqualTo(1);
        assertThat(pagina.items().get(0).id()).isEqualTo(deLaCategoria.getId());
    }

    @Test
    void el_texto_llega_al_buscador_sin_los_escapes_de_like() {
        // `t_shirt` se escapaba para el LIKE del SQL (`t\_shirt`) antes de mandarlo al buscador, que no usa LIKE.
        when(productSearchService.searchRelevantIds(anyString(), anyString())).thenReturn(Optional.of(List.of()));

        service.productListFull(0, 24, "es", filtros("t_shirt", null, null), null);

        verify(productSearchService).searchRelevantIds("t_shirt", "es");
    }

    @Test
    void el_pais_llega_a_la_consulta_por_ids_del_buscador() {
        // Texto + país: OpenSearch decide qué casa y la BD aplica el país. Si el país no llegase aquí,
        // «zapatillas» + España devolvería zapatillas de cualquier país.
        ProductEntity zapato = producto();
        when(productSearchService.searchRelevantIds("zapatos", "es")).thenReturn(Optional.of(List.of(zapato.getId())));
        when(productRepository.searchStorefrontByIds(any(), anyList(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any())).thenReturn(List.of(zapato));

        service.productListFull(0, 24, "es", filtros("zapatos", null, null).withStockCountry("es"), null);

        verify(productRepository).searchStorefrontByIds(eq(ProductStatus.ACTIVE), anyList(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), eq("ES"));
    }

    @Test
    void el_pais_llega_a_la_consulta_del_listado_y_al_barrido_por_precio() {
        // Sin texto, el país entra por `searchStorefront`; con un rango de precio el listado pasa por el barrido en
        // memoria, que llama a la MISMA consulta: el país tiene que viajar también por ahí.
        when(productRepository.searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), anyString(), anyBoolean(), anyBoolean(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<ProductEntity>(List.of(), inv.getArgument(17), 0));
        ProductListFilters conPrecio = new ProductListFilters(null, null, null, null, new BigDecimal("10"), null, null,
                null, null, null, null, null, null, null, null);

        service.productListFull(0, 24, "es", ProductListFilters.none().withStockCountry("CN"), null);
        service.productListFull(0, 24, "es", conPrecio.withStockCountry("CN"), null);

        verify(productRepository, times(2)).searchStorefront(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), eq("CN"), anyString(), anyBoolean(), anyBoolean(),
                any(Pageable.class));
    }

    @Test
    void sin_pais_la_consulta_recibe_nulo_y_el_listado_es_el_de_siempre() {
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
    void el_recuento_de_paises_se_pide_solo_de_productos_activos_y_se_entrega_tipado() {
        // El recuento tiene que ser sobre lo que el listado puede enseñar: la consulta ya exige imagen espejada y
        // categorías visibles; aquí se fija que se pide ACTIVE y que las filas se traducen a {code, count}.
        when(productRepository.countVisibleByStockCountry(ProductStatus.ACTIVE))
                .thenReturn(List.<Object[]>of(new Object[]{"CN", 7L}, new Object[]{"ES", 2L}));

        var paises = service.stockCountries();

        assertThat(paises).extracting("code", "count").containsExactly(org.assertj.core.groups.Tuple.tuple("CN", 7L),
                org.assertj.core.groups.Tuple.tuple("ES", 2L));
    }

    private static ProductListFilters filtros(String q, UUID categoria, Boolean verificado) {
        return new ProductListFilters(q, categoria, null, null, null, null, null, null, null, null, null, null,
                verificado, null, null);
    }

    private static ProductEntity producto() {
        ProductEntity p = ProductEntity.builder().slug("p").titleZh("p").status(ProductStatus.ACTIVE)
                .basePrice(BigDecimal.ONE).build();
        p.setId(UUID.randomUUID());
        return p;
    }

    private static PricingService.PricedAmount precio(BigDecimal displayAmount) {
        return new PricingService.PricedAmount(null, null, displayAmount, "EUR", "€", null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static ProductSummaryView resumen(ProductEntity p) {
        return new ProductSummaryView(p.getId(), p.getSlug(), p.getSlug(), null, null, "CNY", null, 0, 0, null,
                "ACTIVE", null, BigDecimal.ONE, "EUR", "€", null, null, null, false);
    }
}
