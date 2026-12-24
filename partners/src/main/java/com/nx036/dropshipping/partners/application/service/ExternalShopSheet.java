package com.nx036.dropshipping.partners.application.service;

import com.nx036.dropshipping.catalog.application.service.SupplierImage;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.currency.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopProductData;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prepara lo que se publica en la tienda de un cliente: precio de VENTA del canal de integración, textos en su
 * idioma y nada del proveedor.
 *
 * <p>Se llama dentro de una transacción (recorre traducciones y variantes) y devuelve datos sueltos, para que
 * la llamada a la tienda se haga fuera.
 */
@Service
@RequiredArgsConstructor
public class ExternalShopSheet {

    private static final Pattern IMAGE = Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DIRECCION = Pattern.compile("(?:https?:)?//[^\\s\"'<>]+");

    private final ProductRepository productRepository;
    private final PricingService pricingService;
    private final CurrencyRateService currencyRateService;

    /** La ficha lista para publicar, o el motivo por el que no se publica, ya en el idioma del cliente. */
    public record ProductSheet(ShopProductData data, String error) {
    }

    public ProductSheet prepare(UUID productId, String language, String country, String shopCurrency) {
        String lang = Languages.shortened(language);
        ProductEntity product = productRepository.findById(productId).orElse(null);
        if (product == null || product.getStatus() != ProductStatus.ACTIVE
                || (product.getCategory() != null && !product.getCategory().isActive())) {
            return new ProductSheet(null, ErrorCode.SHOP_PRODUCT_NOT_AVAILABLE.of(lang));
        }
        ProductTranslationEntity text = translation(product, lang).or(() -> fallbackTranslation(product, lang))
                .orElse(null);
        if (text == null) {
            return new ProductSheet(null, ErrorCode.SHOP_PRODUCT_NOT_TRANSLATED.of(lang));
        }
        BigDecimal price = salePrice(product, country, shopCurrency);
        if (price == null) {
            return new ProductSheet(null, ErrorCode.SHOP_PRICE_UNAVAILABLE.of(lang, shopCurrency));
        }
        return new ProductSheet(new ShopProductData(text.getTitle(), withoutSupplier(text.getDescription()),
                withoutSupplier(text.getShortDescription()), price), null);
    }

    private static Optional<ProductTranslationEntity> translation(ProductEntity product, String lang) {
        return product.getTranslations().stream()
                .filter(t -> lang.equalsIgnoreCase(t.getLanguage()) && t.getTitle() != null && !t.getTitle().isBlank())
                .filter(t -> "zh".equals(lang) || !hasChinese(t.getTitle())).findFirst();
    }

    /** Inglés como reserva; nunca el título chino, que es el del proveedor. */
    private static Optional<ProductTranslationEntity> fallbackTranslation(ProductEntity product, String lang) {
        return "en".equals(lang) ? Optional.empty() : translation(product, "en");
    }

    private static boolean hasChinese(String text) {
        return text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
    }

    private static String withoutSupplier(String text) {
        if (text == null) {
            return "";
        }
        String withoutPhotos = IMAGE.matcher(text)
                .replaceAll(m -> SupplierImage.es(m.group()) ? "" : Matcher.quoteReplacement(m.group()));
        return DIRECCION.matcher(withoutPhotos)
                .replaceAll(m -> SupplierImage.es(m.group()) ? "" : Matcher.quoteReplacement(m.group()));
    }

    /**
     * El mismo cálculo que el escaparate, con el canal de integración, el país del cliente y la divisa de su
     * tienda. Sin la caché de precios, y dejando el contexto como estaba.
     */
    private BigDecimal salePrice(ProductEntity product, String country, String shopCurrency) {
        String currency = shopCurrency == null ? "" : shopCurrency.trim().toUpperCase(Locale.ROOT);
        if (currencyRateService.find(currency).filter(CurrencyRateEntity::isActive).isEmpty()) {
            return null;
        }
        String previousCurrency = CurrencyHolder.get();
        String previousCountry = PricingCountryHolder.get();
        PriceRuleChannel previousChannel = PricingChannelHolder.get();
        try {
            CurrencyHolder.set(currency);
            PricingCountryHolder.set(country);
            PricingChannelHolder.set(PriceRuleChannel.INTEGRATION);
            BigDecimal price = pricingService.priceFor(product, null).displayAmount();
            return price != null && price.signum() > 0 ? price : null;
        } finally {
            CurrencyHolder.set(previousCurrency);
            PricingCountryHolder.set(previousCountry);
            PricingChannelHolder.set(previousChannel);
        }
    }
}
