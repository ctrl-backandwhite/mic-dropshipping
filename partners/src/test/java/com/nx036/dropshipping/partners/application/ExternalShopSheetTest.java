package com.nx036.dropshipping.partners.application;

import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.currency.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nx036.dropshipping.partners.application.service.ExternalShopSheet;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Lo que se publica en la tienda de un cliente. Hasta esta prueba salían el COSTE en yuanes, el título chino,
 * la fábrica como «vendor» y las fotos del proveedor, y también productos retirados.
 */
@ExtendWith(MockitoExtension.class)
class ExternalShopSheetTest {

    @Mock
    ProductRepository productRepository;
    @Mock
    PricingService pricingService;
    @Mock
    CurrencyRateService currencyRateService;
    @InjectMocks
    ExternalShopSheet sheets;

    private final UUID id = UUID.randomUUID();

    @Test
    void theIntegrationChannelSalePriceIsPublishedInTheShopCurrency() {
        ProductEntity product = product(ProductStatus.ACTIVE, text("es", "Camisa", "Lino"));
        currency("MXN");
        List<String> context = new ArrayList<>();
        PricedAmount price = mock(PricedAmount.class);
        when(price.displayAmount()).thenReturn(new BigDecimal("350.00"));
        when(pricingService.priceFor(product, (ProductVariantEntity) null)).thenAnswer(inv -> {
            context.add(CurrencyHolder.get() + " " + PricingCountryHolder.get() + " " + PricingChannelHolder.get());
            return price;
        });

        ExternalShopSheet.ProductSheet sheet = sheets.prepare(id, "es", "mx", "MXN");

        assertThat(sheet.data().price()).isEqualByComparingTo("350.00");
        assertThat(sheet.data().title()).isEqualTo("Camisa");
        assertThat(context).containsExactly("MXN MX INTEGRATION");
        assertThat(PricingChannelHolder.get()).isEqualTo(PriceRuleChannel.STOREFRONT);
        assertThat(PricingCountryHolder.get()).isNull();
    }

    @Test
    void theDescriptionCarriesNoSupplierAddress() {
        ProductEntity product = product(ProductStatus.ACTIVE, text("es", "Camisa",
                "<p>Lino</p><img src=\"https://cbu01.alicdn.com/a.jpg\"> ver https://detail.1688.com/offer/1.html"));
        withPrice(product);

        assertThat(sheets.prepare(id, "es", "ES", "EUR").data().description()).contains("<p>Lino</p>")
                .doesNotContain("alicdn").doesNotContain("1688");
    }

    @Test
    void withoutTranslationOrEnglishTheChineseTextIsNotPublished() {
        product(ProductStatus.ACTIVE, text("zh", "衬衫", "描述"));

        ExternalShopSheet.ProductSheet sheet = sheets.prepare(id, "fr", "FR", "EUR");

        assertThat(sheet.data()).isNull();
        assertThat(sheet.error()).contains("traduit");
    }

    @Test
    void aWithdrawnProductIsNotPublished() {
        product(ProductStatus.PAUSED, text("es", "Camisa", "Lino"));

        ExternalShopSheet.ProductSheet sheet = sheets.prepare(id, "es", "ES", "EUR");

        assertThat(sheet.data()).isNull();
        assertThat(sheet.error()).contains("no está disponible");
    }

    @Test
    void withACurrencyWeCannotConvertNoPriceIsPublished() {
        product(ProductStatus.ACTIVE, text("es", "Camisa", "Lino"));
        when(currencyRateService.find("XAU")).thenReturn(Optional.empty());

        ExternalShopSheet.ProductSheet sheet = sheets.prepare(id, "es", "ES", "XAU");

        assertThat(sheet.data()).isNull();
        assertThat(sheet.error()).contains("XAU");
    }

    private void currency(String codeText) {
        CurrencyRateEntity rate = mock(CurrencyRateEntity.class);
        when(rate.isActive()).thenReturn(true);
        when(currencyRateService.find(codeText)).thenReturn(Optional.of(rate));
    }

    private void withPrice(ProductEntity product) {
        currency("EUR");
        PricedAmount price = mock(PricedAmount.class);
        when(price.displayAmount()).thenReturn(BigDecimal.TEN);
        when(pricingService.priceFor(product, (ProductVariantEntity) null)).thenReturn(price);
    }

    private ProductEntity product(ProductStatus status, ProductTranslationEntity text) {
        ProductEntity p = new ProductEntity();
        p.setStatus(status);
        p.setTitleZh("衬衫");
        p.setBrand("Fábrica");
        p.setBasePrice(new BigDecimal("12.00"));
        p.setTranslations(new ArrayList<>(List.of(text)));
        when(productRepository.findById(id)).thenReturn(Optional.of(p));
        return p;
    }

    private static ProductTranslationEntity text(String lang, String title, String description) {
        ProductTranslationEntity t = new ProductTranslationEntity();
        t.setLanguage(lang);
        t.setTitle(title);
        t.setDescription(description);
        return t;
    }
}
