package com.nx036.dropshipping.storefront.api.controller;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.LivePromotionView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductDetailView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.SaleTaxView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.StockCountryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.AttributeKeyView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.AttributeView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteItemIn;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteLineOut;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteOut;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryBreadcrumb;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.HistoryPoint;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.HomeSection;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.HomeSectionsResponse;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ImageSearchRequest;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ImageSearchResult;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ImportUrlRequest;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ImportUrlResponse;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.MarginEstimate;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ShippingQuoteItem;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ShippingQuoteRequest;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ShippingRateView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.ShippingZoneView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SpecificationView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SuggestionView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SupplierView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.VariantView;
import com.nx036.dropshipping.catalog.api.dto.out.CatalogImageDtoOut;
import com.nx036.dropshipping.catalog.api.dto.out.CatalogPriceTierDtoOut;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.catalog.application.service.ProductCountries;
import com.nx036.dropshipping.catalog.application.service.ProductDetailQueryService;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductAttributeRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductHistoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductSpecificationRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductTagRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.common.infrastructure.security.SecurityUtils;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.SaleTaxService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.ShippingRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.ShippingRateRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.ShippingZoneRepository;
import com.nx036.dropshipping.storefront.api.StorefrontCatalogApi;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import com.nx036.dropshipping.storefront.application.port.CartMath;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService;
import com.nx036.dropshipping.storefront.application.service.GuestShowcase;
import com.nx036.dropshipping.storefront.application.service.PromotionShowcaseService;
import com.nx036.dropshipping.storefront.application.service.WelcomeExamplesService;
import com.nx036.dropshipping.storefront.domain.enums.StorefrontErrorCode;
import com.nx036.dropshipping.storefront.domain.enums.StorefrontMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_ATTRIBUTE_KEYS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_HOME_SECTIONS;

/**
 * Public catalog API. Mirrors what an integrator needs to list, search and inspect every
 * piece of a 1688-style product — categories, products, variants, specs, attributes, tags
 * and shipping coverage — without ever touching admin endpoints.
 *
 * <p>Priced product reads (summary/detail/bestsellers) come from the shared
 * {@link CatalogUseCase}; the category/supplier/variant view projections and the
 * SQL-backed listing come from the shared {@link CatalogStorefrontReadService}
 * (also used by the partner controller). The endpoints that stay here are the
 * storefront-only read shapes (specs, attributes, tags, shipping quote, suggest,
 * home sections, import-url, image-search, history, margin estimate).
 */
@RestController
@RequestMapping("/api/catalog")
@RequiredArgsConstructor
public class StorefrontCatalogController implements StorefrontCatalogApi {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String NEWEST = "newest";
    /** Primera página del invitado en novedades, categoría y etiqueta: la rejilla de la web pide 24. */
    private static final int GUEST_LIMIT = 24;
    /** El prerender y los más vendidos piden de 100 en 100. */
    private static final int GUEST_BEST_SELLERS_LIMIT = 100;
    private static final int GUEST_IMAGE_SEARCH_LIMIT = 12;
    private static final int SUGGESTIONS_LIMIT = 20;
    /** Un código de país de dos letras; lo demás en `stockCountry` no puede casar con nada. */
    private static final java.util.regex.Pattern TWO_LETTER_COUNTRY = java.util.regex.Pattern.compile("^[A-Z]{2}$");

    private final CatalogUseCase catalogUseCase;
    private final CatalogDutyBadgeService dutyBadges;
    private final CustomsValuationService customsValuation;
    private final CatalogStorefrontReadService storefrontRead;
    /** Qué categorías no enseña la app móvil (Google Play). Ver {@link AppHiddenCategories}. */
    private final AppHiddenCategories hiddenInAppOnes;
    private final ProductDetailQueryService productDetailQuery;
    private final ProductRepository productRepository;
    private final ProductSpecificationRepository specRepository;
    private final ProductAttributeRepository attributeRepository;
    private final ProductTagRepository tagRepository;
    private final ShippingZoneRepository zoneRepository;
    private final ShippingRateRepository rateRepository;
    private final ProductHistoryRepository historyRepository;
    private final ProductMapper productMapper;
    // DROP-669/678: estimación de rentabilidad con datos reales (tramo aplicable + margen configurado).
    private final PricingService pricingService;
    private final PromotionShowcaseService promotionShowcase;
    private final MarginService marginService;
    private final CurrencyRateService currencyService;
    private final ProductPriceTierRepository priceTierRepository;
    private final WelcomeExamplesService welcomeExamples;
    private final SaleTaxService saleTaxes;
    private final GuestShowcase showcase;
    private final CartMath cartMath;
    /** La cuenta del pedido: el carrito cotiza con la MISMA aritmética con la que se cobra. */
    /** Comisión de plataforma (%). DROP-680: por defecto 0 — no se inventa una comisión. */
    @Value("${nexadrop.platform.commission-pct:0}")
    private BigDecimal platformCommissionPct;

    /* =========================== VIEW RECORDS =========================== */

    /* =========================== CATEGORIES (shared read) =========================== */

    @Override
    public List<CategoryView> categoriesFlat(String lang) {
        return withoutHiddenCategories(storefrontRead.categoriesFlat(lang));
    }

    @Override
    public List<CategoryView> categoriesTree(String lang) {
        return withoutHiddenCategories(storefrontRead.categoriesTree(lang));
    }

    @Override
    public CategoryView categoryDetail(String idOrSlug, String lang) {
        CategoryView view = storefrontRead.categoryDetail(idOrSlug, lang);
        hiddenInAppOnes.requireVisible(view.id());
        return withVisibleChildren(view);
    }

    @Override
    public List<CategoryView> categoryChildren(String idOrSlug, String lang) {
        return withoutHiddenCategories(storefrontRead.categoryChildren(idOrSlug, lang));
    }

    @Override
    public List<CategoryBreadcrumb> categoryBreadcrumb(String idOrSlug, String lang) {
        List<CategoryBreadcrumb> breadcrumbs = storefrontRead.categoryBreadcrumb(idOrSlug, lang);
        breadcrumbs.forEach(m -> hiddenInAppOnes.requireVisible(m.id()));
        return breadcrumbs;
    }

    @Override
    public PageResponse<ProductSummaryView> productsByCategory(String idOrSlug, int page, int size, String lang,
            String sort) {
        if (hiddenInAppOnes.isActiveEntry()) {
            hiddenInAppOnes.requireVisible(storefrontRead.resolveCategory(idOrSlug).getId());
        }
        PageRequest currentPage = showcase.page(page, size, GUEST_LIMIT);
        return storefrontRead.productsByCategory(idOrSlug, currentPage.getPageNumber(), currentPage.getPageSize(), lang,
                sort);
    }

    /**
     * Quita del árbol (o de la lista) las categorías que la app no enseña, con sus descendientes. Se hace AQUÍ,
     * fuera de la caché del servicio de lectura, para que su entrada —por idioma— sirva igual a la web y a la
     * app: lo que cambia es lo que se le entrega a cada una.
     */
    private List<CategoryView> withoutHiddenCategories(List<CategoryView> views) {
        if (!hiddenInAppOnes.isActiveEntry() || views == null) {
            return views;
        }
        return views.stream().filter(v -> !hiddenInAppOnes.hidden(v.id())).map(this::withVisibleChildren).toList();
    }

