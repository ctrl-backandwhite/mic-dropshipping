package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.Idiomas;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.domain.enums.ProductStatus;
import com.nx036.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.infrastructure.integration.shop.ShopProductData;
import com.nx036.dropshipping.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.infrastructure.persistence.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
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
public class FichaParaTiendaExterna {

    private static final Pattern IMAGEN = Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DIRECCION = Pattern.compile("(?:https?:)?//[^\\s\"'<>]+");

    private final ProductRepository productRepository;
    private final PricingService pricingService;
    private final CurrencyRateService currencyRateService;

    /** La ficha lista para publicar, o el motivo por el que no se publica, ya en el idioma del cliente. */
    public record Ficha(ShopProductData datos, String error) {
    }

    public Ficha preparar(UUID productId, String language, String country, String shopCurrency) {
        String lang = Idiomas.corto(language);
        ProductEntity product = productRepository.findById(productId).orElse(null);
        if (product == null || product.getStatus() != ProductStatus.ACTIVE
                || (product.getCategory() != null && !product.getCategory().isActive())) {
            return new Ficha(null, ErrorCode.SHOP_PRODUCT_NOT_AVAILABLE.of(lang));
        }
        ProductTranslationEntity texto = traduccion(product, lang).or(() -> traduccionDeReserva(product, lang))
                .orElse(null);
        if (texto == null) {
            return new Ficha(null, ErrorCode.SHOP_PRODUCT_NOT_TRANSLATED.of(lang));
        }
        BigDecimal precio = precioDeVenta(product, country, shopCurrency);
        if (precio == null) {
            return new Ficha(null, ErrorCode.localize(ErrorCode.SHOP_PRICE_UNAVAILABLE.name(), lang,
                    List.of(String.valueOf(shopCurrency))));
        }
        return new Ficha(new ShopProductData(texto.getTitle(), sinProveedor(texto.getDescription()),
                sinProveedor(texto.getShortDescription()), precio), null);
    }

    private static Optional<ProductTranslationEntity> traduccion(ProductEntity product, String lang) {
        return product.getTranslations().stream()
                .filter(t -> lang.equalsIgnoreCase(t.getLanguage()) && t.getTitle() != null && !t.getTitle().isBlank())
                .filter(t -> "zh".equals(lang) || !llevaChino(t.getTitle())).findFirst();
    }

    /** Inglés como reserva; nunca el título chino, que es el del proveedor. */
    private static Optional<ProductTranslationEntity> traduccionDeReserva(ProductEntity product, String lang) {
        return "en".equals(lang) ? Optional.empty() : traduccion(product, "en");
    }

    private static boolean llevaChino(String texto) {
        return texto.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
    }

    private static String sinProveedor(String texto) {
        if (texto == null) {
            return "";
        }
        String sinFotos = IMAGEN.matcher(texto)
                .replaceAll(m -> ImagenDelProveedor.es(m.group()) ? "" : Matcher.quoteReplacement(m.group()));
        return DIRECCION.matcher(sinFotos)
                .replaceAll(m -> ImagenDelProveedor.es(m.group()) ? "" : Matcher.quoteReplacement(m.group()));
    }

    /**
     * El mismo cálculo que el escaparate, con el canal de integración, el país del cliente y la divisa de su
     * tienda. Sin la caché de precios, y dejando el contexto como estaba.
     */
    private BigDecimal precioDeVenta(ProductEntity product, String country, String shopCurrency) {
        String divisa = shopCurrency == null ? "" : shopCurrency.trim().toUpperCase(Locale.ROOT);
        if (currencyRateService.find(divisa).filter(CurrencyRateEntity::isActive).isEmpty()) {
            return null;
        }
        String divisaAnterior = CurrencyHolder.get();
        String paisAnterior = PricingCountryHolder.get();
        PriceRuleChannel canalAnterior = PricingChannelHolder.get();
        try {
            CurrencyHolder.set(divisa);
            PricingCountryHolder.set(country);
            PricingChannelHolder.set(PriceRuleChannel.INTEGRATION);
            BigDecimal precio = pricingService.priceFor(product, null).displayAmount();
            return precio != null && precio.signum() > 0 ? precio : null;
        } finally {
            CurrencyHolder.set(divisaAnterior);
            PricingCountryHolder.set(paisAnterior);
            PricingChannelHolder.set(canalAnterior);
        }
    }
}
