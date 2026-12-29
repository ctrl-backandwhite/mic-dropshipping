package com.nx036.dropshipping.orders.api.controller;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductDetailView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.AttributeKeyView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteItemIn;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteOut;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.HistoryPoint;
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
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.SuggestionView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.VariantView;
import com.nx036.dropshipping.catalog.api.dto.out.CatalogImageDtoOut;
import com.nx036.dropshipping.catalog.api.dto.out.CatalogPriceTierDtoOut;
import com.nx036.dropshipping.catalog.api.mapper.ProductListFilters;
import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.catalog.application.service.EuComplianceService.ProductComplianceView;
import com.nx036.dropshipping.catalog.application.service.ProductDetailQueryService;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductHistoryEntity;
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
import com.nx036.dropshipping.common.api.exception.SessionRequiredException;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.SaleTaxService;
import com.nx036.dropshipping.orders.application.service.CheckoutCartMath;
import com.nx036.dropshipping.orders.application.service.OrderAmounts;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.ShippingRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.ShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.ShippingRateRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.ShippingZoneRepository;
import com.nx036.dropshipping.storefront.api.controller.StorefrontCatalogController;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService;
import com.nx036.dropshipping.storefront.application.service.CatalogDutyBadgeService.DutyBadge;
import com.nx036.dropshipping.storefront.application.service.GuestShowcase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * API pública del catálogo. Es lo que consume la tienda y lo que ve un integrador: si aquí se rompe una
 * regla, el comprador ve un precio que no es el que se le cobra, un porte inventado o productos que
 * debería ver solo el administrador.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov03StorefrontCatalogControllerTest {

    @Mock
    CatalogUseCase catalogUseCase;
    @Mock
    CatalogStorefrontReadService storefrontRead;
    @Mock
    ProductDetailQueryService productDetailQuery;
    @Mock
    ProductRepository productRepository;
    @Mock
    ProductSpecificationRepository specRepository;
    @Mock
    ProductAttributeRepository attributeRepository;
    @Mock
    ProductTagRepository tagRepository;
    @Mock
    ShippingZoneRepository zoneRepository;
    @Mock
    ShippingRateRepository rateRepository;
    @Mock
    ProductHistoryRepository historyRepository;
    @Mock
    ProductMapper productMapper;
    @Mock
    PricingService pricingService;
    @Mock
    MarginService marginService;
    @Mock
    CurrencyRateService currencyService;
    @Mock
    ProductPriceTierRepository priceTierRepository;
    @Mock
    CatalogDutyBadgeService dutyBadges;
    @Mock
    CustomsValuationService customsValuation;
    @Mock
    SaleTaxService saleTaxes;

    /** Sin cabecera de la app la regla no oculta nada: el mock responde «no oculto». */
    @Mock
    AppHiddenCategories hiddenInAppOnes;

    @org.mockito.Spy
    GuestShowcase showcase = new GuestShowcase("");

    @InjectMocks
    StorefrontCatalogController controller;

    /**
     * {@link OrderAmounts} de verdad, no un doble: el carrito tiene que cotizar con la MISMA aritmética
     * con la que se cobra —el importe de línea se multiplica en dólares y se convierte al final—, y con
     * un doble estos casos dejarían de comprobarlo. Se inyecta a mano porque Mockito sólo sabe rellenar
     * mocks, y la conversión se deja 1:1 para que los importes esperados se lean directamente.
     */
    @BeforeEach
    void useRealLineArithmetic() {
        when(currencyService.usdTo(any(BigDecimal.class), anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(currencyService.decimalsOf(anyString())).thenReturn(2);
        ReflectionTestUtils.setField(controller, "cartMath",
                new CheckoutCartMath(null, new OrderAmounts(currencyService)));
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    /* ============================ ayudantes ============================ */

    private static ProductEntity product() {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setStatus(ProductStatus.ACTIVE);
        p.setVariants(new ArrayList<>());
        p.setTranslations(new ArrayList<>());
        return p;
    }

    private static SupplierEntity supplier() {
        SupplierEntity s = new SupplierEntity();
        s.setId(UUID.randomUUID());
        s.setName("Shenzhen Co.");
        return s;
    }

    private static ShippingRateEntity rate(SupplierEntity s, int baseCents, int perKgCents, Integer minGrams,
            Integer maxGrams) {
        return ShippingRateEntity.builder().id(UUID.randomUUID()).supplier(s).countryCode("ES").method("STANDARD")
                .carrier("YunExpress").transitDaysMin(7).transitDaysMax(15).baseCents(baseCents).perKgCents(perKgCents)
                .minWeightGrams(minGrams).maxWeightGrams(maxGrams).active(true).build();
    }

    /**
     * Precio tarificado con el MISMO importe en dólares y en la divisa mostrada: en esta clase la
     * conversión es 1:1 (ver {@link #useRealLineArithmetic()}), así que los importes esperados se
     * leen solos. El canónico en dólares no puede faltar: es la base del importe de línea, que se
     * multiplica en dólares y se convierte al final.
     */
    private static PricedAmount price(BigDecimal display) {
        return new PricedAmount(null, display, display, "EUR", "€", null, null, null, null, null, null, null, null,
                null);
    }

    private static ProductSummaryView summary(UUID id) {
        ProductSummaryView v = mock(ProductSummaryView.class);
        when(v.id()).thenReturn(id);
        return v;
    }

    private void currencyIdentity() {
        when(currencyService.usdToDisplay(any())).thenAnswer(inv -> inv.getArgument(0));
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
    }

    private static void authenticateAsAdmin() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("admin", "x",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    /* ==================== filtro de verificación (permisos) ==================== */

    @Test
    void onlyTheAdministratorAppliesTheVerifiedProductsFilter() {
        // `verified` es una marca interna de revisión: si un usuario cualquiera pudiera filtrar por ella,
        // se le estaría enseñando qué parte del catálogo está sin revisar.
        controller.list(0, 20, "es", null, null, null, null, null, null, null, null, null, null, null, null, null,
                Boolean.TRUE, null, null, null, null, null, null);

        ArgumentCaptor<ProductListFilters> captor = ArgumentCaptor.forClass(ProductListFilters.class);
        verify(storefrontRead).productListFull(eq(0), eq(20), eq("es"), captor.capture(), isNull(), isNull());
        assertThat(captor.getValue().verified()).isNull();
    }

    @Test
    void theCountryIsUppercasedBeforeBuildingTheFilterToShareCacheKey() {
        // La clave de la caché del listado incluye el filtro: «es» y «ES» deben ser la MISMA entrada.
        controller.list(0, 20, "es", null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, " es ");

        ArgumentCaptor<ProductListFilters> captor = ArgumentCaptor.forClass(ProductListFilters.class);
        verify(storefrontRead).productListFull(eq(0), eq(20), eq("es"), captor.capture(), isNull(), isNull());
        assertThat(captor.getValue().stockCountry()).isEqualTo("ES");
    }

    @Test
    void aNonTwoLetterCountryGivesAnEmptyPageWithoutQueryOrCache() {
        var currentPage = controller.list(0, 20, "es", null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, "ESP' OR 1=1");

        assertThat(currentPage.items()).isEmpty();
        assertThat(currentPage.totalElements()).isZero();
        org.mockito.Mockito.verifyNoInteractions(storefrontRead);
    }

    @Test
    void theAdministratorCanFilterByVerifiedProducts() {
        authenticateAsAdmin();

        controller.list(0, 20, "es", null, null, null, null, null, null, null, null, null, null, null, null, null,
                Boolean.FALSE, null, null, null, null, null, null);

        ArgumentCaptor<ProductListFilters> captor = ArgumentCaptor.forClass(ProductListFilters.class);
        verify(storefrontRead).productListFull(eq(0), eq(20), eq("es"), captor.capture(), isNull(), isNull());
        assertThat(captor.getValue().verified()).isFalse();
    }

    /* ==================== importar por URL ==================== */

    @ParameterizedTest
    @CsvSource({"https://detail.1688.com/offer/912345678.html, 1688,       OFFER-912345678",
            "https://item.taobao.com/item.htm?id=654321,   taobao,     654321",
            "https://es.aliexpress.com/item/100500.html,   aliexpress, 100500",
            "https://www.ebay.com/itm/zapatos-rojos/98765, ebay,       98765"})
    void eachMarketplaceIsRecognizedByItsUrlShape(String url, String source, String external) {
        when(productRepository.findBySourceAndExternalId(source, external)).thenReturn(Optional.empty());

        ImportUrlResponse res = controller.importByUrl(new ImportUrlRequest(url), "es");

        assertThat(res.source()).isEqualTo(source);
        assertThat(res.externalId()).isEqualTo(external);
        assertThat(res.matched()).isFalse();
        assertThat(res.resolveHint()).contains(source);
    }

    @Test
    void anUnknownMarketplaceUrlInventsNoOfferAndExplainsWhatToPaste() {
        ImportUrlResponse res = controller.importByUrl(new ImportUrlRequest("https://example.com/cosa"), "es");

        assertThat(res.matched()).isFalse();
        assertThat(res.source()).isNull();
        assertThat(res.externalId()).isNull();
        assertThat(res.resolveHint()).contains("1688");
        verify(productRepository, never()).findBySourceAndExternalId(anyString(), anyString());
    }

    @Test
    void ifTheOfferIsAlreadyInTheCatalogTheExistingProductIsReturned() {
        ProductEntity p = product();
        ProductSummaryView view = summary(p.getId());
        when(productRepository.findBySourceAndExternalId("1688", "OFFER-77")).thenReturn(Optional.of(p));
        when(productMapper.toSummary(p, "es")).thenReturn(view);

        ImportUrlResponse res = controller.importByUrl(new ImportUrlRequest("https://detail.1688.com/offer/77.html"),
                "es");

        assertThat(res.matched()).isTrue();
        assertThat(res.product()).isSameAs(view);
        assertThat(res.resolveHint()).isNull();
    }

    @Test
    void importingWithoutUrlIsABusinessErrorNotAnInternalFailure() {
        ImportUrlRequest withoutUrl = new ImportUrlRequest(null);

        assertThatThrownBy(() -> controller.importByUrl(withoutUrl, "es")).isInstanceOf(BusinessException.class);
    }

    /* ==================== cotización del carrito ==================== */

    @Test
    void theCartIsQuotedAtCurrentPriceAndSubtotalIsTheSumOfLines() {
        // El carrito del navegador congela el precio al añadir; el checkout re-cotiza aquí para que lo
        // mostrado sea EXACTAMENTE lo cobrado.
        ProductEntity p = product();
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        when(pricingService.displayCurrencySymbol()).thenReturn("€");
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(pricingService.priceFor(eq(p), isNull(), anyInt(), any())).thenReturn(price(new BigDecimal("12.50")));
        when(currencyService.formatDisplay(any(), eq("EUR"))).thenAnswer(inv -> inv.getArgument(0) + " €");

        CartQuoteOut out = controller.cartQuote(List.of(new CartQuoteItemIn(p.getId(), null, 3)));

        assertThat(out.items()).hasSize(1);
        assertThat(out.items().get(0).lineTotal()).isEqualByComparingTo("37.50");
        assertThat(out.subtotal()).isEqualByComparingTo("37.50");
        assertThat(out.currency()).isEqualTo("EUR");
    }

    /**
     * Una cesta desproporcionada se rechaza ANTES de tocar la base.
     *
     * <p>`/api/catalog/cart-quote` es público y cada línea cuesta una tarificación con lecturas a la
     * base. Sin tope, una lista enorme en un solo cuerpo es un DoS barato. El tamaño del cuerpo lo
     * acota nginx; esto acota el TRABAJO. Se afirma que ni siquiera se consulta el catálogo.
     */
    @Test
    void anOversizedCartIsRejectedWithoutTouchingTheDb() {
        List<CartQuoteItemIn> huge = java.util.Collections.nCopies(201,
                new CartQuoteItemIn(UUID.randomUUID(), null, 1));

        assertThatThrownBy(() -> controller.cartQuote(huge)).isInstanceOf(ArgumentException.class);
        verifyNoInteractions(productRepository);
    }

    @Test
    void aLineOfAWithdrawnProductIsDroppedWithoutBreakingTheQuote() {
        ProductEntity live = product();
        UUID deleted = UUID.randomUUID();
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        when(productRepository.findById(live.getId())).thenReturn(Optional.of(live));
        when(productRepository.findById(deleted)).thenReturn(Optional.empty());
        when(pricingService.priceFor(eq(live), isNull(), anyInt(), any())).thenReturn(price(new BigDecimal("10.00")));

        CartQuoteOut out = controller
                .cartQuote(List.of(new CartQuoteItemIn(deleted, null, 1), new CartQuoteItemIn(live.getId(), null, 1)));

        assertThat(out.items()).hasSize(1);
        assertThat(out.subtotal()).isEqualByComparingTo("10.00");
    }

    @Test
    void aProductWithoutPriceIsNotQuotedInsteadOfChargedAtZero() {
        ProductEntity p = product();
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(pricingService.priceFor(eq(p), isNull(), anyInt(), any())).thenReturn(price(null));

        CartQuoteOut out = controller.cartQuote(List.of(new CartQuoteItemIn(p.getId(), null, 2)));

        assertThat(out.items()).isEmpty();
        assertThat(out.subtotal()).isEqualByComparingTo("0");
    }

    @Test
    void aNonPositiveQuantityIsQuotedAsOneUnitNeverAsACredit() {
        ProductEntity p = product();
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(pricingService.priceFor(eq(p), isNull(), anyInt(), any())).thenReturn(price(new BigDecimal("9.00")));

        CartQuoteOut out = controller.cartQuote(List.of(new CartQuoteItemIn(p.getId(), null, -5)));

        assertThat(out.subtotal()).isEqualByComparingTo("9.00");
    }

    @Test
    void anEmptyOrNullCartQuotesZeroWithoutQueryingTheCatalog() {
        when(pricingService.displayCurrencyCode()).thenReturn("USD");

        assertThat(controller.cartQuote(null).subtotal()).isEqualByComparingTo("0");
        assertThat(controller.cartQuote(List.of()).items()).isEmpty();
        verify(productRepository, never()).findById(any());
    }

    @Test
    void aLineWithVariantIsQuotedAtThatVariantPrice() {
        ProductEntity p = product();
        ProductVariantEntity v = new ProductVariantEntity();
        v.setId(UUID.randomUUID());
        p.getVariants().add(v);
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(pricingService.priceFor(eq(p), eq(v), anyInt(), any())).thenReturn(price(new BigDecimal("20.00")));

        CartQuoteOut out = controller.cartQuote(List.of(new CartQuoteItemIn(p.getId(), v.getId(), 2)));

        assertThat(out.items().get(0).variantId()).isEqualTo(v.getId());
        assertThat(out.subtotal()).isEqualByComparingTo("40.00");
    }

    /* ==================== presupuesto de envío ==================== */

    @Test
    void freightIsBasePlusPricePerKiloOfTheTotalWeight() {
        ProductEntity p = product();
        SupplierEntity s = supplier();
        p.setSupplier(s);
        p.setWeightGrams(500);
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES"))
                .thenReturn(List.of(rate(s, 500, 200, null, null)));

        List<ShippingQuoteItem> quote = controller.shippingQuote(new ShippingQuoteRequest(p.getId(), null, 3, "es"));

        // 3 x 500 g = 1,5 kg -> 500 + 200*1,5 = 800 céntimos
        assertThat(quote).hasSize(1);
        assertThat(quote.get(0).cost()).isEqualByComparingTo("8.00");
        assertThat(quote.get(0).currency()).isEqualTo("USD");
    }

    @Test
    void aRateNotCoveringThePackageWeightIsNotOffered() {
        // Ofrecer una tarifa fuera de su rango de peso significa cobrar un porte que el transportista
        // rechazará después.
        ProductEntity p = product();
        SupplierEntity s = supplier();
        p.setSupplier(s);
        p.setPackageWeightGrams(2000);
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES")).thenReturn(
                List.of(rate(s, 100, 0, null, 1000), rate(s, 200, 0, 5000, null), rate(s, 300, 0, 1000, 3000)));

        List<ShippingQuoteItem> quote = controller.shippingQuote(new ShippingQuoteRequest(p.getId(), null, 1, "ES"));

        assertThat(quote).hasSize(1);
        assertThat(quote.get(0).cost()).isEqualByComparingTo("3.00");
    }

    @Test
    void shippingOptionsGoFromCheapestToMostExpensive() {
        ProductEntity p = product();
        SupplierEntity s = supplier();
        p.setSupplier(s);
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES"))
                .thenReturn(List.of(rate(s, 1500, 0, null, null), rate(s, 400, 0, null, null)));

        List<ShippingQuoteItem> quote = controller.shippingQuote(new ShippingQuoteRequest(p.getId(), null, 1, "es"));

        assertThat(quote).extracting(ShippingQuoteItem::cost).containsExactly(new BigDecimal("4.00"),
                new BigDecimal("15.00"));
    }

    @Test
    void withoutKnownWeight500GramsAreUsedSoFreightIsNotZero() {
        ProductEntity p = product();
        SupplierEntity s = supplier();
        p.setSupplier(s);
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES"))
                .thenReturn(List.of(rate(s, 0, 1000, null, null)));

        List<ShippingQuoteItem> quote = controller.shippingQuote(new ShippingQuoteRequest(p.getId(), null, 1, "es"));

        assertThat(quote.get(0).cost()).isEqualByComparingTo("5.00"); // 0,5 kg * 10,00
    }

    @Test
    void aProductWithoutSupplierCannotShipAndIsReportedNotFound() {
        ProductEntity p = product();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        ShippingQuoteRequest req = new ShippingQuoteRequest(p.getId(), null, 1, "es");

        assertThatThrownBy(() -> controller.shippingQuote(req)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void quotingAMissingProductReturnsNotFound() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.empty());
        ShippingQuoteRequest req = new ShippingQuoteRequest(id, null, 1, "es");

        assertThatThrownBy(() -> controller.shippingQuote(req)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void ratesAreQueriedWithUppercaseCountryAndShownInEuros() {
        SupplierEntity s = supplier();
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES"))
                .thenReturn(List.of(rate(s, 1234, 567, null, 3000)));

        List<ShippingRateView> views = controller.shippingRates(s.getId(), "es");

        assertThat(views).hasSize(1);
        assertThat(views.get(0).baseCost()).isEqualByComparingTo("12.34");
        assertThat(views.get(0).perKgCost()).isEqualByComparingTo("5.67");
        assertThat(views.get(0).maxWeightGrams()).isEqualTo(3000);
    }

    @Test
    void shippingZonesGiveTheCountryWithoutNamingTheSupplier() {
        SupplierEntity s = supplier();
        ShippingZoneEntity z = ShippingZoneEntity.builder().id(UUID.randomUUID()).supplier(s).countryCode("ES")
                .region("EU").active(true).build();
        when(zoneRepository.findBySupplier_IdAndActiveTrueOrderByCountryCodeAsc(s.getId())).thenReturn(List.of(z));

        List<ShippingZoneView> zones = controller.shippingZones(s.getId());

        assertThat(zones).hasSize(1);
        assertThat(zones.get(0).toString()).doesNotContain("Shenzhen", s.getId().toString());
        assertThat(zones.get(0).countryCode()).isEqualTo("ES");
    }

    /* ==================== estimación de margen ==================== */

    @Test
    void theEstimateStartsFromThePriceTierForTheQuantity() {
        // Sin tramo, el coste sale del precio unitario suelto y la rentabilidad estimada engaña: un pedido
        // de 100 unidades no se compra al precio de 1.
        ProductEntity p = product();
        SupplierEntity s = supplier();
        p.setSupplier(s);
        p.setCurrency("CNY");
        p.setBasePrice(new BigDecimal("99"));
        ProductPriceTierEntity tier1 = ProductPriceTierEntity.builder().minQty(1).maxQty(9)
                .unitPrice(new BigDecimal("90")).build();
        ProductPriceTierEntity tier10 = ProductPriceTierEntity.builder().minQty(10).unitPrice(new BigDecimal("70"))
                .build();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(priceTierRepository.findByProductIdOrderByMinQtyAsc(p.getId())).thenReturn(List.of(tier1, tier10));
        when(currencyService.toUsd(new BigDecimal("70"), "CNY")).thenReturn(new BigDecimal("10"));
        when(marginService.apply(new BigDecimal("10"), p, null)).thenReturn(new MarginService.PriceWithMargin(
                new BigDecimal("10"), new BigDecimal("25"), null, new BigDecimal("150")));
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES"))
                .thenReturn(List.of(rate(s, 300, 0, null, null), rate(s, 900, 0, null, null)));
        currencyIdentity();

        MarginEstimate est = controller.marginEstimate(p.getId(), "es", 12, null);

        assertThat(est.appliedTierMinQty()).isEqualTo(10);
        assertThat(est.cost()).isEqualByComparingTo("10.00");
        assertThat(est.suggestedRetail()).isEqualByComparingTo("25.00");
        assertThat(est.shipping()).isEqualByComparingTo("3.00"); // la más barata de las activas
        assertThat(est.commission()).isEqualByComparingTo("0.00"); // sin comisión configurada
        assertThat(est.netProfit()).isEqualByComparingTo("144.00"); // (25-10-3) x 12
        assertThat(est.marginPct()).isEqualByComparingTo("48.0");
        assertThat(est.currency()).isEqualTo("EUR");
        assertThat(est.appliedMarginPct()).isEqualByComparingTo("150");
    }

    @Test
    void withoutPriceTiersTheBasePriceIsUsedAndNoTierIsDeclared() {
        ProductEntity p = product();
        p.setBasePrice(new BigDecimal("50"));
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(priceTierRepository.findByProductIdOrderByMinQtyAsc(p.getId())).thenReturn(List.of());
        // Sin divisa propia el catálogo importado de 1688 se asume en CNY.
        when(currencyService.toUsd(new BigDecimal("50"), "CNY")).thenReturn(new BigDecimal("7"));
        when(marginService.apply(new BigDecimal("7"), p, null))
                .thenReturn(new MarginService.PriceWithMargin(new BigDecimal("7"), new BigDecimal("17"), null, null));
        currencyIdentity();

        MarginEstimate est = controller.marginEstimate(p.getId(), "es", 1, null);

        assertThat(est.appliedTierMinQty()).isNull();
        assertThat(est.cost()).isEqualByComparingTo("7.00");
        assertThat(est.shipping()).isEqualByComparingTo("0.00"); // sin proveedor no hay porte estimado
        assertThat(est.netProfit()).isEqualByComparingTo("10.00");
    }

    @Test
    void aProductWithoutCostOrMarginDoesNotDivideByZeroOnPercentage() {
        ProductEntity p = product();
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(priceTierRepository.findByProductIdOrderByMinQtyAsc(p.getId())).thenReturn(List.of());
        when(marginService.apply(BigDecimal.ZERO, p, null))
                .thenReturn(new MarginService.PriceWithMargin(BigDecimal.ZERO, null, null, null));
        currencyIdentity();

        MarginEstimate est = controller.marginEstimate(p.getId(), "es", 1, null);

        assertThat(est.marginPct()).isEqualByComparingTo("0.0");
        assertThat(est.suggestedRetail()).isEqualByComparingTo("0.00");
    }

    @Test
    void theConfiguredPlatformCommissionIsSubtractedFromProfit() {
        ProductEntity p = product();
        p.setBasePrice(new BigDecimal("1"));
        ReflectionTestUtils.setField(controller, "platformCommissionPct", new BigDecimal("10"));
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(priceTierRepository.findByProductIdOrderByMinQtyAsc(p.getId())).thenReturn(List.of());
        when(currencyService.toUsd(new BigDecimal("1"), "CNY")).thenReturn(new BigDecimal("1"));
        when(marginService.apply(new BigDecimal("1"), p, null))
                .thenReturn(new MarginService.PriceWithMargin(new BigDecimal("1"), new BigDecimal("100"), null, null));
        currencyIdentity();

        MarginEstimate est = controller.marginEstimate(p.getId(), "es", 1, null);

        assertThat(est.commission()).isEqualByComparingTo("10.00"); // 10% de 100
        assertThat(est.netProfit()).isEqualByComparingTo("89.00");
    }

    @Test
    void estimatedFreightUsesTheChosenVariantWeightOverTheProductOne() {
        // DROP-675: dos colores del mismo producto pueden pesar muy distinto; estimar con el peso del
        // producto da un porte que no es el que se pagará.
        ProductEntity p = product();
        SupplierEntity s = supplier();
        p.setSupplier(s);
        p.setWeightGrams(200);
        p.setBasePrice(BigDecimal.ONE);
        ProductVariantEntity v = new ProductVariantEntity();
        v.setId(UUID.randomUUID());
        v.setPackageWeightGrams(4000);
        p.getVariants().add(v);
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
        when(priceTierRepository.findByProductIdOrderByMinQtyAsc(p.getId())).thenReturn(List.of());
        when(currencyService.toUsd(any(), anyString())).thenReturn(BigDecimal.ONE);
        when(marginService.apply(any(), any(), any()))
                .thenReturn(new MarginService.PriceWithMargin(BigDecimal.ONE, new BigDecimal("2"), null, null));
        when(rateRepository.findBySupplier_IdAndCountryCodeAndActiveTrue(s.getId(), "ES"))
                .thenReturn(List.of(rate(s, 0, 100, null, null)));
        currencyIdentity();

        MarginEstimate est = controller.marginEstimate(p.getId(), "es", 1, v.getId());

        assertThat(est.shipping()).isEqualByComparingTo("4.00"); // 4 kg x 1,00
    }

    @Test
    void estimatingTheMarginOfAMissingProductReturnsNotFound() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.marginEstimate(id, "ES", 1, null)).isInstanceOf(NotFoundException.class);
    }

    /* ==================== histórico de precio ==================== */

    @Test
    void theHistoryIsLimitedToOneYearAndDatedInUniversalTime() {
        // Calcular la ventana con la zona de la máquina haría que el mismo "últimos N días" devolviera un
        // día más o menos según dónde corriera el servidor.
        UUID id = UUID.randomUUID();
        ProductHistoryEntity h = ProductHistoryEntity.builder().snapshotDate(LocalDate.of(2026, Month.JANUARY, 5))
                .priceUsdCents(1999).stock(7).build();
        when(historyRepository.findByProduct_IdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(eq(id), any()))
                .thenReturn(List.of(h));

        List<HistoryPoint> points = controller.priceHistory(id, 5000);

        ArgumentCaptor<LocalDate> from = ArgumentCaptor.forClass(LocalDate.class);
        verify(historyRepository).findByProduct_IdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(eq(id),
                from.capture());
        assertThat(from.getValue()).isEqualTo(LocalDate.now(ZoneOffset.UTC).minusDays(365));
        assertThat(points).hasSize(1);
        assertThat(points.get(0).price()).isEqualByComparingTo("19.99");
        assertThat(points.get(0).stock()).isEqualTo(7);
    }

    /* ==================== sugerencias ==================== */

    @Test
    void anEmptySearchDoesNotQueryTheCatalog() {
        assertThat(controller.suggest("   ", "es", 10)).isEmpty();
        assertThat(controller.suggest(null, "es", 10)).isEmpty();
        verify(productRepository, never()).findVisibleByStatus(any(), any());
    }

    @Test
    void theSuggestionUsesTheRequestedLanguageElseChinese() {
        ProductEntity withTranslation = product();
        withTranslation.setSlug("chaqueta-roja");
        withTranslation.setTitleZh("红夹克");
        ProductTranslationEntity t = new ProductTranslationEntity();
        t.setLanguage("es");
        t.setTitle("Chaqueta roja");
        withTranslation.getTranslations().add(t);
        ProductEntity withoutTranslation = product();
        withoutTranslation.setSlug("chaqueta-azul");
        withoutTranslation.setTitleZh("蓝夹克");
        when(productRepository.findVisibleByStatus(eq(ProductStatus.ACTIVE), any()))
                .thenReturn(new PageImpl<>(List.of(withTranslation, withoutTranslation)));

        List<SuggestionView> s = controller.suggest("chaqueta", "es", 10);

        assertThat(s).extracting(SuggestionView::text).containsExactly("Chaqueta roja", "蓝夹克");
        assertThat(s).allMatch(x -> "product".equals(x.type()));
    }

    @Test
    void theSuggestionAlsoMatchesByExternalIdAndRespectsTheLimit() {
        ProductEntity a = product();
        a.setExternalId("OFFER-9911");
        a.setTitleZh("A");
        ProductEntity b = product();
        b.setExternalId("OFFER-9912");
        b.setTitleZh("B");
        when(productRepository.findVisibleByStatus(eq(ProductStatus.ACTIVE), any()))
                .thenReturn(new PageImpl<>(List.of(a, b)));

        assertThat(controller.suggest("offer-99", "es", 1)).hasSize(1);
    }

    /* ==================== atributos y etiquetas ==================== */

    @Test
    void attributeKeysAreSortedByUsageDescending() {
        // El recuento y el orden los hace la base: aquí no se traen filas a memoria.
        when(attributeRepository.countByKey()).thenReturn(List.of(new AttributeKeyView("color", 2)));

        assertThat(controller.attributeKeys()).containsExactly(new AttributeKeyView("color", 2));
        verify(attributeRepository, never()).findAll();
    }

    @Test
    void theTagIsPagedInTheDbWithACapForGuests() {
        ProductEntity active = product();
        when(productRepository.findVisibleByTag(ProductStatus.ACTIVE, "oferta", PageRequest.of(0, 24)))
                .thenReturn(List.of(active));
        ProductSummaryView view = summary(active.getId());
        when(productMapper.toSummary(any(), anyString())).thenReturn(view);

        assertThat(controller.productsByTag("oferta", "es", 5000)).hasSize(1);
    }

    /* ==================== emparejado de variantes ==================== */

    @Test
    void theVariantMatchesByAllRequestedOptionsIgnoringCase() {
        UUID productId = UUID.randomUUID();
        VariantView redM = new VariantView(UUID.randomUUID(), "S1", null, "Roja M", BigDecimal.ONE, 5, null,
                Map.of("color", "Rojo", "talla", "M"), true);
        VariantView redL = new VariantView(UUID.randomUUID(), "S2", null, "Roja L", BigDecimal.ONE, 5, null,
                Map.of("color", "Rojo", "talla", "L"), true);
        when(storefrontRead.variantsForProduct(productId)).thenReturn(List.of(redM, redL));

        assertThat(controller.variantMatch(productId, Map.of("color", "rojo", "talla", "m"))).containsExactly(redM);
        assertThat(controller.variantMatch(productId, Map.of("color", "rojo"))).hasSize(2);
        assertThat(controller.variantMatch(productId, Map.of("color", "verde"))).isEmpty();
    }

    /* ==================== portada ==================== */

    @Test
    void theHomePageHasFourSectionsAndOnlyCategoriesWithProducts() {
        // DROP-269: una categoría vacía en "destacadas" lleva a una parrilla en blanco.
        ProductSummaryView v = summary(UUID.randomUUID());
        when(catalogUseCase.listBestsellers(isNull(), any(), eq("es"))).thenReturn(new PageImpl<>(List.of(v)));
        when(storefrontRead.productList(anyInt(), anyInt(), anyString(), any(), any(), any(), any(), any(),
                anyString())).thenReturn(new PageResponse<>(List.of(v), 0, 8, 1, 1));
        when(productRepository.findVisibleWithVideo(eq(ProductStatus.ACTIVE), any()))
                .thenReturn(new PageImpl<>(List.of()));
        CategoryView empty = new CategoryView(UUID.randomUUID(), "vacia", "Vacía", null, null, 0, null, 0, List.of());
        CategoryView child = new CategoryView(UUID.randomUUID(), "calzado", "Calzado", null, null, 0, null, 30,
                List.of());
        CategoryView root = new CategoryView(UUID.randomUUID(), "moda", "Moda", null, null, 0, null, 5,
                List.of(child, empty));
        when(storefrontRead.categoriesTree("es")).thenReturn(List.of(root));

        HomeSectionsResponse home = controller.homeSections("es", 8);

        assertThat(home.sections()).extracting("code").containsExactly("trending", "newest", "video", "top_selling");
        // Las destacadas se aplanan (subcategorías incluidas) y se ordenan por nº de productos directos.
        assertThat(home.hotCategories()).extracting(CategoryView::slug).containsExactly("calzado", "moda");
    }

    @Test
    void theHomePageNeverAsksForMoreThanTwentyFourProductsPerSection() {
        // El tamaño de página no puede quedar a merced del cliente: una petición con perSection=5000
        // arrastraría el catálogo entero en cada visita a la portada.
        when(catalogUseCase.listBestsellers(isNull(), any(), eq("es"))).thenReturn(new PageImpl<>(List.of()));
        when(storefrontRead.productList(anyInt(), anyInt(), anyString(), any(), any(), any(), any(), any(),
                anyString())).thenReturn(new PageResponse<>(List.of(), 0, 24, 0, 0));
        when(productRepository.findVisibleWithVideo(eq(ProductStatus.ACTIVE), any()))
                .thenReturn(new PageImpl<>(List.of()));
        when(storefrontRead.categoriesTree("es")).thenReturn(List.of());

        controller.homeSections("es", 5000);

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(catalogUseCase).listBestsellers(isNull(), captor.capture(), eq("es"));
        assertThat(captor.getValue().getPageSize()).isEqualTo(24);
    }

    /* ==================== búsqueda por imagen ==================== */

    @Test
    void imageSearchIsDeterministicAndTheUploadedPhotoWinsOverTheUrl() {
        // Sin resultados estables, recargar la misma búsqueda daría una lista distinta cada vez.
        List<ProductEntity> pool = List.of(product(), product(), product());
        when(productRepository.findVisibleByStatus(eq(ProductStatus.ACTIVE), any())).thenReturn(new PageImpl<>(pool));
        when(productMapper.toSummary(any(), anyString()))
                .thenAnswer(inv -> summary(((ProductEntity) inv.getArgument(0)).getId()));

        ImageSearchRequest withBoth = new ImageSearchRequest("BASE64", "https://otra/foto.jpg", 3);
        ImageSearchRequest base64Only = new ImageSearchRequest("BASE64", null, 3);
        List<UUID> first = controller.searchByImage(withBoth, "es").stream().map(r -> r.product().id()).toList();
        List<UUID> repeated = controller.searchByImage(withBoth, "es").stream().map(r -> r.product().id()).toList();
        List<UUID> samePhoto = controller.searchByImage(base64Only, "es").stream().map(r -> r.product().id()).toList();

        assertThat(repeated).isEqualTo(first);
        assertThat(samePhoto).isEqualTo(first);
    }

    @ParameterizedTest
    @ValueSource(ints = {50, 24})
    void imageSearchNeverReturnsMoreThanTwentyFourResults(int orders) {
        List<ProductEntity> pool = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            pool.add(product());
        }
        when(productRepository.findVisibleByStatus(eq(ProductStatus.ACTIVE), any())).thenReturn(new PageImpl<>(pool));
        when(productMapper.toSummary(any(), anyString()))
                .thenAnswer(inv -> summary(((ProductEntity) inv.getArgument(0)).getId()));

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken("yo", "x", List.of()));

        assertThat(controller.searchByImage(new ImageSearchRequest(null, "https://x/y.jpg", orders), "es")).hasSize(24);
    }

    @Test
    void withoutLimitImageSearchReturnsTwelveResultsSortedBySimilarity() {
        List<ProductEntity> pool = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            pool.add(product());
        }
        when(productRepository.findVisibleByStatus(eq(ProductStatus.ACTIVE), any())).thenReturn(new PageImpl<>(pool));
        when(productMapper.toSummary(any(), anyString()))
                .thenAnswer(inv -> summary(((ProductEntity) inv.getArgument(0)).getId()));

        List<ImageSearchResult> res = controller.searchByImage(new ImageSearchRequest(null, null, null), "es");

        assertThat(res).hasSize(12).isSortedAccordingTo((a, b) -> Double.compare(b.score(), a.score()));
    }

    /* ==================== paginación de los más vendidos ==================== */

    @Test
    void bestSellersNeverAskForMoreThanOneHundredPerPage() {
        Page<ProductSummaryView> page = new PageImpl<>(List.of());
        when(catalogUseCase.listBestsellers(isNull(), any(), eq("es"))).thenReturn(page);

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken("yo", "x", List.of()));

        controller.bestsellers(null, 2, 5000, "es");

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(catalogUseCase).listBestsellers(isNull(), captor.capture(), eq("es"));
        assertThat(captor.getValue().getPageSize()).isEqualTo(100);
        assertThat(captor.getValue().getPageNumber()).isEqualTo(2);
    }

    @Test
    void aGuestDoesNotGetPastTheFirstPage() {
        assertThatThrownBy(() -> controller.bestsellers(null, 1, 24, "es"))
                .isInstanceOf(SessionRequiredException.class);
        assertThatThrownBy(() -> controller.newest(1, 24, "es")).isInstanceOf(SessionRequiredException.class);
        verifyNoInteractions(catalogUseCase, storefrontRead);
    }

    @Test
    void guestNewArrivalsAreTrimmedToOneGrid() {
        controller.newest(0, 5000, "es");

        verify(storefrontRead).productList(0, 24, "es", null, null, null, null, null, "newest");
    }

    @Test
    void trendsAreTheBestSellers() {
        // Son la misma consulta: si dejaran de serlo, la portada mostraría dos parrillas contradictorias.
        UUID category = UUID.randomUUID();
        when(catalogUseCase.listBestsellers(eq(category), any(), eq("es")))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));

        assertThat(controller.trending(category, 0, 10, "es")).isNotNull();
        verify(catalogUseCase).listBestsellers(eq(category), any(), eq("es"));
    }

    /* ==================== proyecciones delegadas ==================== */

    @Test
    void sheetProjectionsComeFromTheDetailServiceNotOwnQueries() {
        UUID id = UUID.randomUUID();
        ProductEntity related = product();
        // El doble se construye ANTES del when(): crear un mock dentro de un thenReturn a medio escribir
        // deja a Mockito con un stub sin terminar.
        ProductSummaryView view = summary(related.getId());
        when(productDetailQuery.relatedProducts(id, 4)).thenReturn(List.of(related));
        when(productMapper.toSummary(related, "es")).thenReturn(view);
        when(productDetailQuery.attributes(id, "es")).thenReturn(Map.of("color", "rojo"));
        when(productDetailQuery.tags(id)).thenReturn(List.of("oferta"));

        assertThat(controller.relatedProducts(id, "es", 4)).hasSize(1);
        assertThat(controller.attributes(id, "es")).singleElement()
                .satisfies(a -> assertThat(a.key()).isEqualTo("color"));
        assertThat(controller.tags(id)).containsExactly("oferta");
    }

    @Test
    void theNewArrivalsListExplicitlyAsksForDateOrder() {
        // Si el orden se perdiera, "Novedades" mostraría el mismo contenido que el listado por relevancia.
        when(storefrontRead.productList(0, 12, "es", null, null, null, null, null, "newest"))
                .thenReturn(new PageResponse<>(List.of(), 0, 12, 0, 0));

        assertThat(controller.newest(0, 12, "es")).isNotNull();
        verify(storefrontRead).productList(0, 12, "es", null, null, null, null, null, "newest");
    }

    @Test
    void theSheetPromisesTheSameDutyAsTheCard() {
        // Si la tarjeta del catálogo dijera «sin arancel adicional» y la ficha del mismo producto dijera
        // otra cosa, una de las dos estaría mintiendo. Las dos preguntan al mismo servicio.
        UUID id = UUID.randomUUID();
        ProductDetailView sheet = emptySheet(id);
        UUID group = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheet);
        when(dutyBadges.badgesFor(any(), eq(List.of(id)), any()))
                .thenReturn(Map.of(id, new DutyBadge(0, "0,00 €", group, false)));

        ProductDetailView withDuty = controller.detailBySlug("vestido", "es", List.of(UUID.randomUUID()));

        assertThat(withDuty.extraDutyCents()).isZero();
        assertThat(withDuty.dutyGroupId()).isEqualTo(group);
    }

    /** Una ficha CON todo lo interno puesto, para comprobar qué sale y qué no según quién pregunte. */
    private static ProductDetailView sheetWithSupplierData(UUID id) {
        return new ProductDetailView(id, "vestido", "1688", "993114937459", null, null, "Vestido", null, null, null,
                null, null, null, 1, new BigDecimal("35.50"), "CNY", null, 0, 0, new BigDecimal("33.33"), null,
                "ACTIVE", "https://detail.1688.com/offer/993114937459.html", null, null, List.of(), List.of(),
                List.of(), List.of(), new BigDecimal("4.10"), null, null, null, null, "30,11 €", new BigDecimal("150"),
                "11,43 €", "1,49 €", "2,05 €", new BigDecimal("1.49"), new BigDecimal("8.98"), "8,98 €", "5,00 €",
                // margen de ganancia y precio base: importes internos, como el resto del desglose
                "7,78 €", "23,95 €", new BigDecimal("3.08"), new BigDecimal("2.00"), "3,08 €", "2,00 €", null, null,
                false, null, false, null, null, null, null, null, null, null, false,
                // La tienda pone parte del porte: es PÚBLICO y tiene que sobrevivir a la limpieza.
                true,
                // Servicios de almacén: solo admin, tienen que desaparecer del escaparate.
                new BigDecimal("1.50"), new BigDecimal("0.50"), "0,20 €", "0,07 €");
    }

    /**
     * LA FUGA, y por qué esta prueba existe.
     *
     * <p>Medido contra producción el 8-sep-2026: la ficha pública entregaba a cualquiera —sin sesión
     * siquiera— el enlace exacto a la oferta de origen en 1688, su identificador y el proveedor. Seis de
     * seis fichas comprobadas. La interfaz ocultaba el bloque de administración, pero el JSON viajaba
     * igual: bastaba abrir las herramientas del navegador para saber de qué oferta sale cada producto y
     * comprarla al coste. En una tienda de dropshipping eso es el activo entero.
     */
    @Test
    void thePublicSheetDoesNotRevealTheSupplier() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forAnyone = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forAnyone.sourceUrl()).isNull();
        assertThat(forAnyone.externalId()).isNull();
        assertThat(forAnyone.source()).isNull();
        assertThat(forAnyone.supplier()).isNull();
        assertThat(forAnyone.repurchaseRate()).isNull();
    }

    /**
     * La MISMA fuga, por el endpoint hermano `by-external`, que se quedó SIN la puerta.
     *
     * <p>`detailBySlug` y `detailById` pasan por `paraQuienPregunta`; `detailByExternal` devolvía la
     * ficha cruda del caso de uso. La ruta {@code GET /api/catalog/products/by-external/{source}/{externalId}}
     * es pública, así que cualquiera sin sesión recuperaba proveedor, enlace a 1688, identificador y
     * coste por aquí. Es la regresión de la corrección del 8-sep-2026, reintroducida en el endpoint de
     * al lado: la misma fuga, otra puerta.
     */
    @Test
    void theSheetByExternalOfferDoesNotRevealTheSupplierEither() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductByExternal("1688", "993114937459", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forAnyone = controller.detailByExternal("1688", "993114937459", "es");

        assertThat(forAnyone.sourceUrl()).isNull();
        assertThat(forAnyone.externalId()).isNull();
        assertThat(forAnyone.source()).isNull();
        assertThat(forAnyone.supplier()).isNull();
        assertThat(forAnyone.costUsd()).isNull();
        assertThat(forAnyone.basePrice()).isNull();
    }

    /**
     * Lo que SÍ tiene que llegar: que la tienda pone parte del porte.
     *
     * <p>Va con las pruebas de la fuga porque nace de la misma limpieza y es su contrapeso. Lo que se
     * oculta es CUÁNTO pone la tienda —un importe interno—, no QUE lo pone: eso es una promesa
     * comercial que la tarjeta del catálogo ya anuncia, y si la ficha la perdiera, el producto
     * prometería en el listado algo que al abrirlo desaparece.
     */
    @Test
    void thePublicSheetDoesSayTheShopCoversPartOfTheFreight() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forAnyone = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forAnyone.shippingCovered()).isTrue();
        assertThat(forAnyone.shippingUserCny()).isNull();
        assertThat(forAnyone.shippingUserFormatted()).isNull();
    }

    /* ---------- la dirección de las fotos también delata la oferta (10-dic-2026) ---------- */

    private static final String FROM_1688 = "https://cbu01.alicdn.com/img/ibank/negro.jpg";
    private static final String OURS = "https://img.nx036.com/product-images/media/ab/negro.webp";

    private static ProductDetailView sheetWithPhotos(UUID id) {
        ProductDetailView f = sheetWithSupplierData(id);
        return new ProductDetailView(f.id(), f.slug(), f.source(), f.externalId(), f.supplier(), f.categoryId(),
                f.title(), f.shortDescription(), f.description(), f.titleZh(), f.shortDescriptionZh(),
                f.descriptionZh(), f.brand(), f.moq(), f.basePrice(), f.currency(), f.rating(), f.reviewCount(),
                f.monthlySales(), f.repurchaseRate(), f.trendScore(), f.status(), f.sourceUrl(), f.ingestedAt(),
                f.lastSyncedAt(),
                List.of(new CatalogDtos.ProductImageView(UUID.randomUUID(), 0, "MAIN", FROM_1688, OURS),
                        new CatalogDtos.ProductImageView(UUID.randomUUID(), 1, "GALLERY", FROM_1688, null)),
                List.of(new CatalogDtos.VariantOptionView(UUID.randomUUID(), "颜色", "Color", 0,
                        List.of(new CatalogDtos.VariantValueView(UUID.randomUUID(), "黑", null, "Negro", OURS, FROM_1688,
                                0, Map.of()),
                                new CatalogDtos.VariantValueView(UUID.randomUUID(), "白", null, "Blanco", FROM_1688,
                                        FROM_1688, 1, Map.of())))),
                List.of(new CatalogDtos.VariantView(UUID.randomUUID(), "S1", "Negro", BigDecimal.ONE, "1 €", 5,
                        FROM_1688, Map.of(), true, null, null, null, null)),
                f.priceTiers(), f.costUsd(), f.retailUsd(), f.displayPrice(), f.displayCurrency(), f.displaySymbol(),
                f.displayFormatted(), f.appliedMarginPercent(), f.baseFormatted(), f.margenInternoFormatted(),
                f.shippingFormatted(), f.margenInternoPct(), f.surchargePct(), f.surchargeFormatted(),
                f.gananciaFormatted(), f.margenGananciaFormatted(), f.precioBaseFormatted(), f.shippingUserCny(),
                f.dutyUserEur(), f.shippingUserFormatted(), f.dutyUserFormatted(), f.metaTitle(), f.metaDescription(),
                f.verified(), f.videoUrl(), f.hasVideo(), f.originalFormatted(), f.discountPercent(), f.promotionName(),
                f.compliance(), f.extraDutyCents(), f.extraDutyFormatted(), f.dutyGroupId(), f.dutyCovered(),
                f.shippingCovered(), f.etiquetadoCny(), f.reempaquetadoCny(), f.etiquetadoFormatted(),
                f.reempaquetadoFormatted());
    }

    @Test
    void publicSheetPhotosDoNotPointToTheSupplier() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithPhotos(id));

        ProductDetailView publicOne = controller.detailBySlug("vestido", "es", List.of());

        assertThat(publicOne.toString()).doesNotContain("alicdn");
        // La que aún no está copiada no se publica: no se vería, el proveedor responde 403.
        assertThat(publicOne.images()).hasSize(1);
        // Y no va a nulo: la app móvil exige el campo.
        assertThat(publicOne.images().getFirst().sourceUrl()).isEqualTo(OURS);
        assertThat(publicOne.variantOptions().getFirst().values().getFirst().imageUrl()).isEqualTo(OURS);
        assertThat(publicOne.variantOptions().getFirst().values().get(1).imageUrl()).isNull();
    }

    @Test
    void theAdministratorStillSeesThePhotoSource() {
        authenticateAsAdmin();
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithPhotos(id));

        ProductDetailView forAdmin = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forAdmin.images()).hasSize(2);
        assertThat(forAdmin.images().getFirst().sourceUrl()).isEqualTo(FROM_1688);
    }

    @Test
    void thePhotoListingDoesNotRevealTheSupplier() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.listProductImages(id)).thenReturn(List.of(
                CatalogImageDtoOut.builder().id(id).position(0).role("MAIN").sourceUrl(FROM_1688).cdnUrl(OURS).build(),
                CatalogImageDtoOut.builder().id(id).position(1).role("GALLERY").sourceUrl(FROM_1688).build()));

        assertThat(controller.images(id)).hasSize(1).allSatisfy(f -> assertThat(f.getSourceUrl()).isEqualTo(OURS));

        authenticateAsAdmin();
        assertThat(controller.images(id)).hasSize(2);
    }

    /** Lo guardado en el tramo es el COSTE en yuanes; se entregaba a cualquiera, sin sesión. */
    @Test
    void publicTiersSayWhatIsChargedNotWhatItCosts() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.listProductPriceTiers(id)).thenReturn(List.of(
                CatalogPriceTierDtoOut.builder().minQty(1).unitPrice(new BigDecimal("85.00")).currency("CNY").build()));
        ProductDetailView sheet = mock(ProductDetailView.class);
        when(sheet.priceTiers()).thenReturn(
                List.of(new CatalogDtos.PriceTierView(1, 24, new BigDecimal("53.50"), "USD", "$53.50", null)));
        when(catalogUseCase.getProductById(id, "en")).thenReturn(sheet);

        assertThat(controller.priceTiers(id)).singleElement().satisfies(t -> {
            assertThat(t.getCurrency()).isEqualTo("USD");
            assertThat(t.getUnitPrice()).isEqualByComparingTo("53.50");
        });

        authenticateAsAdmin();
        assertThat(controller.priceTiers(id).getFirst().getUnitPrice()).isEqualByComparingTo("85.00");
    }

    @Test
    void publicVariantsCarryNo1688Id() {
        UUID id = UUID.randomUUID();
        when(storefrontRead.variantsForProduct(id)).thenReturn(List.of(new VariantView(UUID.randomUUID(), "S1",
                "5834043874266", "Roja", BigDecimal.ONE, 5, FROM_1688, Map.of(), true)));

        assertThat(controller.variantsForProduct(id)).singleElement().satisfies(v -> {
            assertThat(v.externalId()).isNull();
            assertThat(v.imageUrl()).isNull();
        });
    }

    /** El título chino pegado en 1688 encuentra la oferta, y la «marca» es la fábrica. */
    @Test
    void thePublicSheetCarriesNothingToSearchTheOfferWith() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView publicOne = controller.detailBySlug("vestido", "es", List.of());

        assertThat(publicOne.brand()).isNull();
        assertThat(publicOne.titleZh()).isNull();
        assertThat(publicOne.shortDescriptionZh()).isNull();
        assertThat(publicOne.descriptionZh()).isNull();
    }

    /** Art. 19 del Reglamento 2023/988: al fabricante hay que nombrarlo en la oferta. */
    @Test
    void theManufacturerStaysInTheLegalBlock() {
        ProductComplianceView withoutManufacturer = new ProductComplianceView(null, null, null, false, List.of(), null);

        assertThat(withoutManufacturer.withManufacturer("Wenzhou Senjiang").manufacturerName())
                .isEqualTo("Wenzhou Senjiang");
        ProductComplianceView withItsOwn = new ProductComplianceView("Otro", null, null, false, List.of(), null);
        assertThat(withItsOwn.withManufacturer("Wenzhou Senjiang").manufacturerName()).isEqualTo("Otro");
    }

    @Test
    void onlyTheAdministratorKnowsWhoWeWorkWith() {
        UUID id = UUID.randomUUID();
        assertThat(controller.suppliers()).isEmpty();
        assertThatThrownBy(() -> controller.supplierDetail(id)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> controller.productsBySupplier(id, 0, 20, "es", null))
                .isInstanceOf(NotFoundException.class);
        verify(storefrontRead, never()).suppliers();

        authenticateAsAdmin();
        controller.suppliers();
        verify(storefrontRead).suppliers();
    }

    /** Y tampoco los importes internos, que el propio record ya declaraba «SOLO ADMIN». */
    @Test
    void thePublicSheetRevealsNeitherCostNorMargin() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forAnyone = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forAnyone.costUsd()).isNull();
        assertThat(forAnyone.appliedMarginPercent()).isNull();
        assertThat(forAnyone.surchargePct()).isNull();
        assertThat(forAnyone.shippingUserCny()).isNull();
        assertThat(forAnyone.dutyUserEur()).isNull();
        assertThat(forAnyone.baseFormatted()).isNull();
        // basePrice es el COSTE del proveedor en CNY, y currency su etiqueta: también son «SOLO ADMIN».
        // El record ya lo declaraba, pero sinDatosInternos los dejaba pasar: nulaba costUsd y no
        // basePrice, así que el coste en yuanes viajaba a cualquier anónimo. Es la misma clase de fuga
        // que el origen, con otra cara.
        assertThat(forAnyone.basePrice()).isNull();
        assertThat(forAnyone.currency()).isNull();
    }

    /** Lo que SÍ es público sigue estando: si se recortara de más, la ficha dejaría de poder pintarse. */
    @Test
    void thePublicSheetKeepsWhatIsSold() {
        UUID id = UUID.randomUUID();
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forAnyone = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forAnyone.id()).isEqualTo(id);
        assertThat(forAnyone.title()).isEqualTo("Vestido");
        assertThat(forAnyone.displayFormatted()).isEqualTo("30,11 €");
        assertThat(forAnyone.status()).isEqualTo("ACTIVE");
    }

    /**
     * Y al ADMIN se le sigue dando todo: es la MISMA ficha que pinta el panel dentro de la página de
     * producto. Recortársela también le dejaría sin el bloque de origen ni el desglose en yuanes.
     */
    @Test
    void theAdministratorIsStillGivenTheSource() {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("jefe", "x",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forAdmin = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forAdmin.sourceUrl()).isEqualTo("https://detail.1688.com/offer/993114937459.html");
        assertThat(forAdmin.externalId()).isEqualTo("993114937459");
        assertThat(forAdmin.surchargePct()).isEqualByComparingTo("8.98");
        // Y el coste del proveedor: lo que se le oculta al resto es justo lo que el admin necesita ver.
        assertThat(forAdmin.basePrice()).isEqualByComparingTo("35.50");
        assertThat(forAdmin.currency()).isEqualTo("CNY");
    }

    /** Un OPERATOR es personal interno, pero no administra el catálogo: tampoco ve el origen. */
    @Test
    void theOperatorDoesNotSeeTheSourceEither() {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("soporte", "x",
                List.of(new SimpleGrantedAuthority("ROLE_OPERATOR"))));
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        assertThat(controller.detailBySlug("vestido", "es", List.of()).sourceUrl()).isNull();
    }

    /**
     * Al REVISOR sí se le da el origen: sin el enlace a la oferta no puede comparar la galería con lo
     * que de verdad vende el proveedor, que es justo su trabajo. Revisar fotos a ciegas no es revisar.
     */
    @Test
    void theReviewerIsGivenTheSourceToCompareThePhotos() {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("revisor", "x",
                List.of(new SimpleGrantedAuthority("ROLE_REVIEWER"))));
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forReviewer = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forReviewer.sourceUrl()).isEqualTo("https://detail.1688.com/offer/993114937459.html");
        assertThat(forReviewer.externalId()).isEqualTo("993114937459");
        assertThat(forReviewer.source()).isEqualTo("1688");
    }

    /**
     * Y NO se le da el dinero. Es la diferencia entre el revisor y el administrador, y es la razón de
     * que haya dos recortes y no un booleano «es personal interno»: con uno solo, abrirle el origen le
     * habría abierto también el coste y el margen.
     */
    @Test
    void theReviewerIsNotGivenThePriceBreakdown() {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("revisor", "x",
                List.of(new SimpleGrantedAuthority("ROLE_REVIEWER"))));
        when(catalogUseCase.getProductBySlug("vestido", "es")).thenReturn(sheetWithSupplierData(id));

        ProductDetailView forReviewer = controller.detailBySlug("vestido", "es", List.of());

        assertThat(forReviewer.costUsd()).isNull();
        assertThat(forReviewer.appliedMarginPercent()).isNull();
        assertThat(forReviewer.surchargePct()).isNull();
        assertThat(forReviewer.baseFormatted()).isNull();
        assertThat(forReviewer.shippingUserCny()).isNull();
        assertThat(forReviewer.dutyUserEur()).isNull();
        // El coste en CNY es dinero: el revisor tampoco lo ve, aunque sí vea el origen.
        assertThat(forReviewer.basePrice()).isNull();
        assertThat(forReviewer.currency()).isNull();
        // Y el precio que ve quien compra sigue ahí: el revisor mira la misma página que el cliente.
        assertThat(forReviewer.displayFormatted()).isEqualTo("30,11 €");
    }

    private static ProductDetailView emptySheet(UUID id) {
        return new ProductDetailView(id, "vestido", null, null, null, null, "Vestido", null, null, null, null, null,
                null, 1, null, null, null, 0, 0, null, null, "ACTIVE", null, null, null, List.of(), List.of(),
                List.of(), List.of(), null, null, null, null, null, null, null, null, null, null, null, null, false,
                null, false);
    }

    @Test
    void theCartDutyFilterUsesALLItsDeclarationLines() {
        // Un carrito de tres productos de tres ternas paga TRES derechos, y lo que no le suma arancel es
        // lo que encaje en cualquiera de los tres. Filtrar por uno solo —que es lo que hacía— le escondía
        // al comprador dos tercios del catálogo que tampoco le habría costado nada.
        UUID inCart = UUID.randomUUID();
        List<CatalogDutyBadgeService.DeclaredLine> threeLines = List.of(
                new CatalogDutyBadgeService.DeclaredLine(UUID.randomUUID(), "CN"),
                new CatalogDutyBadgeService.DeclaredLine(UUID.randomUUID(), "CN"),
                new CatalogDutyBadgeService.DeclaredLine(UUID.randomUUID(), ""));
        when(customsValuation.perArticleFeeUsdCents(any())).thenReturn(300);
        when(dutyBadges.linesOf(List.of(inCart))).thenReturn(threeLines);

        controller.list(0, 20, "es", null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, Boolean.TRUE, List.of(inCart), null, null);

        ArgumentCaptor<ProductListFilters> captor = ArgumentCaptor.forClass(ProductListFilters.class);
        verify(storefrontRead).productListFull(eq(0), eq(20), eq("es"), captor.capture(), isNull(), isNull());
        assertThat(captor.getValue().dutyLines()).extracting(ProductListFilters.DutyLine::groupId)
                .isEqualTo(threeLines.stream().map(CatalogDutyBadgeService.DeclaredLine::groupId).toList());
        assertThat(captor.getValue().dutyLines()).extracting(ProductListFilters.DutyLine::originCountry)
                .as("cada línea lleva SU origen: sin él, productos de otro país sumarían arancel igual")
                .containsExactly("CN", "CN", "");
    }

    @Test
    void outsideTheUnionTheDutyFilterIsIGNORED() {
        // El régimen de 3 EUR es de los 27. En un destino que no cobra derecho por artículo, un enlace
        // compartido —o quedarse el filtro puesto al cambiar de país— dejaría el catálogo recortado por
        // una promesa que allí no significa nada.
        when(customsValuation.perArticleFeeUsdCents(any())).thenReturn(0);

        controller.list(0, 20, "es", null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, UUID.randomUUID(), null, null, null, null);

        ArgumentCaptor<ProductListFilters> captor = ArgumentCaptor.forClass(ProductListFilters.class);
        verify(storefrontRead).productListFull(eq(0), eq(20), eq("es"), captor.capture(), isNull(), isNull());
        assertThat(captor.getValue().dutyLines()).isNull();
    }
}