    private CategoryView withVisibleChildren(CategoryView view) {
        if (!hiddenInAppOnes.isActiveEntry() || view.children() == null || view.children().isEmpty()) {
            return view;
        }
        return new CategoryView(view.id(), view.slug(), view.name(), view.nameZh(), view.parentId(), view.position(),
                view.icon(), view.directProductCount(), withoutHiddenCategories(view.children()));
    }

    /* =========================== SUPPLIERS (shared read) =========================== */

    @Override
    public List<SupplierView> suppliers() {
        // Con quién se trabaja no es público. Vacía y no un error: el filtro por proveedor se esconde solo.
        return SecurityUtils.isAdmin() ? storefrontRead.suppliers() : List.of();
    }

    @Override
    public SupplierView supplierDetail(UUID id) {
        requireAdmin();
        return storefrontRead.supplierDetail(id);
    }

    @Override
    public PageResponse<ProductSummaryView> productsBySupplier(UUID id, int page, int size, String lang, String sort) {
        requireAdmin();
        return storefrontRead.productsBySupplier(id, page, size, lang, sort);
    }

    /* =========================== PRODUCTS =========================== */

    @Override
    @SuppressWarnings("java:S107")
    public PageResponse<ProductSummaryView> list(int page, int size, String lang, String q, UUID categoryId,
            UUID supplierId, BigDecimal minPrice, BigDecimal maxPrice, String shipFrom, Boolean shippingSubsidy,
            Boolean selfPickup, Boolean hasVideo, Integer minRating, Integer inventoryMin, String certification,
            String sort, Boolean verified, UUID promotionId, UUID dutyGroupId, Boolean dutyGroupsFromCart,
            List<UUID> cartProductIds, Integer seed, String stockCountry) {
        // El filtro de verificación es SOLO para admin: si el que consulta no es admin, se ignora.
        Boolean verifiedFilter = SecurityUtils.isAdmin() ? verified : null;
        // El país se normaliza AQUÍ, antes de construir el filtro: la clave de la caché del listado incluye el
        // filtro tal cual, y «es» y «ES» no pueden ser dos entradas. Lo que no es un código de dos letras no casa
        // con ningún producto: se contesta una página vacía sin tocar la BD ni la caché (y sin dar un 400 que
        // rompería un enlace compartido).
        String country = ProductCountries.filter(stockCountry);
        if (country != null && !TWO_LETTER_COUNTRY.matcher(country).matches()) {
            return new PageResponse<>(List.of(), Math.max(page, 0), size, 0, 0);
        }
        PageResponse<ProductSummaryView> currentPage = storefrontRead.productListFull(page, size, lang,
                new ProductListFilters(q, categoryId, supplierId, minPrice, maxPrice, shipFrom, shippingSubsidy,
                        selfPickup, hasVideo, minRating, inventoryMin, certification, verifiedFilter, promotionId,
                        filterGroups(dutyGroupId, dutyGroupsFromCart, cartProductIds), country),
                sort, seed);
        return withDuty(currentPage, cartProductIds);
    }

    @Override
    public List<StockCountryView> stockCountries() {
        // El recuento ya respeta las categorías ocultas en la app (lo decide la consulta y la caché lleva
        // el cliente en la clave), igual que el listado.
        return storefrontRead.stockCountries();
    }

    /**
     * Por qué grupos de declaración se filtra: por el de un producto concreto, o por los del carrito entero.
     *
     * <p>El carrito tiene tantas líneas de declaración como ternas distintas lleve. Con tres productos de
     * tres grupos se pagan tres derechos, y «lo que no suma arancel» es lo que encaje en <b>cualquiera</b>
     * de los tres: filtrar por uno solo deja fuera dos tercios del catálogo que tampoco costaría nada.
     *
     * <p>Manda el producto cuando se ha elegido uno —es una petición explícita del comprador sobre ESE
     * artículo, y funciona con el carrito vacío—; el carrito es el respaldo.
     *
     * <p>Cada línea lleva su ORIGEN cuando viene del carrito: lo que separa una línea de declaración de
     * otra es clasificación + descripción + <b>origen</b>, así que sin él el filtro devolvía productos del
     * mismo grupo pero de otro país, que suman los 3 EUR igualmente.
     *
     * @return {@code null} si no hay filtro; lista vacía si se pidió el del carrito y en él no hay ni un
     *         grupo aprobado, porque entonces cualquier producto abre línea nueva y no encaja ninguno
     */
    private List<ProductListFilters.DutyLine> filterGroups(UUID dutyGroupId, Boolean dutyGroupsFromCart,
            List<UUID> cartProductIds) {
        // Donde no se cobra derecho por artículo no hay nada que agrupar, así que el filtro se ignora: el
        // régimen de 3 EUR es de los 27 de la Unión y en el resto del mundo esta pantalla no habla de
        // aranceles. Sin esto, cambiar de país con el filtro puesto —o abrir un enlace compartido desde
        // fuera de la UE— dejaba el catálogo recortado por una promesa que allí no significa nada.
        if (customsValuation.perArticleFeeUsdCents(PricingCountryHolder.get()) <= 0) {
            return null;
        }
        if (dutyGroupId != null) {
            // Desde una tarjeta con el carrito vacío no hay con qué comparar el origen, así que se dejan
            // todos los del grupo: es «los de la misma familia», no una promesa sobre un carrito.
            return List.of(new ProductListFilters.DutyLine(dutyGroupId, null));
        }
        if (!Boolean.TRUE.equals(dutyGroupsFromCart)) {
            return null;
        }
        return dutyBadges.linesOf(cartProductIds).stream()
                .map(l -> new ProductListFilters.DutyLine(l.groupId(), l.originCountry())).toList();
    }

    /**
     * Añade a cada producto cuánto sube el arancel del carrito por llevárselo.
     *
     * <p>Va <b>fuera</b> del listado y no dentro, aunque dentro sería más cómodo: {@code productListFull}
     * está cacheado y su clave incluye los argumentos del método, así que meter el carrito ahí crearía una
     * entrada de caché por cada combinación de carrito —que no tiene fin— y echaría del hueco a las páginas
     * que de verdad se repiten. El arancel se calcula aparte, con la página ya resuelta.
     */
    private PageResponse<ProductSummaryView> withDuty(PageResponse<ProductSummaryView> currentPage,
            List<UUID> cartProductIds) {
        if (currentPage == null || currentPage.items() == null || currentPage.items().isEmpty()) {
            return currentPage;
        }
        Map<UUID, CatalogDutyBadgeService.DutyBadge> badges = dutyBadges.badgesFor(cartProductIds,
                currentPage.items().stream().map(ProductSummaryView::id).toList(), PricingCountryHolder.get());
        if (badges.isEmpty()) {
            return currentPage;
        }
        List<ProductSummaryView> withDuty = currentPage.items().stream().map(v -> {
            CatalogDutyBadgeService.DutyBadge badge = badges.get(v.id());
            return badge == null
                    ? v
                    : v.withDuty(badge.extraDutyCents(), badge.extraDutyFormatted(), badge.dutyGroupId(),
                            badge.dutyCovered());
        }).toList();
        return new PageResponse<>(withDuty, currentPage.page(), currentPage.size(), currentPage.totalElements(),
                currentPage.totalPages());
    }

