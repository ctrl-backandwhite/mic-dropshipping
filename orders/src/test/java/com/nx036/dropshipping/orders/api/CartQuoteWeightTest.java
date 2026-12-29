package com.nx036.dropshipping.orders.api;

import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteItemIn;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CartQuoteOut;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.storefront.api.controller.StorefrontCatalogController;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import com.nx036.dropshipping.storefront.application.port.CartMath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * El peso que se le enseña al comprador en el carrito.
 *
 * <p>Es el peso <b>neto de la variante</b> —lo que pesa el artículo, no lo que factura el transportista—
 * y sale del dato real de 1688. <b>Nunca de un respaldo inventado</b>: el backend tiene un 500 g por
 * defecto para poder cotizar un envío, pero enseñárselo al cliente como el peso de su compra sería darle
 * un número que nadie ha medido. Hoy el 15 % de las variantes no lo tiene, así que este caso no es raro:
 * es uno de cada siete.
 *
 * <p>Cuando falta, la línea lo dice y el total se enseña como parcial. Un total que suma en silencio solo
 * lo que conoce es peor que no darlo: el comprador cree que ese es el peso de su paquete.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CartQuoteWeightTest {

    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID VARIANT = UUID.randomUUID();

    @Mock
    ProductRepository productRepository;
    @Mock
    PricingService pricingService;
    /** Sin escalera de cantidades: esta clase mide el PESO y un tramo no la afecta. */
    @Mock
    ProductPriceTierRepository priceTierRepository;
    @Mock
    CurrencyRateService currencyService;
    @Mock
    CartMath cartMath;
    @Mock
    CatalogStorefrontReadService storefrontRead;

    @InjectMocks
    StorefrontCatalogController controller;

    @BeforeEach
    void anyPrice() {
        when(pricingService.displayCurrencyCode()).thenReturn("EUR");
        when(pricingService.displayCurrencySymbol()).thenReturn("€");
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(
                new PricedAmount(new BigDecimal("1.00"), new BigDecimal("10.00"), new BigDecimal("10.00"), "EUR", "€",
                        "10,00 €", null, null, new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.ZERO, "", "", ""));
        when(cartMath.lineSubtotal(any(), anyInt(), any(), anyString())).thenReturn(new BigDecimal("10.00"));
        when(currencyService.formatDisplay(any(), anyString())).thenReturn("10,00 €");
    }

    @Test
    void weightIsTheVariantNETTimesTheQuantity() {
        catalogWith(product(500, variant(320)));

        CartQuoteOut q = controller.cartQuote(List.of(new CartQuoteItemIn(PRODUCT, VARIANT, 3)));

        assertThat(q.items()).singleElement().extracting(l -> l.weightGrams()).isEqualTo(320);
        assertThat(q.totalWeightGrams()).isEqualTo(960);
        assertThat(q.weightIncomplete()).isFalse();
    }

    @Test
    void withoutVariantWeightThePRODUCTWeightIsUsed() {
        // Sigue siendo un peso declarado en 1688, solo que de la ficha y no del SKU. Es dato real.
        catalogWith(product(500, variant(null)));

        CartQuoteOut q = controller.cartQuote(List.of(new CartQuoteItemIn(PRODUCT, VARIANT, 2)));

        assertThat(q.items()).singleElement().extracting(l -> l.weightGrams()).isEqualTo(500);
        assertThat(q.totalWeightGrams()).isEqualTo(1000);
    }

    @Test
    void withNEITHERWeightTheLineSaysSoAndTheTOTALIsIncomplete() {
        // El caso que hay que hacer visible: nada de 500 g de respaldo, nada de sumar en silencio.
        catalogWith(product(null, variant(null)));

        CartQuoteOut q = controller.cartQuote(List.of(new CartQuoteItemIn(PRODUCT, VARIANT, 2)));

        assertThat(q.items()).singleElement().extracting(l -> l.weightGrams()).isNull();
        assertThat(q.totalWeightGrams()).isZero();
        assertThat(q.weightIncomplete()).isTrue();
    }

    @Test
    void theTotalAddsWhatIsKnownAndWarnsSomethingIsMissing() {
        // Un carrito mixto: lo que se sabe se suma, lo que no se declara como incompleto. Así el «desde
        // 640 g» de la pantalla es cierto y el comprador ve que hay un dato pendiente.
        UUID other = UUID.randomUUID();
        ProductEntity withWeight = product(null, variant(320));
        ProductEntity withoutWeight = ProductEntity.builder().weightGrams(null).variants(List.of()).build();
        withoutWeight.setId(other);
        when(productRepository.findById(PRODUCT)).thenReturn(Optional.of(withWeight));
        when(productRepository.findById(other)).thenReturn(Optional.of(withoutWeight));

        CartQuoteOut q = controller
                .cartQuote(List.of(new CartQuoteItemIn(PRODUCT, VARIANT, 2), new CartQuoteItemIn(other, null, 1)));

        assertThat(q.totalWeightGrams()).isEqualTo(640);
        assertThat(q.weightIncomplete()).isTrue();
    }

    @Test
    void aZEROWeightCountsAsMissing() {
        // En la base el «sin peso» es NULL, pero un cero colado por una carga vieja no puede pasar por
        // peso real: un artículo no pesa cero gramos.
        catalogWith(product(0, variant(0)));

        CartQuoteOut q = controller.cartQuote(List.of(new CartQuoteItemIn(PRODUCT, VARIANT, 1)));

        assertThat(q.items()).singleElement().extracting(l -> l.weightGrams()).isNull();
        assertThat(q.weightIncomplete()).isTrue();
    }

    @Test
    void anEmptyCartFlagsNothingAsIncomplete() {
        CartQuoteOut q = controller.cartQuote(List.of());

        assertThat(q.totalWeightGrams()).isZero();
        assertThat(q.weightIncomplete()).isFalse();
    }

    private void catalogWith(ProductEntity p) {
        when(productRepository.findById(PRODUCT)).thenReturn(Optional.of(p));
    }

    private static ProductVariantEntity variant(Integer netWeight) {
        ProductVariantEntity v = ProductVariantEntity.builder().weightGrams(netWeight).build();
        v.setId(VARIANT);
        return v;
    }

    private static ProductEntity product(Integer netWeight, ProductVariantEntity v) {
        ProductEntity p = ProductEntity.builder().weightGrams(netWeight).variants(List.of(v)).build();
        p.setId(PRODUCT);
        return p;
    }
}
