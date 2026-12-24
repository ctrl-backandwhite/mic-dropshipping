package com.nx036.dropshipping.storefront.api.mapper;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.StockCountryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryBreadcrumb;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SupplierView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.VariantView;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.catalog.application.service.ProductCountries;
import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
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
import com.nx036.dropshipping.common.application.service.Texts;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CustomsDeclarationGroupRepository;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.storefront.application.service.ProductViewHistoryService;
import com.nx036.dropshipping.storefront.infrastructure.integration.search.ProductSearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.JpaSort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_CATEGORIES_FLAT;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_CATEGORY_TREE;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_LIST;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_STOCK_COUNTRIES;

/**
 * Shared storefront catalog read-projection helper. Holds the category/supplier/
 * variant view logic and the SQL-backed product listing so that both
 * {@code StorefrontCatalogController} and {@code PartnerCatalogController} expose
 * identical shapes without one controller injecting the other (the partner→storefront
 * controller dependency is replaced by this shared collaborator + the CatalogUseCase).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CatalogStorefrontReadService {

    /** Identificadores del buscador por sentencia SQL. */
    private static final int IDS_BATCH = 1000;
    /** Filas por página del barrido del catálogo. */
    private static final int SWEEP_BATCH = 2000;
    /** Tope de seguridad del barrido: muy por encima del catálogo (11.936 en PRE, unas 500 en PRO). */
    private static final int MAX_SWEEP = 50_000;

    private final ProductRepository productRepository;
    /** Favoritos e historial pueden guardar productos de categorías que la app móvil no enseña. */
    private final AppHiddenCategories hiddenInAppOnes;
    private final CustomsDeclarationGroupRepository declarationGroupRepository;
    private final CategoryRepository categoryRepository;
    private final SupplierRepository supplierRepository;
    private final SupplierSearchService supplierSearchService;
    private final ProductVariantRepository variantRepository;
    private final ProductMapper productMapper;
    private final PricingService pricingService;
    private final PromotionService promotionService;
    private final ProductSearchService productSearchService;

    /* ============================ Categories ============================ */

    // Cacheado por idioma (Caffeine 5 min / Redis): el catálogo de categorías cambia poco y lo consultan
    // muchos usuarios a la vez. Spring+Caffeine coalescen los fallos de caché (solo 1 computa, el resto
    // espera), evitando estampida con 30K usuarios concurrentes. Se invalida al crear/editar/borrar.
    @Cacheable(value = CACHE_CATEGORIES_FLAT, key = "#lang")
    @Transactional(readOnly = true)
    public List<CategoryView> categoriesFlat(String lang) {
        Map<UUID, Long> counts = productCountByCategory();
        return categoryRepository.findByParentIsNullOrderByPositionAsc().stream()
                .map(c -> viewWithCount(c, lang, List.of(), counts)).toList();
    }

    @Cacheable(value = CACHE_CATEGORY_TREE, key = "#lang")
    @Transactional(readOnly = true)
    public List<CategoryView> categoriesTree(String lang) {
        // O(n): one query for all categories (+translations), one GROUP BY for counts, tree built in
        // memory. Avoids the per-node COUNT and the translations N+1 that made the cold build ~3s.
        List<CategoryEntity> all = categoryRepository.findAllWithTranslations();
        Map<UUID, Long> counts = productCountByCategory();
        Map<UUID, List<CategoryEntity>> byParent = new HashMap<>();
        List<CategoryEntity> roots = new ArrayList<>();
        for (CategoryEntity c : all) {
            if (c.getParent() == null) {
                roots.add(c);
            } else {
                byParent.computeIfAbsent(c.getParent().getId(), k -> new ArrayList<>()).add(c);
            }
        }
        roots.sort(Comparator.comparingInt(CategoryEntity::getPosition));
        return roots.stream().map(r -> treeView(r, lang, byParent, counts)).toList();
    }

    /** Builds a category view (with its descendants) from the in-memory parent→children index. */
    private CategoryView treeView(CategoryEntity c, String lang, Map<UUID, List<CategoryEntity>> byParent,
            Map<UUID, Long> counts) {
        List<CategoryEntity> kids = byParent.getOrDefault(c.getId(), List.of());
        List<CategoryView> children = kids.stream().sorted(Comparator.comparingInt(CategoryEntity::getPosition))
                .map(ch -> treeView(ch, lang, byParent, counts)).toList();
        return viewWithCount(c, lang, children, counts);
    }

    private CategoryView viewWithCount(CategoryEntity c, String lang, List<CategoryView> children,
            Map<UUID, Long> counts) {
        long count = counts.getOrDefault(c.getId(), 0L);
        return new CategoryView(c.getId(), c.getSlug(), translatedName(c, lang), c.getNameZh(),
                c.getParent() != null ? c.getParent().getId() : null, c.getPosition(), c.getIcon(), (int) count,
                children);
    }

    /** Product counts per category resolved in a single GROUP BY query. */
    private Map<UUID, Long> productCountByCategory() {
        Map<UUID, Long> map = new HashMap<>();
        for (Object[] row : categoryRepository.productCountByCategory()) {
            map.put((UUID) row[0], (Long) row[1]);
        }
        return map;
    }

    @Transactional(readOnly = true)
    public CategoryView categoryDetail(String idOrSlug, String lang) {
        return categoryView(resolveCategory(idOrSlug), lang, true);
    }

    @Transactional(readOnly = true)
    public List<CategoryView> categoryChildren(String idOrSlug, String lang) {
        UUID parentId = resolveCategory(idOrSlug).getId();
        return categoryRepository.findByParent_IdOrderByPositionAsc(parentId).stream()
                .map(c -> categoryView(c, lang, false)).toList();
    }

    @Transactional(readOnly = true)
    public List<CategoryBreadcrumb> categoryBreadcrumb(String idOrSlug, String lang) {
        List<CategoryBreadcrumb> out = new ArrayList<>();
        CategoryEntity c = resolveCategory(idOrSlug);
        while (c != null) {
            out.add(0, new CategoryBreadcrumb(c.getId(), c.getSlug(), translatedName(c, lang)));
            c = c.getParent();
        }
        return out;
    }

    // La clave la compone el generador canónico, NO se escribe aquí: a mano se quedaron fuera el canal y
    // el rol, y este método lo sirven a la vez el escaparate y /api/v1/partner/catalog —márgenes distintos
    // sobre el mismo bucket—, así que compartían entrada de caché y el precio cruzaba de un canal al otro.
    @Cacheable(value = CACHE_PRODUCT_LIST, keyGenerator = "currencyAwareKeyGenerator")
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> productsByCategory(String idOrSlug, int page, int size, String lang,
            String sort) {
        UUID categoryId = resolveCategory(idOrSlug).getId();
        return listing(page, size, lang, ProductListFilters.basic(null, categoryId, null, null, null), sort, null);
    }

    /* ============================ Suppliers ============================ */

    @Transactional(readOnly = true)
    public List<SupplierView> suppliers() {
        // Servido desde OpenSearch (índice `suppliers`, mantenido en sync por SupplierIndexer en cada
        // alta/edición/baja); el productCount va embebido en el documento. Si el índice está vacío o
        // OpenSearch no responde, cae a la BD (misma proyección) — igual que categorías/productos.
        Optional<List<IndexedSupplier>> indexed = supplierSearchService.listFromIndex(null);
        if (indexed.isPresent()) {
            return indexed
                    .get().stream().map(s -> new SupplierView(s.id(), s.externalId(), s.name(), s.nameZh(), s.country(),
                            s.city(), s.rating(), s.yearsActive(), s.verified(), s.trustPass(), s.productCount()))
                    .toList();
        }
        return supplierRepository.findAll().stream().sorted((a, b) -> a.getName().compareToIgnoreCase(b.getName()))
                .map(this::supplierView).toList();
    }

    @Transactional(readOnly = true)
    public SupplierView supplierDetail(UUID id) {
        return supplierView(supplierRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND)));
    }

    // Mismo motivo que en productsByCategory: la clave la compone el generador canónico.
    @Cacheable(value = CACHE_PRODUCT_LIST, keyGenerator = "currencyAwareKeyGenerator")
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> productsBySupplier(UUID id, int page, int size, String lang, String sort) {
        return listing(page, size, lang, ProductListFilters.basic(null, null, id, null, null), sort, null);
    }

    /* ============================ Variants ============================ */

    @Transactional(readOnly = true)
    public List<VariantView> variantsForProduct(UUID id) {
        return variantRepository.findByProductId(id).stream().filter(ProductVariantEntity::isActive)
                .map(this::variantView).toList();
    }

    @Transactional(readOnly = true)
    public VariantView variantById(UUID id) {
        return variantView(variantRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.VARIANT_NOT_FOUND)));
    }

    @Transactional(readOnly = true)
    public VariantView variantBySku(UUID productId, String sku) {
        return variantRepository.findByProductId(productId).stream()
                .filter(v -> sku.equalsIgnoreCase(v.getSku()) || sku.equalsIgnoreCase(v.getExternalId())).findFirst()
                .map(this::variantView).orElseThrow(() -> new NotFoundException(CatalogErrorCode.VARIANT_NOT_FOUND));
    }

    /* ============================ Países donde están los productos ============================ */

    /**
     * Países que tienen productos visibles, con su recuento, para el desplegable del filtro.
     *
     * <p>Cuenta lo MISMO que puede ver el listado (ACTIVE, imagen espejada, categorías visibles para quien
     * pregunta): un país con productos que luego no salen sería un filtro que devuelve cero. La clave lleva el
     * cliente (web o app) porque las categorías ocultas en la app cambian la cuenta; se vacía al editar.
     */
    @Cacheable(value = CACHE_STOCK_COUNTRIES, key = "T(com.nx036.dropshipping.common.application.service.RequestClient).clave()")
    @Transactional(readOnly = true)
    public List<StockCountryView> stockCountries() {
        List<StockCountryView> accounts = new ArrayList<>();
        for (Object[] fila : productRepository.countVisibleByStockCountry(ProductStatus.ACTIVE)) {
            accounts.add(new StockCountryView((String) fila[0], ((Number) fila[1]).longValue()));
        }
        return List.copyOf(accounts);
    }

    /* ============================ Products listing ============================ */

    // Read-only tx keeps the Hibernate session open while mapping each product to a summary,
    // so the lazy `translations`/`images` collections load (otherwise LazyInitializationException).
    // Cacheado por la combinación de filtros (TTL 60 s / Redis; invalidado al mutar productos). La clave
    // INCLUYE la moneda de display (keyGenerator) porque el precio mostrado depende de ella: sin eso, un
    // usuario en EUR vería el precio cacheado en la primera moneda solicitada (el margen/conversión "no se
    // reflejaría" por moneda).
    @Cacheable(value = CACHE_PRODUCT_LIST, keyGenerator = "currencyAwareKeyGenerator")
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> productListFull(int page, int size, String lang, ProductListFilters filters,
            String sort) {
        return listing(page, size, lang, filters, sort, null);
    }

    /**
     * El listado con el orden barajado por una semilla.
     *
     * <p>Va como sobrecarga y no como un parámetro más porque la semilla solo la usa el escaparate: las
     * sugerencias del carrito y el catálogo de partners quieren el orden estable de siempre.
     *
     * <p>Lleva su propio {@code @Cacheable} —no delega en el método de arriba— porque una llamada de una
     * clase a sí misma no pasa por el proxy de Spring y la anotación no se aplicaría. Es el mismo motivo
     * por el que el cuerpo real vive en {@code listing}.
     */
    @Cacheable(value = CACHE_PRODUCT_LIST, keyGenerator = "currencyAwareKeyGenerator")
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> productListFull(int page, int size, String lang, ProductListFilters filters,
            String sort, Integer seed) {
        return listing(page, size, lang, filters, sort, seed);
    }

    /**
     * El listado real. Va sin anotaciones a propósito: es el punto al que llaman los demás métodos de
     * esta misma clase. La autoinvocación NO pasa por el proxy de Spring, así que el {@code @Cacheable}
     * y el {@code @Transactional} del método invocado nunca se aplicaban; con el cuerpo aquí, esas
     * anotaciones quedan solo donde de verdad actúan: el método público por el que entra la petición.
     */
    private PageResponse<ProductSummaryView> listing(int page, int size, String lang, ProductListFilters filters,
            String sort, Integer seed) {
        String q = filters.q();
        UUID categoryId = filters.categoryId();
        UUID supplierId = filters.supplierId();
        BigDecimal minPrice = filters.minPrice();
        BigDecimal maxPrice = filters.maxPrice();
        String shipFrom = filters.shipFrom();
        Boolean withShippingSubsidy = filters.shippingSubsidy();
        Boolean selfPickup = filters.selfPickup();
        Boolean hasVideo = filters.hasVideo();
        Integer minRating = filters.minRating();
        Integer inventoryMin = filters.inventoryMin();
        String certification = filters.certification();
        Boolean verified = filters.verified();
        String stockCountry = ProductCountries.filter(filters.stockCountry());

        int safeSize = Math.min(size, 100);
        // Acotar `page`: un offset gigante (page*size) desbordaba y caía en un 500 genérico. Con un techo
        // razonable devolvemos una página vacía en vez de reventar (el catálogo real nunca llega ahí).
        int safePage = Math.max(0, Math.min(page, 100_000));
        Sort sortSpec = sortFor(sort, seed);
        Pageable pageable = PageRequest.of(safePage, safeSize, sortSpec);

        String needle = (q == null || q.isBlank()) ? null : Texts.escapeLikeWildcards(q.trim().toLowerCase());
        // Al buscador va el texto SIN los escapes de LIKE: él no usa LIKE, y `t_shirt` le llegaba como
        // `t\_shirt`, que no casa con nada.
        String searchText = needle == null ? null : q.trim().toLowerCase();
        String shipCc = shipFrom == null ? null : shipFrom.toUpperCase();
        BigDecimal minRatingBd = minRating == null ? null : BigDecimal.valueOf(minRating);
        boolean certFilter = certification != null && !certification.isBlank();
        boolean priceFilter = minPrice != null || maxPrice != null;
        // Filtro de verificación manual (solo lo envía el admin desde /admin/browse). Se aplica en memoria.
        boolean verifiedFilter = verified != null;
        // «Ver los productos» de una promoción: lista solo los alcanzados por ella (por categoría o por
        // producto; una promoción global no filtra). Se resuelve una vez y se aplica en el mismo barrido
        // en memoria que el resto de filtros de la capa de aplicación.
        java.util.function.Predicate<ProductEntity> promoFilter = promotionService.reachFilter(filters.promotionId())
                .orElse(null);

        // Texto libre: el idioma activo acota el fuzzy a UN idioma (buscando "botas" en español, el fuzzy
        // contra los 8 idiomas casaba "botao" en portugués) y `ranked` ordena por relevancia — el término
        // en el título primero — solo cuando el usuario no ha pedido otro orden explícito.
        final String langCode = (lang == null || lang.isBlank()) ? "es" : lang.toLowerCase();
        final boolean ranked = needle != null && (sort == null || sort.isBlank() || "best_match".equals(sort));
        // `wide` = mirar también dentro de las descripciones largas. Se deja para el segundo intento: una
        // falda cuya descripción dice "combina con botas" no es un resultado de "botas", pero sí es mejor
        // que devolver la página vacía cuando NADA casa por título/atributo/variante.
        BiFunction<Boolean, Pageable, Page<ProductEntity>> search = (wide, pg) -> productRepository.searchStorefront(
                ProductStatus.ACTIVE, needle, categoryId, supplierId, null, null, shipCc, withShippingSubsidy,
                selfPickup, hasVideo, minRatingBd, inventoryMin, verifiedFilter ? verified : null, stockCountry,
                langCode, wide, ranked, pg);

        // Los filtros que NO se pueden delegar: promoción, certificación, verificado y precio. Este último
        // porque el número que ve el usuario (displayPrice) sale de la variante representativa → coste en
        // USD → margen (reglas) → conversión a la moneda activa (X-Currency), mientras que el SQL solo
        // conoce base_price en CNY: filtrar ahí daría rangos sin sentido para EUR/USD/etc.
        String certUp = certFilter ? certification.toUpperCase() : null;
        // `verified` YA NO va aquí: lo resuelve el SQL. Filtrarlo en memoria obligaba a pasar por el
        // camino del `scan` de 5.000 filas, que con un catálogo mayor deja fuera al resto — el filtro
        // devolvía 0 resultados sin que nada fallara.
        // El precio de TODOS los candidatos solo hace falta para filtrar u ordenar por precio. En el resto
        // de los casos se calcula al pintar la página: es lo que permite recorrer el catálogo entero (y
        // todos los aciertos del buscador) sin que el listado tarde lo que tarda tarificar miles de fichas.
        boolean orderByPrice = "price_asc".equals(sort) || "price_desc".equals(sort);
        InMemoryFilters postFilters = new InMemoryFilters(promoFilter, certUp, false, null, minPrice, maxPrice,
                priceFilter || orderByPrice);
        Boolean verifiedOnly = verifiedFilter ? verified : null;

        // TEXTO LIBRE → OpenSearch, que es el motor principal de la búsqueda: entiende la morfología de los
        // 8 idiomas (plurales, acentos, chino) y devuelve los productos ORDENADOS POR RELEVANCIA. Aquí solo
        // llegan identificadores; la visibilidad, los filtros y el precio los sigue resolviendo la BD.
        // «Ver los que no suman arancel»: el grupo se resuelve a los productos de su TERNA y se entra por el
        // mismo camino que los resultados del buscador. Nulo = sin filtro; vacío = el grupo no existe o no
        // tiene productos, y entonces la respuesta es una página vacía, nunca el catálogo entero.
        List<UUID> ofGroup = lineIdsOf(filters.dutyLines());
        if (ofGroup != null && ofGroup.isEmpty()) {
            return PageResponse.from(new PageImpl<>(List.of(), pageable, 0));
        }

        if (needle != null) {
            Optional<List<UUID>> relevant = productSearchService.searchRelevantIds(searchText, langCode);
            if (relevant.isPresent()) {
                PageResponse<ProductSummaryView> foundOnes = fromRelevantIds(withinGroup(relevant.get(), ofGroup),
                        categoryId, supplierId, shipCc, withShippingSubsidy, selfPickup, hasVideo, minRatingBd,
                        inventoryMin, verifiedOnly, stockCountry, sort, lang, postFilters, safePage, safeSize,
                        pageable);
                // Si los filtros han vaciado la pasada estricta se prueba la amplia, igual que hace el SQL con
                // el resultado YA filtrado. Sin esto, texto + categoría salía vacío con el buscador y con
                // resultados sin él.
                if (foundOnes.totalElements() == 0) {
                    Optional<List<UUID>> widened = productSearchService.searchWideIds(searchText, langCode);
                    if (widened.isPresent() && !widened.get().equals(relevant.get())) {
                        foundOnes = fromRelevantIds(withinGroup(widened.get(), ofGroup), categoryId, supplierId, shipCc,
                                withShippingSubsidy, selfPickup, hasVideo, minRatingBd, inventoryMin, verifiedOnly,
                                stockCountry, sort, lang, postFilters, safePage, safeSize, pageable);
                    }
                }
                return foundOnes;
            }
            // Si el buscador no ha podido responder (caído, índice aún sin construir) se sigue por SQL: la
            // búsqueda se degrada, pero el catálogo NUNCA deja de funcionar.
            log.debug("Búsqueda '{}' resuelta por SQL — OpenSearch no disponible", needle);
        }

        // Con filtro de grupo manda el grupo. Si además había texto y el buscador estaba caído, el texto se
        // pierde: enseñar productos de FUERA del grupo sería prometer «no suma arancel» de mercancía que sí
        // lo suma, y esa diferencia la pondría el comercio al despachar. Devolver de más dentro del grupo es
        // ruido; devolver de fuera es una promesa falsa.
        if (ofGroup != null) {
            if (needle != null) {
                log.debug("Filtro por grupo con texto '{}' sin buscador: se ignora el texto", needle);
            }
            return fromRelevantIds(ofGroup, categoryId, supplierId, shipCc, withShippingSubsidy, selfPickup, hasVideo,
                    minRatingBd, inventoryMin, verifiedOnly, stockCountry, sort, lang, postFilters, safePage, safeSize,
                    pageable);
        }

        // ORDENAR POR PRECIO también entra por aquí, aunque no haya filtro (22-oct-2026). El SQL solo
        // sabe ordenar por `basePrice`, que es el coste del proveedor en CNY, y entre el coste y el
        // precio que se pinta median el margen interno, el recargo y las bolsas de subvención — por
        // producto. «Precio más bajo» devolvía una página que no estaba ordenada por el precio de sus
        // propias tarjetas.
        //
        // El barrido recorre el catálogo ENTERO (13-dic-2026; antes, las 5.000 primeras filas) y se
        // reordena por el precio que se pinta. Ordenar o filtrar por un número que la base no conoce
        // obliga a tarificar todo lo que casa; sin precio de por medio, solo se tarifica la página.
        if (priceFilter || certFilter || promoFilter != null || orderByPrice) {
            List<ProductEntity> sweep = barre(search, false, sortSpec);
            if (needle != null && sweep.isEmpty()) {
                sweep = barre(search, true, sortSpec);
            }
            return paginate(byDisplayPrice(priceAndFilter(sweep, postFilters), sort), safePage, safeSize, pageable,
                    lang);
        }

        Page<ProductEntity> raw = search.apply(false, pageable);
        if (needle != null && raw.getTotalElements() == 0) {
            raw = search.apply(true, pageable);
        }
        List<ProductSummaryView> slice = raw.getContent().stream().map(p -> productMapper.toSummary(p, lang)).toList();
        return PageResponse.from(new PageImpl<>(slice, pageable, raw.getTotalElements()));
    }

    /**
     * Los productos que comparten terna con ALGUNO de esos grupos, o {@code null} si no hay filtro.
     *
     * <p>Se filtra por la <b>terna</b> (partida, material y uso) y no por una columna en el producto: es la
     * terna la que hace que dos productos se declaren con la misma descripción y la aduana los cuente como
     * una sola línea. Guardar el grupo en cada producto obligaría a reescribir miles de filas cada vez que
     * se aprueba o se retira una descripción.
     *
     * <p>Son varias líneas porque un carrito tiene tantas como ternas distintas lleve: la unión de todas
     * es «lo que no me suma arancel». Se conserva el orden y se quitan los repetidos —un producto puede
     * aparecer una sola vez aunque encaje por dos vías.
     *
     * <p>Cada línea lleva su ORIGEN, porque la terna que separa una línea de declaración de otra es
     * clasificación + descripción + origen. Sin él, el filtro devolvía productos del mismo grupo pero de
     * otro país, que abren línea nueva y suman los 3 EUR igualmente.
     */
    private List<UUID> lineIdsOf(List<ProductListFilters.DutyLine> dutyLines) {
        // Nulo = sin filtro. Lista VACÍA = filtro que no casa con nada, que es lo que corresponde cuando
        // se pide «los de mi carrito» y en el carrito no hay ni un grupo aprobado: entonces cualquier
        // producto abre línea nueva. Devolver el catálogo entero sería justo la promesa contraria.
        if (dutyLines == null) {
            return null;
        }
        Set<UUID> seenOnes = new LinkedHashSet<>();
        for (ProductListFilters.DutyLine line : dutyLines) {
            declarationGroupRepository.findById(line.groupId())
                    .ifPresent(g -> seenOnes.addAll(productRepository.idsForCustomsTriple(ProductStatus.ACTIVE,
                            g.getHs6(), g.getMaterial(), g.getUsageCode(), line.originCountry())));
        }
        return List.copyOf(seenOnes);
    }

    /**
     * Materializa en productos del escaparate los identificadores que ha devuelto el buscador, conservando
     * su orden de relevancia salvo que el usuario haya pedido otro criterio (precio, novedad, ventas…).
     *
     * <p>Todo el pipeline va en memoria a partir de aquí. La lista llega con TODOS los aciertos del
     * buscador (hasta {@link ProductSearchService#MAX_IDS}), y el precio solo se calcula para todos cuando
     * hay que filtrar u ordenar por él.
     */
    @SuppressWarnings("java:S107")
    private PageResponse<ProductSummaryView> fromRelevantIds(List<UUID> ids, UUID categoryId, UUID supplierId,
            String shipCc, Boolean withShippingSubsidy, Boolean selfPickup, Boolean hasVideo, BigDecimal minRatingBd,
            Integer inventoryMin, Boolean verifiedOnly, String stockCountry, String sort, String lang,
            InMemoryFilters postFilters, int safePage, int safeSize, Pageable pageable) {
        if (ids.isEmpty()) {
            return PageResponse.from(new PageImpl<>(List.of(), pageable, 0));
        }
        // Por TANDAS: el buscador ya no se corta en 1000 y una sentencia con miles de parámetros acaba
        // chocando con el límite de Postgres (32.767) y con la caché de planes.
        List<ProductEntity> found = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += IDS_BATCH) {
            found.addAll(productRepository.searchStorefrontByIds(ProductStatus.ACTIVE,
                    ids.subList(from, Math.min(from + IDS_BATCH, ids.size())), categoryId, supplierId, shipCc,
                    withShippingSubsidy, selfPickup, hasVideo, minRatingBd, inventoryMin, verifiedOnly, stockCountry));
        }
        List<ProductEntity> ordered = orderBy(found, ids, sort);
        return paginate(byDisplayPrice(priceAndFilter(ordered, postFilters), sort), safePage, safeSize, pageable, lang);
    }

    /** Los aciertos del buscador que están en el grupo de arancel pedido; todos si no se pidió grupo. */
    private static List<UUID> withinGroup(List<UUID> ids, List<UUID> ofGroup) {
        return ofGroup == null ? ids : ids.stream().filter(ofGroup::contains).toList();
    }

    /**
     * El catálogo ENTERO que casa con el SQL, por tandas y en el orden pedido.
     *
     * <p>Antes era una sola página de 5.000 filas: con 11.936 referencias en PRE, lo que cumplía el filtro
     * de precio, certificación o promoción más allá de esa fila no aparecía nunca, y con una semilla esas
     * 5.000 cambiaban en cada recarga. El tope que queda es de seguridad, muy por encima del catálogo.
     */
    private static List<ProductEntity> barre(BiFunction<Boolean, Pageable, Page<ProductEntity>> search, boolean widened,
            Sort order) {
        List<ProductEntity> allOnes = new ArrayList<>();
        for (int currentPage = 0; currentPage * SWEEP_BATCH < MAX_SWEEP; currentPage++) {
            Page<ProductEntity> batchRun = search.apply(widened, PageRequest.of(currentPage, SWEEP_BATCH, order));
            allOnes.addAll(batchRun.getContent());
            if (batchRun.isLast() || batchRun.getContent().isEmpty()) {
                break;
            }
        }
        return allOnes;
    }

    /**
     * Ordena por el precio que el usuario VE, no por el coste en CNY.
     *
     * <p>Pedir "precio más bajo" y recibir 5,53 → 7,87 → 6,50 es lo que pasa al ordenar por {@code
     * basePrice}: entre el coste y el precio mostrado median el margen (que varía por producto — reglas de
     * canal, ajuste por MOQ) y la conversión a la divisa activa, así que el orden del coste no es el orden
     * del precio. Aquí ya están los precios calculados, de modo que se ordena por el número real de la
     * ficha.
     *
     * <p>Aplica a la búsqueda Y al listado. Decía «solo aplica a la búsqueda: el listado por SQL sigue
     * ordenando en base de datos», y eso era el defecto: hasta el 22-oct-2026 el listado ordenaba por
     * el coste y las tarjetas enseñaban otro orden.
     */
    private static List<PricedProduct> byDisplayPrice(List<PricedProduct> priced, String sort) {
        if (!"price_asc".equals(sort) && !"price_desc".equals(sort)) {
            return priced;
        }
        Comparator<PricedProduct> byPrice = Comparator.comparing(
                (PricedProduct t) -> t.price() == null ? null : t.price().displayAmount(),
                Comparator.nullsLast(Comparator.naturalOrder()));
        return priced.stream().sorted("price_desc".equals(sort) ? byPrice.reversed() : byPrice).toList();
    }

    /**
     * Orden final de una búsqueda. Por defecto manda la RELEVANCIA (la posición que le dio el buscador);
     * si el usuario ha elegido otro criterio en el desplegable, ese gana — buscar y pedir "precio más
     * bajo" tiene que ordenar por precio, no por relevancia.
     */
    private static List<ProductEntity> orderBy(List<ProductEntity> found, List<UUID> relevanceOrder, String sort) {
        Comparator<ProductEntity> explicit = switch (sort == null ? "" : sort) {
            case "price_asc" -> Comparator.comparing(ProductEntity::getBasePrice, nullsLast());
            case "price_desc" -> Comparator.comparing(ProductEntity::getBasePrice, nullsLast()).reversed();
            case "newest" -> Comparator.comparing(ProductEntity::getCreatedAt, nullsLast()).reversed();
            case "sales", "lists" -> Comparator.comparing(ProductEntity::getMonthlySales, nullsLast()).reversed();
            case "rating" -> Comparator.comparing(ProductEntity::getRating, nullsLast()).reversed();
            case "inventory" -> Comparator.comparing(ProductEntity::getInventoryCount, nullsLast()).reversed();
            default -> null;
        };
        if (explicit != null) {
            return found.stream().sorted(explicit).toList();
        }
        Map<UUID, Integer> rank = new HashMap<>();
        for (int i = 0; i < relevanceOrder.size(); i++) {
            rank.put(relevanceOrder.get(i), i);
        }
        return found.stream().sorted(Comparator.comparingInt(p -> rank.getOrDefault(p.getId(), Integer.MAX_VALUE)))
                .toList();
    }

    /** Comparador natural que deja los nulos al final — hay productos sin precio, sin nota o sin ventas. */
    private static <T extends Comparable<T>> Comparator<T> nullsLast() {
        return Comparator.nullsLast(Comparator.naturalOrder());
    }

    /** Filtros que solo se pueden resolver con el producto ya mapeado (precio en divisa) o en memoria. */
    private record InMemoryFilters(java.util.function.Predicate<ProductEntity> promo, String certification,
            boolean verifiedFilter, Boolean verified, BigDecimal minPrice, BigDecimal maxPrice, boolean needsPrice) {
    }

    /** Un producto con su precio ya resuelto, para no volver a calcularlo al pintar la pagina. */
    private record PricedProduct(ProductEntity entity, PricedAmount price) {
    }

    /**
     * Aplica los filtros que no sabe resolver el SQL y deja cada superviviente CON SU PRECIO.
     *
     * <p>NO construye la vista. Esa es la diferencia que importa: antes este metodo mapeaba a
     * {@code ProductSummaryView} los 5.000 del barrido para quedarse con los 36 de la pagina, y
     * construir un resumen toca TRES colecciones perezosas por producto —imagenes, variantes y
     * traducciones—. Medido en preproduccion el 22-oct-2026 con 11.963 referencias:
     *
     * <ul>
     *   <li>sin filtro (sin barrido): <b>0,57 s</b></li>
     *   <li>con {@code certification} que no casa nada —mismo barrido de 5.000, cero resumenes
     *       porque el filtro va ANTES del mapeo—: <b>0,69 s</b></li>
     *   <li>con {@code maxPrice} —mismo barrido, 5.000 resumenes porque el filtro iba DESPUES—:
     *       <b>9,5 s</b>, y hasta 27 s en frio</li>
     * </ul>
     *
     * <p>Los tres numeros juntos dicen donde estaba el coste: no en traer las 5.000 filas, que vale
     * medio segundo, sino en hidratarlas enteras para tirar el 99 %. El precio SI hay que calcularlo
     * para poder filtrar, pero es aritmetica sobre columnas que ya estan en el producto.
     */
    private List<PricedProduct> priceAndFilter(List<ProductEntity> entities, InMemoryFilters f) {
        return entities.stream().filter(p -> f.promo() == null || f.promo().test(p))
                .filter(p -> f.certification() == null || (p.getCertifications() != null && p.getCertifications()
                        .stream().anyMatch(c -> c != null && c.toUpperCase().contains(f.certification()))))
                .filter(p -> !f.verifiedFilter() || f.verified().equals(Boolean.TRUE.equals(p.getVerified())))
                .map(p -> new PricedProduct(p, f.needsPrice() ? pricingService.priceFor(p) : null))
                // Sin precio se pasa NULO, no se revienta: `withinPrice` ya sabe que un producto sin
                // precio queda fuera cuando hay filtro, y dentro cuando no lo hay.
                .filter(t -> withinPrice(t.price() == null ? null : t.price().displayAmount(), f.minPrice(),
                        f.maxPrice()))
                .toList();
    }

    /**
     * Pagina los productos ya tarificados y construye la vista SOLO de los que caben en la pagina.
     *
     * <p>El resumen se construye con el precio YA RESUELTO —la sobrecarga de tres argumentos de
     * {@code toSummary} existe justo para esto— asi que no se tarifica dos veces.
     */
    private PageResponse<ProductSummaryView> paginate(List<PricedProduct> all, int safePage, int safeSize,
            Pageable pageable, String lang) {
        int total = all.size();
        // (long) para que un ?page enorme no desborde el int: el índice salía negativo y el subList
        // respondía 500 en vez de una página vacía.
        int from = (int) Math.min((long) safePage * safeSize, total);
        int to = Math.min(from + safeSize, total);
        // Sin precio resuelto (no hacía falta para filtrar ni ordenar) se tarifica aquí, solo la página.
        List<ProductSummaryView> currentPage = all.subList(from, to).stream()
                .map(t -> t.price() == null
                        ? productMapper.toSummary(t.entity(), lang)
                        : productMapper.toSummary(t.entity(), lang, t.price()))
                .toList();
        return PageResponse.from(new PageImpl<>(currentPage, pageable, total));
    }

    /**
     * Lista los productos FAVORITOS (por sus IDs, en el orden dado = del más reciente al más antiguo) con el
     * mismo pipeline de precios/formateo que el catálogo. Los inactivos se omiten. Pagina en memoria.
     */
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> favorites(List<UUID> productIds, int page, int size, String lang) {
        int safe = Math.min(size, 100);
        Pageable pageable = PageRequest.of(page, safe);
        if (productIds == null || productIds.isEmpty()) {
            return PageResponse.from(new PageImpl<>(List.of(), pageable, 0));
        }
        Map<UUID, ProductEntity> byId = productRepository.findAllById(productIds).stream()
                .filter(p -> p.getStatus() == ProductStatus.ACTIVE && !hiddenInAppOnes.masked(p))
                .collect(Collectors.toMap(ProductEntity::getId, p -> p, (a, b) -> a));
        List<ProductSummaryView> all = productIds.stream().map(byId::get).filter(Objects::nonNull)
                .map(p -> productMapper.toSummary(p, lang)).toList();
        // (long) para que un ?page enorme no desborde el int y deje un índice negativo que revienta
        // el subList con un 500.
        int from = (int) Math.min((long) page * safe, all.size());
        int to = Math.min(from + safe, all.size());
        return PageResponse.from(new PageImpl<>(all.subList(from, to), pageable, all.size()));
    }

    /**
     * El historial de visitas, con el precio que vio la persona en cada ficha.
     *
     * <p>Es igual que {@link #favorites}, salvo en el precio: aquí NO se recalcula. El importe se resolvió
     * cuando se abrió la ficha y se guardó con la visita, así que pintar cincuenta fichas deja de suponer
     * cincuenta conversiones de divisa con su margen, su IVA, su envío, sus dos bolsas de subvención y su
     * recargo. Las visitas anteriores a que se empezara a guardar el precio caen al cálculo de siempre.
     *
     * <p>El precio guardado es el de aquel momento, no el de hoy: sirve para reconocer lo que se estuvo
     * mirando. Lo que se cobra se vuelve a calcular en la cesta, como en cualquier otra vía de compra.
     */
    // @Transactional por el mismo motivo que en `favorites`: construir el resumen toca las traducciones,
    // que son LAZY, y sin sesión abierta el endpoint entero devuelve un 500. Sin esto, las cinco pruebas
    // de ProductHistoryFlowIT fallaban con LazyInitializationException.
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> history(List<ProductViewHistoryService.ViewedProduct> sheets, int page,
            int size, String lang) {
        int safe = Math.min(size, 100);
        Pageable pageable = PageRequest.of(page, safe);
        if (sheets == null || sheets.isEmpty()) {
            return PageResponse.from(new PageImpl<>(List.of(), pageable, 0));
        }
        List<UUID> ids = sheets.stream().map(ProductViewHistoryService.ViewedProduct::productId).toList();
        Map<UUID, ProductEntity> byId = productRepository.findAllById(ids).stream()
                .filter(p -> p.getStatus() == ProductStatus.ACTIVE && !hiddenInAppOnes.masked(p))
                .collect(Collectors.toMap(ProductEntity::getId, p -> p, (a, b) -> a));
        List<ProductSummaryView> all = sheets.stream().filter(sheet -> byId.containsKey(sheet.productId()))
                .map(sheet -> productMapper.toSummary(byId.get(sheet.productId()), lang,
                        usableStoredPrice(sheet)
                                ? pricingService.alreadySeenPrice(sheet.price(), sheet.currency(), sheet.formatted())
                                : null))
                .toList();
        int from = (int) Math.min((long) page * safe, all.size());
        int to = Math.min(from + safe, all.size());
        return PageResponse.from(new PageImpl<>(all.subList(from, to), pageable, all.size()));
    }

    /**
     * ¿Sirve el precio que se guardó con la visita?
     *
     * <p>Solo si está en la MONEDA ACTIVA. Guardar el importe que vio la persona ahorra cincuenta
     * conversiones por página, pero quien cambia de divisa —o quien abrió fichas antes de cambiarla—
     * se encontraba el historial con unos precios en dólares y otros en euros, uno al lado del otro en
     * la misma rejilla. Cuando la moneda guardada no es la de hoy se devuelve `null` y esa ficha, solo
     * esa, se vuelve a calcular: en el caso normal —todas en la misma moneda— no se paga nada.
     */
    private boolean usableStoredPrice(ProductViewHistoryService.ViewedProduct sheet) {
        return sheet.formatted() != null && sheet.currency() != null
                && sheet.currency().equalsIgnoreCase(CurrencyHolder.get());
    }

    /** El precio ya viene en la moneda del usuario (displayPrice); rango inclusivo, excluye nulos si hay filtro. */
    private boolean withinPrice(BigDecimal price, BigDecimal min, BigDecimal max) {
        if (min == null && max == null) {
            return true;
        }
        if (price == null) {
            return false;
        }
        return (min == null || price.compareTo(min) >= 0) && (max == null || price.compareTo(max) <= 0);
    }

    // @Transactional imprescindible: sin la transacción aquí, el mapeo a summary (que carga translations
    // LAZY) falla con LazyInitializationException "no session" (p.ej. GET /catalog/products/newest daba
    // 500). Con esta anotación la sesión sigue abierta mientras se construye la página.
    //
    // Versión con los filtros sueltos de {@link #productListFull}, que es la que los agrupa en
    // ProductListFilters. Sobrevive porque la usan llamadores (controlador del escaparate y sus tests)
    // que se migrarán aparte; de ahí que se silencie S107 en vez de partir la firma por la mitad.
    @SuppressWarnings("java:S107")
    @Cacheable(value = CACHE_PRODUCT_LIST, keyGenerator = "currencyAwareKeyGenerator")
    @Transactional(readOnly = true)
    public PageResponse<ProductSummaryView> productList(int page, int size, String lang, String q, UUID categoryId,
            UUID supplierId, BigDecimal minPrice, BigDecimal maxPrice, String sort) {
        return listing(page, size, lang, ProductListFilters.basic(q, categoryId, supplierId, minPrice, maxPrice), sort,
                null);
    }

    /* ============================ helpers ============================ */

    public CategoryEntity resolveCategory(String idOrSlug) {
        try {
            UUID uuid = UUID.fromString(idOrSlug);
            return categoryRepository.findById(uuid)
                    .orElseThrow(() -> new NotFoundException(CatalogErrorCode.CATEGORY_NOT_FOUND));
        } catch (IllegalArgumentException notUuid) {
            return categoryRepository.findBySlug(idOrSlug)
                    .orElseThrow(() -> new NotFoundException(CatalogErrorCode.CATEGORY_NOT_FOUND));
        }
    }

    public CategoryView categoryView(CategoryEntity c, String lang, boolean withChildren) {
        List<CategoryView> children = withChildren
                ? categoryRepository.findByParent_IdOrderByPositionAsc(c.getId()).stream()
                        .map(child -> categoryView(child, lang, true)).toList()
                : List.of();
        // Indexed COUNT (idx product.category_id) instead of loading the whole product table per category.
        long count = productRepository.countByCategoryId(c.getId());
        return new CategoryView(c.getId(), c.getSlug(), translatedName(c, lang), c.getNameZh(),
                c.getParent() != null ? c.getParent().getId() : null, c.getPosition(), c.getIcon(), (int) count,
                children);
    }

    public SupplierView supplierView(SupplierEntity s) {
        // Indexed COUNT (idx product.supplier_id) instead of scanning the whole product table.
        long count = productRepository.countBySupplierId(s.getId());
        return new SupplierView(s.getId(), s.getExternalId(), s.getName(), s.getNameZh(), s.getCountry(), s.getCity(),
                s.getRating(), s.getYearsActive(), s.isVerified(), s.isTrustPass(), count);
    }

    public VariantView variantView(ProductVariantEntity v) {
        String img = v.getImageCdnUrl() != null ? v.getImageCdnUrl() : v.getImageSourceUrl();
        // Precio de VENTA, nunca v.getPrice(): esa columna es el coste CNY del proveedor, y servirla
        // aquí regalaba el margen a cualquier usuario logueado (y a los partners).
        BigDecimal retail = pricingService.priceFor(v.getProduct(), v).displayAmount();
        return new VariantView(v.getId(), v.getSku(), v.getExternalId(), v.getTitle(), retail, v.getStock(), img,
                v.getOptions() != null ? v.getOptions() : Map.of(), v.isActive());
    }

    public ProductSummaryView summaryFor(ProductEntity p, String lang) {
        return productMapper.toSummary(p, lang);
    }

    public Sort sortFor(String sort) {
        return sortFor(sort, null);
    }

    /**
     * La misma ordenación, con el DESEMPATE barajado por una semilla.
     *
     * <p>El azar entra en el desempate y no en el criterio, y eso es deliberado: «precio ascendente» sigue
     * ordenando por precio. Lo que cambia es a quién le toca ir primero entre los que empatan, que en este
     * catálogo es casi todo el mundo —5.181 de 5.485 productos tienen {@code trendScore = 0}—. Por eso el
     * escaparate enseñaba SIEMPRE los mismos: no los elegía la relevancia, los elegía el id.
     *
     * @param semilla cualquier entero; {@code null} mantiene el orden fijo por id
     */
    public Sort sortFor(String sort, Integer seed) {
        Sort criterion = switch (sort == null ? "best_match" : sort) {
            /*
             * «Variado»: no hay criterio, manda la baraja.
             *
             * Existe porque con cualquier otro orden el azar solo puede romper EMPATES, y el orden por
             * defecto del escaparate era «más recientes», donde cada producto tiene su propia fecha y no
             * empata con nadie: la baraja no cambiaba absolutamente nada y el catálogo seguía enseñando
             * siempre lo mismo. Sin semilla se cae al desempate por id, que es estable.
             */
            case "random" -> Sort.unsorted();
            case "price_asc" -> Sort.by(Sort.Direction.ASC, "basePrice");
            case "price_desc" -> Sort.by(Sort.Direction.DESC, "basePrice");
            case "newest" -> Sort.by(Sort.Direction.DESC, "createdAt");
            case "sales", "lists" -> Sort.by(Sort.Direction.DESC, "monthlySales");
            case "rating" -> Sort.by(Sort.Direction.DESC, "rating");
            case "inventory" -> Sort.by(Sort.Direction.DESC, "inventoryCount");
            default -> Sort.by(Sort.Direction.DESC, "trendScore");
        };
        return criterion.and(tieBreak(seed));
    }

    /** Cuántas barajas distintas existen. Acotarlas es lo que deja la caché del listado utilizable. */
    private static final int SHUFFLES = 32;

    /**
     * El desempate, fijo o barajado.
     *
     * <p>La semilla llega del navegador, así que sería una vía de inyección si se concatenara tal cual en
     * la consulta. NO se valida con una expresión regular sobre texto: se recibe ya como {@code int} y se
     * reduce con {@code floorMod}, de modo que lo que se interpola solo puede ser un número entre 0 y 31.
     * La garantía es del tipo, no de la vigilancia.
     *
     * <p>Se acota a {@value #BARAJAS} barajas a propósito. Con una semilla libre, cada visita generaría su
     * propio orden y la caché del listado —que va por clave de argumentos— no acertaría nunca; con 32 hay
     * variedad de sobra al refrescar y la caché se multiplica por un factor conocido.
     */
    private static Sort tieBreak(Integer seed) {
        if (seed == null) {
            return DESEMPATE;
        }
        int shuffle = Math.floorMod(seed, SHUFFLES);
        // El alias `p` es el de TODAS las consultas del escaparate que reciben este Sort; Spring Data no
        // cualifica las expresiones marcadas como «unsafe», así que hay que escribirlo aquí.
        return JpaSort.unsafe(Sort.Direction.ASC, "function('md5', concat(cast(p.id as string), '" + shuffle + "'))");
    }

    /**
     * Desempate final de TODA ordenación paginada. No es un adorno: sin él, la paginación del catálogo
     * está rota.
     *
     * <p>Los siete criterios de arriba ordenan por campos donde el catálogo empata en masa —5.181 de 5.485
     * productos tienen {@code trendScore = 0}, y otro tanto pasa con las ventas mensuales o el inventario—.
     * Cuando miles de filas empatan y no hay más criterio, PostgreSQL las devuelve en el orden que le
     * resulte más barato, y ese orden NO es estable entre consultas: basta un UPDATE en cualquier producto
     * para que cambie. Medido sobre el catálogo real: la misma página (LIMIT 12 OFFSET 2400) pedida dos
     * veces con un solo UPDATE en medio devolvió 12 productos DISTINTOS, cero coincidencias.
     *
     * <p>El efecto que ve el comprador es que, al bajar por el catálogo, unos productos le salen repetidos
     * y otros no le salen NUNCA — quedan inalcanzables por más que siga bajando.
     */
    private static final Sort DESEMPATE = Sort.by(Sort.Direction.ASC, "id");

    /**
     * Nombre de la categoría en el idioma pedido, con el chino como respaldo.
     *
     * <p>El idioma se comprueba aquí: hoy no llega nulo porque el parámetro de la petición tiene valor
     * por defecto, pero eso es una casualidad de una capa que este método no controla.
     */
    public static String translatedName(CategoryEntity c, String lang) {
        if (lang == null || c.getTranslations() == null) {
            return c.getNameZh();
        }
        return c.getTranslations().stream().filter(t -> lang.equalsIgnoreCase(t.getLanguage()))
                .map(CategoryTranslationEntity::getName).findFirst().orElse(c.getNameZh());
    }
}