    @Override
    public ProductDetailView detailBySlug(String slug, String lang, List<UUID> cartProductIds) {
        return forAsker(withDuty(catalogUseCase.getProductBySlug(slug, lang), cartProductIds));
    }

    @Override
    public ProductDetailView detailById(UUID id, String lang, List<UUID> cartProductIds) {
        return forAsker(withDuty(catalogUseCase.getProductById(id, lang), cartProductIds));
    }

    /**
     * Quita de la ficha lo que solo le incumbe a quien administra, salvo que quien pregunta lo sea.
     *
     * <p>Esta es la MISMA ficha que pinta el panel de administración dentro de la propia página de
     * producto —el bloque de origen, el desglose en yuanes—, y por eso los datos internos viajan en
     * ella. Lo que faltaba era la puerta: sin sesión de administración, la respuesta llevaba igualmente
     * el enlace a la oferta de origen en 1688, su identificador y el proveedor. Medido contra
     * producción el 8-sep-2026: seis de seis fichas. La interfaz los ocultaba; el JSON no.
     *
     * <p>Va AQUÍ, en el controlador, y no dentro del caso de uso: la ficha se sirve cacheada y la caché
     * no puede depender de quién pregunta —una entrada guardada para el administrador se le serviría al
     * siguiente visitante—. Se decora fuera, igual que el arancel, y por el mismo motivo.
     */
    private ProductDetailView forAsker(ProductDetailView sheet) {
        if (sheet != null) {
            // La ficha de un producto de una categoría que la app no enseña NO existe para la app: 404. Va ANTES
            // que lo del administrador porque la regla es del cliente, no del rol. Y fuera de la caché de la ficha,
            // que no sabe quién pregunta.
            hiddenInAppOnes.requireVisible(sheet.categoryId());
        }
        if (sheet == null || SecurityUtils.isAdmin()) {
            return sheet;
        }
        // Quien revisa las fotos SÍ ve el origen —lo necesita para cotejar la galería contra la oferta
        // del proveedor— y NO ve los importes. Es un recorte intermedio, no «medio administrador»: el
        // desglose en yuanes, el coste y el margen se van igual que para cualquier visitante.
        if (SecurityUtils.isReviewer()) {
            return sheet.withoutInternalAmounts();
        }
        return sheet.withoutInternalData();
    }

    private VariantView forAsker(VariantView variant) {
        return variant == null || seesTheSource() ? variant : variant.withoutSource();
    }

