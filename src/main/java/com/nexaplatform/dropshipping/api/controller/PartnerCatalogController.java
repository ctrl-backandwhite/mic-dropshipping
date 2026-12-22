package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.api.PartnerCatalogApi;
import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductDetailView;
import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.CategoryBreadcrumb;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.CategoryView;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.SupplierView;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.VariantView;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.api.mapper.CatalogStorefrontReadService;
import com.nexaplatform.dropshipping.api.mapper.ProductListFilters;
import com.nexaplatform.dropshipping.application.usecase.CatalogUseCase;
import com.nexaplatform.dropshipping.infrastructure.security.SecurityUtils;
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
        UUID proveedor = SecurityUtils.isAdmin() ? supplierId : null;
        return sinProveedor(storefrontRead.productListFull(page, size, lang,
                // promotionId = null: el canal de integración no filtra por promoción (tampoco recibe sus
                // descuentos). verified = null: la verificación manual es cosa del admin del escaparate.
                new ProductListFilters(q, categoryId, proveedor, minPrice, maxPrice, shipFrom, shippingSubsidy,
                        selfPickup, hasVideo, minRating, inventoryMin, certification, null, null, null),
                sort));
    }

    @Override
    public PageResponse<ProductSummaryView> bestsellers(UUID categoryId, int page, int size, String lang) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 100));
        return sinProveedor(PageResponse.from(catalogUseCase.listBestsellers(categoryId, pageable, lang)));
    }

    @Override
    public ProductDetailView detail(String slug, String lang) {
        return sinProveedor(catalogUseCase.getProductBySlug(slug, lang));
    }

    @Override
    public ProductDetailView detailById(UUID id, String lang) {
        return sinProveedor(catalogUseCase.getProductById(id, lang));
    }

    @Override
    public ProductDetailView detailByExternal(String source, String externalId, String lang) {
        exigeAdmin();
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
        return sinProveedor(storefrontRead.productsByCategory(idOrSlug, page, size, lang, sort));
    }

    /* ============================ Variants ============================ */

    @Override
    public List<VariantView> productVariants(UUID productId) {
        return storefrontRead.variantsForProduct(productId).stream().map(PartnerCatalogController::sinProveedor)
                .toList();
    }

    @Override
    public VariantView variantDetail(UUID id) {
        return sinProveedor(storefrontRead.variantById(id));
    }

    @Override
    public VariantView variantBySku(UUID productId, String sku) {
        return sinProveedor(storefrontRead.variantBySku(productId, sku));
    }

    /* ============================ Suppliers ============================ */

    @Override
    public List<SupplierView> suppliers() {
        return SecurityUtils.isAdmin() ? storefrontRead.suppliers() : List.of();
    }

    @Override
    public SupplierView supplierDetail(UUID id) {
        exigeAdmin();
        return storefrontRead.supplierDetail(id);
    }

    @Override
    public PageResponse<ProductSummaryView> productsBySupplier(UUID id, int page, int size, String lang, String sort) {
        exigeAdmin();
        return storefrontRead.productsBySupplier(id, page, size, lang, sort);
    }

    /* ============================ Lo que no sale ============================ */

    /** No existe para quien no administra: un 403 confirmaría que está. */
    private static void exigeAdmin() {
        if (!SecurityUtils.isAdmin()) {
            throw new NotFoundException("Supplier");
        }
    }

    private static ProductDetailView sinProveedor(ProductDetailView ficha) {
        return ficha == null || SecurityUtils.isAdmin() ? ficha : ficha.sinDatosInternos();
    }

    private static VariantView sinProveedor(VariantView variante) {
        return variante == null || SecurityUtils.isAdmin() ? variante : variante.sinOrigen();
    }

    private static PageResponse<ProductSummaryView> sinProveedor(PageResponse<ProductSummaryView> pagina) {
        if (SecurityUtils.isAdmin()) {
            return pagina;
        }
        return new PageResponse<>(pagina.items().stream().map(ProductSummaryView::sinOrigen).toList(), pagina.page(),
                pagina.size(), pagina.totalElements(), pagina.totalPages());
    }
}
