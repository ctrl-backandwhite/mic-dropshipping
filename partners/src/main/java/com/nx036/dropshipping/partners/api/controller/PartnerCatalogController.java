package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductDetailView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryBreadcrumb;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SupplierView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.VariantView;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.security.SecurityUtils;
import com.nx036.dropshipping.partners.api.PartnerCatalogApi;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Partner-facing catalog API.
 *
 * <p>Exposes the same shapes as the public storefront — partners just hit a different
 * URL prefix that requires a JWT bearer with the {@code catalog.read} scope. The
 * heavy filtering, language resolution and view building now live in the shared
 * {@link CatalogUseCase} (priced product reads) and {@link CatalogStorefrontReadService}
 * (storefront view projections), so this controller no longer reaches into the
 * {@code StorefrontCatalogController} bean.
 *
 * <p>Una clave de socio la consigue cualquiera por autoservicio, así que ninguna respuesta lleva datos del
 * proveedor (origen, enlace, identificador, fábrica, textos en chino, fotos en su servidor) salvo que quien
 * pregunte sea un administrador.
 */
@RestController
@RequestMapping("/api/v1/partner/catalog")
@RequiredArgsConstructor
public class PartnerCatalogController implements PartnerCatalogApi {

    private final CatalogUseCase catalogUseCase;
    private final CatalogStorefrontReadService storefrontRead;

    /* ============================ Products ============================ */

    @Override
    public PageResponse<ProductSummaryView> list(int page, int size, String lang, String q, UUID categoryId,
            UUID supplierId, BigDecimal minPrice, BigDecimal maxPrice, String shipFrom, Boolean shippingSubsidy,
            Boolean selfPickup, Boolean hasVideo, Integer minRating, Integer inventoryMin, String certification,
            String sort) {
        // El filtro por proveedor es de administración: con él se reconstruía el catálogo de cada fábrica.
        UUID supplier = SecurityUtils.isAdmin() ? supplierId : null;
        return withoutSupplier(storefrontRead.productListFull(page, size, lang,
                // promotionId = null: el canal de integración no filtra por promoción (tampoco recibe sus
                // descuentos). verified = null: la verificación manual es cosa del admin del escaparate.
                new ProductListFilters(q, categoryId, supplier, minPrice, maxPrice, shipFrom, shippingSubsidy,
                        selfPickup, hasVideo, minRating, inventoryMin, certification, null, null, null),
                sort));
    }

    @Override
    public PageResponse<ProductSummaryView> bestsellers(UUID categoryId, int page, int size, String lang) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 100));
        return withoutSupplier(PageResponse.from(catalogUseCase.listBestsellers(categoryId, pageable, lang)));
    }

    @Override
    public ProductDetailView detail(String slug, String lang) {
        return withoutSupplier(catalogUseCase.getProductBySlug(slug, lang));
    }

    @Override
    public ProductDetailView detailById(UUID id, String lang) {
        return withoutSupplier(catalogUseCase.getProductById(id, lang));
    }

    @Override
    public ProductDetailView detailByExternal(String source, String externalId, String lang) {
        requireAdmin();
        return catalogUseCase.getProductByExternal(source, externalId, lang);
    }

    /* ============================ Categories ============================ */

    @Override
    public List<CategoryView> categoriesFlat(String lang) {
        return storefrontRead.categoriesFlat(lang);
    }

    @Override
    public List<CategoryView> categoriesTree(String lang) {
        return storefrontRead.categoriesTree(lang);
    }

    @Override
    public CategoryView categoryDetail(String idOrSlug, String lang) {
        return storefrontRead.categoryDetail(idOrSlug, lang);
    }

    @Override
    public List<CategoryView> categoryChildren(String idOrSlug, String lang) {
        return storefrontRead.categoryChildren(idOrSlug, lang);
    }

    @Override
    public List<CategoryBreadcrumb> categoryBreadcrumb(String idOrSlug, String lang) {
        return storefrontRead.categoryBreadcrumb(idOrSlug, lang);
    }

    @Override
    public PageResponse<ProductSummaryView> productsByCategory(String idOrSlug, int page, int size, String lang,
            String sort) {
        return withoutSupplier(storefrontRead.productsByCategory(idOrSlug, page, size, lang, sort));
    }

    /* ============================ Variants ============================ */

    @Override
    public List<VariantView> productVariants(UUID productId) {
        return storefrontRead.variantsForProduct(productId).stream().map(PartnerCatalogController::withoutSupplier)
                .toList();
    }

    @Override
    public VariantView variantDetail(UUID id) {
        return withoutSupplier(storefrontRead.variantById(id));
    }

    @Override
    public VariantView variantBySku(UUID productId, String sku) {
        return withoutSupplier(storefrontRead.variantBySku(productId, sku));
    }

    /* ============================ Suppliers ============================ */

    @Override
    public List<SupplierView> suppliers() {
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

    /* ============================ Lo que no sale ============================ */

    /** No existe para quien no administra: un 403 confirmaría que está. */
    private static void requireAdmin() {
        if (!SecurityUtils.isAdmin()) {
            throw new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND);
        }
    }

    private static ProductDetailView withoutSupplier(ProductDetailView sheet) {
        return sheet == null || SecurityUtils.isAdmin() ? sheet : sheet.withoutInternalData();
    }

    private static VariantView withoutSupplier(VariantView variant) {
        return variant == null || SecurityUtils.isAdmin() ? variant : variant.withoutSource();
    }

    private static PageResponse<ProductSummaryView> withoutSupplier(PageResponse<ProductSummaryView> currentPage) {
        if (SecurityUtils.isAdmin()) {
            return currentPage;
        }
        return new PageResponse<>(currentPage.items().stream().map(ProductSummaryView::withoutSource).toList(),
                currentPage.page(), currentPage.size(), currentPage.totalElements(), currentPage.totalPages());
    }
}