    /** No existe para quien no administra: un 403 confirmaría que el proveedor está. */
    private static void requireAdmin() {
        if (!SecurityUtils.isAdmin()) {
            throw new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND);
        }
    }

    /** El origen lo ven quien administra y quien revisa las fotos, que las coteja con la oferta. */
    private static boolean seesTheSource() {
        return SecurityUtils.isAdmin() || SecurityUtils.isReviewer();
    }

    /**
     * La ficha promete lo mismo que el listado porque lo calcula el mismo servicio: si la tarjeta dijera
     * «sin arancel adicional» y la ficha otra cosa, una de las dos estaría mintiendo.
     */
    private ProductDetailView withDuty(ProductDetailView sheet, List<UUID> cartProductIds) {
        if (sheet == null) {
            return null;
        }
        CatalogDutyBadgeService.DutyBadge badge = dutyBadges
                .badgesFor(cartProductIds, List.of(sheet.id()), PricingCountryHolder.get()).get(sheet.id());
        return badge == null
                ? sheet
                : sheet.withDuty(badge.extraDutyCents(), badge.extraDutyFormatted(), badge.dutyGroupId(),
                        badge.dutyCovered());
    }

    @Override
    public ProductDetailView detailByExternal(String source, String externalId, String lang) {
        // La MISMA puerta que detailBySlug/detailById. Este endpoint es público y devolvía la ficha
        // cruda, filtrando proveedor, enlace a 1688, identificador y coste a cualquier anónimo: la
        // regresión de la fuga que cerró paraQuienPregunta el 8-sep-2026, reintroducida aquí. Sin
        // carrito que cotizar, el arancel va sin IDs.
        return forAsker(withDuty(catalogUseCase.getProductByExternal(source, externalId, lang), null));
    }

    @Override
    public PageResponse<ProductSummaryView> bestsellers(UUID categoryId, int page, int size, String lang) {
        Pageable pageable = showcase.page(page, size, GUEST_BEST_SELLERS_LIMIT);
        return PageResponse.from(catalogUseCase.listBestsellers(categoryId, pageable, lang));
    }

    @Override
    public PageResponse<ProductSummaryView> trending(UUID categoryId, int page, int size, String lang) {
        return bestsellers(categoryId, page, size, lang);
    }

    @Override
    public PageResponse<ProductSummaryView> newest(int page, int size, String lang) {
        PageRequest currentPage = showcase.page(page, size, GUEST_LIMIT);
        return storefrontRead.productList(currentPage.getPageNumber(), currentPage.getPageSize(), lang, null, null,
                null, null, null, NEWEST);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProductSummaryView> relatedProducts(UUID id, String lang, int limit) {
        return productDetailQuery.relatedProducts(id, limit).stream().filter(x -> !hiddenInAppOnes.masked(x))
                .map(x -> productMapper.toSummary(x, lang)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SpecificationView> specifications(UUID id, String lang) {
        return productDetailQuery.specifications(id, lang).stream()
                .map(s -> new SpecificationView(s.getSpecKey(), s.getSpecValue(), s.getPosition())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AttributeView> attributes(UUID id, String lang) {
        return productDetailQuery.attributes(id, lang).entrySet().stream()
                .map(e -> new AttributeView(e.getKey(), e.getValue())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> tags(UUID id) {
        return productDetailQuery.tags(id);
    }

    @Override
    public List<CatalogImageDtoOut> images(UUID id) {
        List<CatalogImageDtoOut> photos = catalogUseCase.listProductImages(id);
        if (seesTheSource()) {
            return photos;
        }
        return photos.stream().filter(f -> f.getCdnUrl() != null && !f.getCdnUrl().isBlank())
                .map(f -> CatalogImageDtoOut.builder().id(f.getId()).position(f.getPosition()).role(f.getRole())
                        .cdnUrl(f.getCdnUrl()).sourceUrl(f.getCdnUrl()).build())
                .toList();
    }

    @Override
    public List<CatalogPriceTierDtoOut> priceTiers(UUID id) {
        if (SecurityUtils.isAdmin()) {
            return catalogUseCase.listProductPriceTiers(id);
        }
        // Lo guardado en el tramo es el COSTE del proveedor en yuanes. Hasta el 10-dic-2026 se le entregaba a
        // cualquiera sin sesión; lo que se publica es lo que se cobra.
        ProductDetailView sheet = catalogUseCase.getProductById(id, "en");
        return sheet.priceTiers() == null
                ? List.of()
                : sheet.priceTiers().stream().map(t -> CatalogPriceTierDtoOut.builder().minQty(t.minQty())
                        .maxQty(t.maxQty()).unitPrice(t.unitPrice()).currency(t.currency()).build()).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SuggestionView> suggest(String q, String lang, int limit) {
        String needle = q == null ? "" : q.trim().toLowerCase();
        if (needle.isEmpty())
            return List.of();
        return productRepository.findVisibleByStatus(ProductStatus.ACTIVE, PageRequest.of(0, 200)).getContent().stream()
                .filter(p -> matchesNeedle(p, needle)).limit(Math.clamp(limit, 1, SUGGESTIONS_LIMIT))
                .map(p -> new SuggestionView("product", firstNonNull(translatedTitle(p, lang), p.getTitleZh()),
                        p.getSlug()))
                .toList();
    }

    /* =========================== VARIANTS (shared read) =========================== */

    @Override
    public List<VariantView> variantsForProduct(UUID id) {
        return storefrontRead.variantsForProduct(id).stream().map(this::forAsker).toList();
    }

    @Override
    public VariantView variantById(UUID id) {
        return forAsker(storefrontRead.variantById(id));
    }

    @Override
    public VariantView variantBySku(UUID productId, String sku) {
        return forAsker(storefrontRead.variantBySku(productId, sku));
    }

    @Override
    @Transactional(readOnly = true)
    public List<VariantView> variantMatch(UUID productId, Map<String, String> options) {
        // Storefront-only: option-tuple match — delegated row-by-row to the shared variant view.
        return storefrontRead.variantsForProduct(productId).stream()
                .filter(v -> options.entrySet().stream()
                        .allMatch(e -> e.getValue().equalsIgnoreCase(v.options().get(e.getKey()))))
                .map(this::forAsker).toList();
    }

    /* =========================== ATTRIBUTES (taxonomy) =========================== */

    @Override
    @Cacheable(CACHE_ATTRIBUTE_KEYS)
    @Transactional(readOnly = true)
    public List<AttributeKeyView> attributeKeys() {
        return attributeRepository.countByKey();
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> attributeValues(String key) {
        return attributeRepository.findDistinctValuesByKey(key);
    }

    /* =========================== TAGS =========================== */

    @Override
    @Transactional(readOnly = true)
    public List<String> allTags() {
        return tagRepository.findDistinctTags();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProductSummaryView> productsByTag(String tag, String lang, int limit) {
        PageRequest currentPage = showcase.page(0, limit, GUEST_LIMIT);
        return productRepository.findVisibleByTag(ProductStatus.ACTIVE, tag, currentPage).stream()
                .map(p -> productMapper.toSummary(p, lang)).toList();
    }

    /* =========================== SHIPPING =========================== */

    @Override
    @Transactional(readOnly = true)
    public List<ShippingZoneView> shippingZones(UUID supplierId) {
        return zoneRepository.findBySupplier_IdAndActiveTrueOrderByCountryCodeAsc(supplierId).stream()
                .map(z -> new ShippingZoneView(z.getCountryCode(), z.getRegion(), z.isActive())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShippingRateView> shippingRates(UUID supplierId, String country) {
        return rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(supplierId, country.toUpperCase()).stream()
                .map(r -> new ShippingRateView(r.getId(), r.getCountryCode(), r.getMethod(), r.getCarrier(),
                        r.getTransitDaysMin(), r.getTransitDaysMax(),
                        BigDecimal.valueOf(r.getBaseCents()).movePointLeft(2),
                        BigDecimal.valueOf(r.getPerKgCents()).movePointLeft(2), r.getMaxWeightGrams()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShippingQuoteItem> shippingQuote(ShippingQuoteRequest req) {
        ProductEntity p = productRepository.findById(req.productId())
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND));
        SupplierEntity s = p.getSupplier();
        if (s == null)
            throw new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND);
        int unitGrams = effectiveWeight(p);
        int totalGrams = unitGrams * Math.max(1, req.quantity());

        List<ShippingRateEntity> rates = rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(),
                req.country().toUpperCase());
        return rates.stream().filter(r -> r.getMaxWeightGrams() == null || totalGrams <= r.getMaxWeightGrams())
                .filter(r -> r.getMinWeightGrams() == null || totalGrams >= r.getMinWeightGrams()).map(r -> {
                    double kg = totalGrams / 1000.0;
                    long costCents = r.getBaseCents() + Math.round(r.getPerKgCents() * kg);
                    BigDecimal cost = BigDecimal.valueOf(costCents).movePointLeft(2);
                    return new ShippingQuoteItem(r.getMethod(), r.getCarrier(), r.getTransitDaysMin(),
                            r.getTransitDaysMax(), cost, "USD");
                }).sorted(Comparator.comparing(ShippingQuoteItem::cost)).toList();
    }

    /* =========================== CART QUOTE (precio actual = el que se cobra) =========================== */

    /**
     * Cotiza el carrito con el precio ACTUAL de cada producto (margen + tasa del día) en la moneda activa
     * — EXACTAMENTE lo que se factura y se cobra. El carrito del cliente "congela" el precio al añadir,
     * así que el checkout debe re-cotizar aquí para que lo mostrado coincida con lo cobrado (evita "veo X
     * y me cobran Y" cuando el precio cambió tras añadir al carrito).
     *
     * <p>El subtotal es la suma de los importes de LÍNEA, cada uno redondeado una sola vez. Sumar
     * unitarios redondeados es lo que hacía que el carrito anunciara —y la pasarela liquidara— hasta un
     * 1,45 % de más.
     */
    /** Tope de líneas de la cotización: una cesta real nunca se acerca; por encima es abuso. */
    private static final int MAX_QUOTE_ITEMS = 200;

    @PostMapping("/cart-quote")
    @Transactional(readOnly = true)
    public CartQuoteOut cartQuote(@RequestBody List<CartQuoteItemIn> items) {
        // Endpoint PÚBLICO y sin tope: cada línea cuesta una tarificación con lecturas a la base, así
        // que una lista enorme en un solo cuerpo es un vector de DoS barato. Se corta antes de empezar.
        // El cuerpo HTTP lo acota nginx; esto acota el TRABAJO, que es lo que de verdad duele.
        if (items != null && items.size() > MAX_QUOTE_ITEMS) {
            throw new ArgumentException(StorefrontErrorCode.QUOTE_TOO_MANY_ITEMS);
        }
        String displayCode = pricingService.displayCurrencyCode();
        List<CartQuoteLineOut> lines = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        int totalWeight = 0;
        boolean someWeightMissing = false;
        // Unidades de cada producto en TODA la cesta, para resolver el tramo por cantidad. Se cuenta por
        // producto y no por línea, igual que el pedido mínimo: el lote se compone mezclando variantes y
        // el proveedor solo mira cuántas unidades van en total.
        Map<UUID, Integer> unitsPerProduct = new HashMap<>();
        for (CartQuoteItemIn it : items == null ? List.<CartQuoteItemIn>of() : items) {
            if (it != null && it.productId() != null) {
                unitsPerProduct.merge(it.productId(), Math.max(1, it.quantity()), Integer::sum);
            }
        }
        // Las escaleras de todos los productos de golpe: una consulta en vez de una por línea.
        Map<UUID, List<ProductPriceTierEntity>> ladders = unitsPerProduct.isEmpty()
                ? Map.of()
                : priceTierRepository.findByProductIdInOrderByMinQtyAsc(unitsPerProduct.keySet()).stream()
                        .collect(Collectors.groupingBy(x -> x.getProduct().getId()));
        for (CartQuoteItemIn it : items == null ? List.<CartQuoteItemIn>of() : items) {
            CartQuoteLineOut line = quoteLine(it, displayCode, unitsPerProduct, ladders);
            if (line != null) {
                lines.add(line);
                subtotal = subtotal.add(line.lineTotal());
                if (line.weightGrams() == null) {
                    someWeightMissing = true;
                } else {
                    totalWeight = Math.addExact(totalWeight,
                            Math.multiplyExact(line.weightGrams(), Math.max(1, it.quantity())));
                }
            }
        }
        return new CartQuoteOut(displayCode, pricingService.displayCurrencySymbol(), lines, subtotal,
                currencyService.formatDisplay(subtotal, displayCode), totalWeight, someWeightMissing);
    }

    /**
     * Peso NETO de lo que se lleva el cliente, en gramos: el de la variante y, si no lo declara, el de la
     * ficha. {@code null} cuando no hay ninguno de los dos.
     *
     * <p>Es el peso del artículo, no el que factura el transportista —ese incluye el embalaje y el
     * volumétrico— porque lo que el comprador quiere saber es cuánto pesa lo que compra. Y jamás el
     * respaldo de 500 g que usa el cálculo del flete: sirve para poder cotizar, no para enseñárselo a
     * nadie como si fuera un dato medido. Un cero cuenta como ausente: un artículo no pesa cero gramos.
     */
    private static Integer netWeightOf(ProductEntity p, ProductVariantEntity v) {
        if (v != null && v.getWeightGrams() != null && v.getWeightGrams() > 0) {
            return v.getWeightGrams();
        }
        return p.getWeightGrams() != null && p.getWeightGrams() > 0 ? p.getWeightGrams() : null;
    }

    /**
     * Línea cotizada al precio actual, o {@code null} si no es cotizable (línea vacía, producto que ya no
     * existe o sin precio). Esas líneas se descartan en silencio a propósito: el carrito guardado en el
     * navegador puede arrastrar productos retirados del catálogo y no debe tumbar la cotización entera.
     */
    private CartQuoteLineOut quoteLine(CartQuoteItemIn it, String displayCode, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        if (it == null || it.productId() == null) {
            return null;
        }
        ProductEntity p = productRepository.findById(it.productId()).orElse(null);
        if (p == null) {
            return null;
        }
        ProductVariantEntity v = it.variantId() == null
                ? null
                : p.getVariants().stream().filter(x -> it.variantId().equals(x.getId())).findFirst().orElse(null);
        // Con el tramo que corresponde a las unidades de este producto: la cesta tiene que anunciar el
        // mismo precio que se va a cobrar, y hasta ahora tarificaba sin mirar la cantidad.
        int units = unitsPerProduct.getOrDefault(p.getId(), Math.max(1, it.quantity()));
        PricedAmount priced = pricingService.priceFor(p, v, units, ladders.getOrDefault(p.getId(), List.of()));
        BigDecimal unit = priced.displayAmount();
        if (unit == null) {
            return null;
        }
        // El importe de la línea lo decide CartMath: multiplica en DÓLARES sobre el precio canónico y
        // convierte al final, un solo redondeo. Multiplicar el unitario ya redondeado cobraba de más
        // —0,14 € × 100 = 14,00 € donde 100 unidades de 0,15 $ valen 13,80 €— y esa cifra es la que
        // acababa en la pasarela. El unitario se sigue enseñando redondeado porque es el precio que el
        // cliente eligió, pero ya no es la base de la cuenta.
        BigDecimal lineTotal = cartMath.lineSubtotal(priced, it.quantity(), displayCode);
        return new CartQuoteLineOut(p.getId(), v != null ? v.getId() : null, unit, lineTotal,
                currencyService.formatDisplay(unit, displayCode), currencyService.formatDisplay(lineTotal, displayCode),
                netWeightOf(p, v));
    }

    /* =========================== HOME SECTIONS (DROP-20) =========================== */

    /*
     * La portada entera se cachea, no solo sus partes.
     *
     * Medido en pre el 5-sep-2026: 4,9 s por visita. El método hace SEIS operaciones caras en serie
     * —bestsellers, novedades, ventas, vídeo, el árbol de categorías aplanado y un recuento sobre toda la
     * tabla de productos— y solo dos de ellas estaban cacheadas. Las otras cuatro se rehacían en cada
     * carga de la portada, que es la página que más gente ve y la primera que ve.
     *
     * Se usa el MISMO almacén que el listado (`product-list`) a propósito: así los `@CacheEvict` que ya
     * existen sobre él —al tocar precios, promociones o el catálogo— refrescan también la portada. Con un
     * almacén propio habría que acordarse de invalidarlo en 152 sitios, y alguien se olvidaría.
     *
     * El generador de clave incluye la MONEDA, que es imprescindible: la respuesta lleva precios ya
     * calculados, y servir a un comprador en euros la copia cacheada en dólares sería un error de cobro.
     */
    @Override
    @Cacheable(value = CACHE_HOME_SECTIONS, keyGenerator = "currencyAwareKeyGenerator")
    @Transactional(readOnly = true)
    public HomeSectionsResponse homeSections(String lang, int perSection) {
        Pageable p = PageRequest.of(0, Math.min(perSection, 24));
        List<ProductSummaryView> trending = catalogUseCase.listBestsellers(null, p, lang).getContent();
        List<ProductSummaryView> newest = storefrontRead
                .productList(0, perSection, lang, null, null, null, null, null, NEWEST).items();
        List<ProductSummaryView> topSales = storefrontRead
                .productList(0, perSection, lang, null, null, null, null, null, "sales").items();
        // Filtrado en BD por hasVideo=true (antes traía 500 y filtraba en memoria: con el catálogo repoblado
        // los productos con vídeo caían fuera del lote y la sección salía vacía). Reutiliza el pageable ya
        // acotado (perSection topado a 24) para no dejar el tamaño de página a merced del cliente.
        List<ProductSummaryView> video = productRepository.findVisibleWithVideo(ProductStatus.ACTIVE, p).getContent()
                .stream().map(x -> productMapper.toSummary(x, lang)).toList();

        List<HomeSection> sections = new ArrayList<>();
        sections.add(new HomeSection("trending", StorefrontMessage.HOME_TRENDING.of(lang), trending));
        sections.add(new HomeSection(NEWEST, StorefrontMessage.HOME_NEWEST.of(lang), newest));
        sections.add(new HomeSection("video", StorefrontMessage.HOME_VIDEO.of(lang), video));
        sections.add(new HomeSection("top_selling", StorefrontMessage.HOME_TOP_SELLING.of(lang), topSales));

        // Hot Categories — las categorías (de CUALQUIER nivel) con más productos directos.
        // Antes solo miraba raíces, pero los productos suelen estar en subcategorías (Calzado, Ropa de
        // mujer…), así que la home mostraba una sola. Ahora aplanamos el árbol y destacamos las que más
        // productos tienen. DROP-269: nunca una categoría con 0 productos.
        List<CategoryView> allCats = new ArrayList<>();
        flattenCategories(withoutHiddenCategories(storefrontRead.categoriesTree(lang)), allCats);
        List<CategoryView> hot = allCats.stream().filter(v -> v.directProductCount() > 0)
                .sorted((a, b) -> Integer.compare(b.directProductCount(), a.directProductCount())).limit(8).toList();
        // Los VISIBLES, no todos los activos: el catálogo solo lista los que tienen imagen espejada, y
        // anunciar en la portada un número mayor del que luego se puede recorrer es prometer de más.
        long totalProducts = productRepository.countVisibleByStatus(ProductStatus.ACTIVE);
        return new HomeSectionsResponse(sections, hot, totalProducts);
    }

    /**
     * Productos reales con los que la guía de bienvenida enseña las dos reglas que ahorran dinero en la
     * Unión Europea: el arancel se paga por partida declarada y el envío por bulto.
     *
     * <p>Se sirven con el precio ya calculado —el navegador no hace cuentas de dinero— y con el peso y la
     * clave de partida, que es lo que el simulador combina al sumar y restar unidades.
     *
     * <p>Cuando el país que mira no tiene derecho por artículo, {@code perArticleDutyFormatted} viene
     * vacío y la guía se salta ese paso: contarle el arancel de 3 EUR a quien compra desde fuera de la
     * Unión sería explicarle una regla que no le aplica.
     *
     * <p>Transaccional porque el mapeo lee las imágenes del producto, que son perezosas: sin una
     * transacción viva aquí, la colección revienta con LazyInitializationException al salir del servicio
     * que las cargó.
     */
    @Override
    @Transactional(readOnly = true)
    public StorefrontViews.WelcomeExamplesResponse welcomeExamples(String lang) {
        String country = PricingCountryHolder.get();
        String currency = CurrencyHolder.get();
        List<StorefrontViews.WelcomeExample> examples = new ArrayList<>();
        for (ProductEntity p : welcomeExamples.examples()) {
            PricedAmount priced = pricingService.priceFor(p, null);
            if (priced.displayAmount() == null) {
                continue;
            }
            ProductSummaryView summary = productMapper.toSummary(p, lang);
            examples.add(new StorefrontViews.WelcomeExample(p.getId(), p.getSlug(), summary.title(),
                    summary.mainImage(), priced.displayFormatted(), priced.displayAmount(),
                    p.getWeightGrams() == null ? 0 : p.getWeightGrams(), welcomeExamples.dutyGroupOf(p),
                    priced.supplierShippingUsd() == null
                            ? BigDecimal.ZERO
                            : currencyService.usdToDisplay(priced.supplierShippingUsd())));
        }
        SaleTax saleTax = saleTaxes.forBuyer(country);
        int dutyUsdCents = customsValuation.perArticleFeeUsdCents(country);
        String entitlement = dutyUsdCents <= 0 ? "" : dutyInCurrency(dutyUsdCents, currency);
        int capUsdCents = customsValuation.deMinimisUsdCentsFor(country);
        return new StorefrontViews.WelcomeExamplesResponse(examples, entitlement, SaleTaxView.of(saleTax, null),
                customsValuation.valuate(country, 0, 0, List.of()).deMinimisLabel(),
                capUsdCents <= 0
                        ? BigDecimal.ZERO
                        : currencyService.usdToDisplay(BigDecimal.valueOf(saleTax.grossCents(capUsdCents), 2)));
    }

    /**
     * El desglose del simulador de la guía, con la aritmética REAL del checkout.
     *
     * <p>No replica el cálculo: llama al mismo {@code CheckoutPreviewService} que la vista previa del
     * pago. Así la guía no puede prometer una cosa y el checkout cobrar otra, y entran las dos fuentes de
     * la subvención —el porte que no se repite y la ganancia del pedido sobre el suelo—, la segunda de
     * las cuales depende del margen y por eso nunca podría calcularse en el navegador.
     *
     * <p>Solo acepta los productos que la propia guía propone y como mucho seis unidades de cada uno: es
     * un ejemplo con tres artículos, no una calculadora de precios abierta a cualquier catálogo.
     */
    @Override
    @Transactional(readOnly = true)
    public StorefrontViews.WelcomeSimulationResponse welcomeSimulate(
            List<StorefrontViews.WelcomeSimulationLine> lines) {
        String country = PricingCountryHolder.get();
        String currency = CurrencyHolder.get();
        Set<UUID> allowed = welcomeExamples.examples().stream().map(ProductEntity::getId).collect(Collectors.toSet());
        List<CartMath.Line> items = (lines == null ? List.<StorefrontViews.WelcomeSimulationLine>of() : lines).stream()
                .filter(l -> l != null && l.productId() != null && allowed.contains(l.productId()))
                .filter(l -> l.quantity() > 0).map(l -> new CartMath.Line(l.productId(), Math.min(6, l.quantity())))
                .toList();
        if (items.isEmpty()) {
            String zero = currencyService.formatDisplay(BigDecimal.ZERO, currency);
            return new StorefrontViews.WelcomeSimulationResponse(zero, zero, 0, zero, "", zero, "", zero,
                    SaleTaxView.of(saleTaxes.forBuyer(country), null), zero, 0, false, "");
        }
        CartMath.Simulation t = cartMath.simulate(country, items);
        int weightGrams = items.stream().mapToInt(i -> productRepository.findById(i.productId())
                .map(pr -> ProductWeight.unitGrams(pr, null) * i.quantity()).orElse(0)).sum();
        return new StorefrontViews.WelcomeSimulationResponse(
                currencyService.formatDisplay(t.subtotalDisplay(), currency),
                dutyInCurrency(t.customsHandlingCents(), currency), tariffLinesOf(t, country),
                inCurrency(t.shippingBaseCents(), t.saleTax(), currency),
                t.shippingSubsidyCents() > 0 ? inCurrency(t.shippingSubsidyCents(), t.saleTax(), currency) : "",
                inCurrency(t.shippingNetCents(), t.saleTax(), currency),
                t.customsSubsidyCents() > 0 ? dutyInCurrency(t.customsSubsidyCents(), currency) : "",
                currencyService.formatDisplay(t.customsDutyDisplay(), currency),
                SaleTaxView.of(t.saleTax(),
                        t.saleTax().onDelivery()
                                ? currencyService.formatDisplay(t.estimatedTaxDisplay(), currency)
                                : null),
                currencyService.formatDisplay(t.totalDisplay(), currency), weightGrams, t.customsLimitReached(),
                customsValuation.valuate(country, 0, 0, List.of()).deMinimisLabel());
    }

    /**
     * Cuántas líneas de declaración lleva el pedido, deducidas del derecho ya calculado.
     *
     * <p>{@code CustomsValuation} no guarda el número —lo consume al multiplicar— así que se divide el
     * derecho total entre el de una línea. En la Unión el resto de recargos están a cero.
     *
     * <p>Se REDONDEA y no se trunca: desde el 13-dic-2026 el total se convierte una sola vez (3 × 5 EUR =
     * 15 EUR) y la partida suelta lleva su propio redondeo a céntimos de dólar, así que el cociente puede
     * quedar en 2,998. Truncar diría dos partidas donde hay tres.
     */
    private int tariffLinesOf(CartMath.Simulation t, String country) {
        int byLine = customsValuation.perArticleFeeUsdCents(country);
        if (byLine <= 0 || t.customsHandlingCents() <= 0) {
            return 0;
        }
        return Math.round((float) t.customsHandlingCents() / byLine);
    }

    /** Un importe en céntimos de dólar, ya convertido y formateado en la divisa del visitante. */
    private String inCurrency(int usdCents, SaleTax saleTax, String currency) {
        return currencyService.formatDisplay(
                currencyService.usdToDisplay(BigDecimal.valueOf(saleTax.grossCents(Math.max(0, usdCents)), 2)),
                currency);
    }

    /** El arancel se enseña a su importe oficial: su IVA va en el precio de los productos. */
    private String dutyInCurrency(int usdCents, String currency) {
        return inCurrency(usdCents, SaleTax.NONE, currency);
    }

    /** Aplana el árbol de categorías (raíces + todas sus descendientes) en una lista plana. */
    private static void flattenCategories(List<CategoryView> nodes, List<CategoryView> out) {
        if (nodes == null) {
            return;
        }
        for (CategoryView n : nodes) {
            out.add(n);
            flattenCategories(n.children(), out);
        }
    }

    /* =========================== IMPORT BY URL (DROP-15) =========================== */

    @Override
    @Transactional(readOnly = true)
    public ImportUrlResponse importByUrl(ImportUrlRequest req, String lang) {
        if (req == null || req.url() == null)
            throw new BusinessException(StorefrontErrorCode.URL_REQUIRED);
        String[] parsed = parseExternalUrl(req.url());
        String source = parsed[0];
        String externalId = parsed[1];
        if (source == null || externalId == null) {
            return new ImportUrlResponse(false, null, null, null, StorefrontMessage.IMPORT_URL_UNSUPPORTED.of(lang));
        }
        return productRepository.findBySourceAndExternalId(source, externalId)
                .map(p -> new ImportUrlResponse(true, source, externalId, productMapper.toSummary(p, lang), null))
                .orElse(new ImportUrlResponse(false, source, externalId, null,
                        StorefrontMessage.IMPORT_URL_NOT_IN_CATALOG.of(lang, source)));
    }

    /** Returns {source, externalId} or {null, null} when nothing matches. */
    private static String[] parseExternalUrl(String url) {
        if (url == null)
            return new String[]{null, null};
        String low = url.toLowerCase();
        Matcher m;
        if (low.contains("1688.com") || low.contains("1688.cn")) {
            m = Pattern.compile("offer[/_-](\\d+)\\.html").matcher(low);
            if (m.find())
                return new String[]{"1688", "OFFER-" + m.group(1)};
        }
        if (low.contains("taobao.com")) {
            m = Pattern.compile("id=(\\d+)").matcher(low);
            if (m.find())
                return new String[]{"taobao", m.group(1)};
        }
        if (low.contains("aliexpress.com")) {
            m = Pattern.compile("item/(\\d+)\\.html").matcher(low);
            if (m.find())
                return new String[]{"aliexpress", m.group(1)};
        }
        if (low.contains("ebay.com")) {
            m = Pattern.compile("/itm/(?:[^/]+/)?(\\d+)").matcher(low);
            if (m.find())
                return new String[]{"ebay", m.group(1)};
        }
        return new String[]{null, null};
    }

    /* =========================== IMAGE SEARCH MOCK (DROP-16) =========================== */

    @Override
    @Transactional(readOnly = true)
    public List<ImageSearchResult> searchByImage(ImageSearchRequest req, String lang) {
        // MVP: no real embedding model deployed yet — deterministic score from image hash.
        Random r = new Random(imageSeed(req) | 1);

        // Al invitado se le baraja solo su primera página: cambiando la imagen se recorría el catálogo.
        boolean guest = showcase.isGuest();
        int limit = Math.clamp(req.limit() != null ? req.limit() : 12, 1, guest ? GUEST_IMAGE_SEARCH_LIMIT : 24);
        List<ProductEntity> pool = new ArrayList<>(productRepository
                .findVisibleByStatus(ProductStatus.ACTIVE, PageRequest.of(0, guest ? limit : 200)).getContent());
        Collections.shuffle(pool, r);
        return pool.stream().limit(limit)
                .map(p -> new ImageSearchResult(productMapper.toSummary(p, lang), 0.7 + r.nextDouble() * 0.29))
                .sorted((a, b) -> Double.compare(b.score(), a.score())).toList();
    }

    /**
     * Semilla determinista de la búsqueda por imagen. La imagen subida (base64) manda sobre la URL: si
     * llegan las dos, la subida es la que el usuario acaba de elegir. Sin ninguna de las dos, semilla 0 —
     * la misma petición devuelve siempre los mismos resultados.
     */
    private static int imageSeed(ImageSearchRequest req) {
        if (req.imageBase64() != null) {
            return req.imageBase64().hashCode();
        }
        return req.imageUrl() != null ? req.imageUrl().hashCode() : 0;
    }

    /* =========================== PRICE/STOCK HISTORY (DROP-25) =========================== */

    @Override
    @Transactional(readOnly = true)
    public List<HistoryPoint> priceHistory(UUID id, int days) {
        // La ventana se calcula en UTC, igual que se fechan las instantáneas de product_history: dejarla
        // en la zona de la máquina haría que el mismo "últimos N días" devolviera un día más o un día
        // menos según dónde corra el servidor.
        LocalDate from = LocalDate.now(ZoneOffset.UTC).minusDays(Math.min(days, 365));
        return historyRepository.findByProduct_IdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(id, from)
                .stream().map(h -> new HistoryPoint(h.getSnapshotDate(),
                        BigDecimal.valueOf(h.getPriceUsdCents()).movePointLeft(2), h.getStock()))
                .toList();
    }

    /* =========================== MARGIN ESTIMATE (DROP-24) =========================== */

    @Override
    @Transactional(readOnly = true)
    public MarginEstimate marginEstimate(UUID id, String country, int quantity, UUID variantId) {
        ProductEntity p = productRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND));
        int qty = Math.max(1, quantity);
        RoundingMode halfUp = RoundingMode.HALF_UP;
        // DROP-675: si se indica una variante, el envío usa su peso/dimensiones reales (no el del producto).
        ProductVariantEntity variant = variantId == null
                ? null
                : p.getVariants().stream().filter(v -> variantId.equals(v.getId())).findFirst().orElse(null);
        CostBasis basis = costBasis(p, qty);
        BigDecimal costUsd = basis.unitSource() != null
                ? currencyService.toUsd(basis.unitSource(), basis.sourceCurrency())
                : BigDecimal.ZERO;
        // DROP-678: el retail sugerido aplica la REGLA DE MARGEN configurada (MarginService), no un x2.5.
        MarginService.PriceWithMargin withMargin = marginService.apply(costUsd, p, null);
        BigDecimal retailUsd = withMargin.retailUsd() != null ? withMargin.retailUsd() : costUsd;
        BigDecimal shippingUsd = cheapestShippingUsd(p, variant, country);
        // Comisión de plataforma configurable (DROP-680: por defecto 0; no se inventa).
        BigDecimal commPct = platformCommissionPct != null ? platformCommissionPct : BigDecimal.ZERO;
        BigDecimal commissionUsd = retailUsd.multiply(commPct).movePointLeft(2).setScale(2, halfUp);
        BigDecimal netUsd = retailUsd.subtract(costUsd).subtract(shippingUsd).subtract(commissionUsd)
                .multiply(BigDecimal.valueOf(qty)).setScale(2, halfUp);
        BigDecimal marginPct = retailUsd.signum() == 0
                ? BigDecimal.ZERO
                : netUsd.divide(retailUsd.multiply(BigDecimal.valueOf(qty)), 4, halfUp)
                        .multiply(BigDecimal.valueOf(100));
        // Presentar en la moneda activa (coherente con el resto de la tienda, vía X-Currency).
        String displayCode = pricingService.displayCurrencyCode();
        return new MarginEstimate(currencyService.usdToDisplay(costUsd).setScale(2, halfUp),
                currencyService.usdToDisplay(retailUsd).setScale(2, halfUp),
                currencyService.usdToDisplay(shippingUsd).setScale(2, halfUp),
                currencyService.usdToDisplay(commissionUsd).setScale(2, halfUp),
                currencyService.usdToDisplay(netUsd).setScale(2, halfUp), marginPct.setScale(1, halfUp), displayCode,
                withMargin.appliedPercentage(), basis.appliedTierMinQty());
    }

    /** Precio unitario de origen del que parte la estimación, su divisa y el tramo que lo justifica. */
    private record CostBasis(BigDecimal unitSource, String sourceCurrency, Integer appliedTierMinQty) {
    }

    /**
     * DROP-669: el coste parte del TRAMO de precio real aplicable a la cantidad (price break), no de un
     * precio plano. Si no hay tramos se usa el precio unitario base y {@code appliedTierMinQty} queda a
     * null, que es lo que el front pinta como "sin tramo aplicado".
     */
    private CostBasis costBasis(ProductEntity p, int qty) {
        ProductPriceTierEntity tier = applicableTier(p.getId(), qty);
        if (tier != null && tier.getUnitPrice() != null) {
            // El tramo puede no traer divisa propia: entonces vale la del producto.
            String currency = tier.getCurrency() != null ? tier.getCurrency() : productCurrency(p);
            return new CostBasis(tier.getUnitPrice(), currency, tier.getMinQty());
        }
        return new CostBasis(p.getBasePrice(), productCurrency(p), null);
    }

    /** Divisa de origen del producto; CNY por defecto, que es la del catálogo importado de 1688. */
    private static String productCurrency(ProductEntity p) {
        return p.getCurrency() != null ? p.getCurrency() : "CNY";
    }

    /**
     * Envío real por destino (base_cents/per_kg_cents en USD) con el peso real del paquete: se toma la
     * tarifa MÁS BARATA de las activas, que es la que el usuario esperaría ver en una estimación.
     */
    private BigDecimal cheapestShippingUsd(ProductEntity p, ProductVariantEntity variant, String country) {
        if (p.getSupplier() == null) {
            return BigDecimal.ZERO;
        }
        List<ShippingRateEntity> rates = rateRepository
                .findBySupplier_IdAndCountryCodeAndActiveTrue(p.getSupplier().getId(), country.toUpperCase());
        // DROP-675: peso de envío real, priorizando el de la variante seleccionada.
        int grams = shippingGrams(p, variant);
        return rates.stream().map(r -> {
            double kg = grams / 1000.0;
            long cents = r.getBaseCents() + Math.round(r.getPerKgCents() * kg);
            return BigDecimal.valueOf(cents).movePointLeft(2);
        }).min(BigDecimal::compareTo).orElse(BigDecimal.ZERO);
    }

    /**
     * DROP-675: gramos para el cálculo de envío. Prioriza el peso del paquete/unidad de la variante
     * seleccionada y, si falta, el del producto; 500 g como último recurso cuando no hay dato real.
     */
    private int shippingGrams(ProductEntity p, ProductVariantEntity variant) {
        if (variant != null) {
            if (variant.getPackageWeightGrams() != null) {
                return variant.getPackageWeightGrams();
            }
            if (variant.getWeightGrams() != null) {
                return variant.getWeightGrams();
            }
        }
        if (p.getPackageWeightGrams() != null) {
            return p.getPackageWeightGrams();
        }
        return p.getWeightGrams() != null ? p.getWeightGrams() : 500;
    }

    /** DROP-669: tramo de precio real cuyo rango [minQty,maxQty] contiene la cantidad (o {@code null}). */
    private ProductPriceTierEntity applicableTier(UUID productId, int qty) {
        List<ProductPriceTierEntity> tiers = priceTierRepository.findByProductIdOrderByMinQtyAsc(productId);
        ProductPriceTierEntity best = null;
        for (ProductPriceTierEntity t : tiers) {
            Integer max = t.getMaxQty();
            if (qty >= t.getMinQty() && (max == null || qty <= max)) {
                best = t;
            }
        }
        return best;
    }

    /* =========================== INTERNAL (storefront-only) =========================== */

    private boolean matchesNeedle(ProductEntity p, String needle) {
        if (p.getTitleZh() != null && p.getTitleZh().toLowerCase().contains(needle))
            return true;
        if (p.getExternalId() != null && p.getExternalId().toLowerCase().contains(needle))
            return true;
        if (p.getSlug() != null && p.getSlug().toLowerCase().contains(needle))
            return true;
        return p.getTranslations() != null && p.getTranslations().stream()
                .anyMatch(t -> t.getTitle() != null && t.getTitle().toLowerCase().contains(needle));
    }

    private String translatedTitle(ProductEntity p, String lang) {
        // El idioma se comprueba aquí y no se confía en el defaultValue del @RequestParam: quien llame a
        // este método desde otro sitio no tiene por qué saber que un nulo lo hacía reventar.
        if (p.getTranslations() == null || lang == null)
            return null;
        return p.getTranslations().stream().filter(t -> lang.equalsIgnoreCase(t.getLanguage()))
                .map(ProductTranslationEntity::getTitle).findFirst().orElse(null);
    }

    private int effectiveWeight(ProductEntity p) {
        if (p.getPackageWeightGrams() != null)
            return p.getPackageWeightGrams();
        if (p.getWeightGrams() != null)
            return p.getWeightGrams();
        return 500; // sane default 500g
    }

    private static String firstNonNull(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    @Override
    public List<LivePromotionView> livePromotions(String lang) {
        return promotionShowcase.live(lang);
    }
}
