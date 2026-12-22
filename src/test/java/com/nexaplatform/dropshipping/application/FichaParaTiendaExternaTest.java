package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.FichaParaTiendaExterna;
import com.nexaplatform.dropshipping.application.service.PricingChannelHolder;
import com.nexaplatform.dropshipping.application.service.PricingCountryHolder;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.domain.enums.PriceRuleChannel;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyHolder;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
class FichaParaTiendaExternaTest {

    @Mock
    ProductRepository productRepository;
    @Mock
    PricingService pricingService;
    @Mock
    CurrencyRateService currencyRateService;
    @InjectMocks
    FichaParaTiendaExterna fichas;

    private final UUID id = UUID.randomUUID();

    @Test
    void sePublicaElPrecioDeVentaDelCanalDeIntegracionEnLaDivisaDeLaTienda() {
        ProductEntity producto = producto(ProductStatus.ACTIVE, texto("es", "Camisa", "Lino"));
        divisa("MXN");
        List<String> contexto = new ArrayList<>();
        PricingService.PricedAmount precio = mock(PricingService.PricedAmount.class);
        when(precio.displayAmount()).thenReturn(new BigDecimal("350.00"));
        when(pricingService.priceFor(producto, (ProductVariantEntity) null)).thenAnswer(inv -> {
            contexto.add(CurrencyHolder.get() + " " + PricingCountryHolder.get() + " " + PricingChannelHolder.get());
            return precio;
        });

        FichaParaTiendaExterna.Ficha ficha = fichas.preparar(id, "es", "mx", "MXN");

        assertThat(ficha.datos().price()).isEqualByComparingTo("350.00");
        assertThat(ficha.datos().title()).isEqualTo("Camisa");
        assertThat(contexto).containsExactly("MXN MX INTEGRATION");
        assertThat(PricingChannelHolder.get()).isEqualTo(PriceRuleChannel.STOREFRONT);
        assertThat(PricingCountryHolder.get()).isNull();
    }

    @Test
    void laDescripcionNoLlevaNingunaDireccionDelProveedor() {
        ProductEntity producto = producto(ProductStatus.ACTIVE, texto("es", "Camisa",
                "<p>Lino</p><img src=\"https://cbu01.alicdn.com/a.jpg\"> ver https://detail.1688.com/offer/1.html"));
        conPrecio(producto);

        assertThat(fichas.preparar(id, "es", "ES", "EUR").datos().description()).contains("<p>Lino</p>")
                .doesNotContain("alicdn").doesNotContain("1688");
    }

    @Test
    void sinTraduccionNiInglesNoSePublicaElTextoEnChino() {
        producto(ProductStatus.ACTIVE, texto("zh", "衬衫", "描述"));

        FichaParaTiendaExterna.Ficha ficha = fichas.preparar(id, "fr", "FR", "EUR");

        assertThat(ficha.datos()).isNull();
        assertThat(ficha.error()).contains("traduit");
    }

    @Test
    void unProductoRetiradoNoSePublica() {
        producto(ProductStatus.PAUSED, texto("es", "Camisa", "Lino"));

        FichaParaTiendaExterna.Ficha ficha = fichas.preparar(id, "es", "ES", "EUR");

        assertThat(ficha.datos()).isNull();
        assertThat(ficha.error()).contains("no está disponible");
    }

    @Test
    void conUnaDivisaQueNoSabemosConvertirNoSePublicaNingunPrecio() {
        producto(ProductStatus.ACTIVE, texto("es", "Camisa", "Lino"));
        when(currencyRateService.find("XAU")).thenReturn(Optional.empty());

        FichaParaTiendaExterna.Ficha ficha = fichas.preparar(id, "es", "ES", "XAU");

        assertThat(ficha.datos()).isNull();
        assertThat(ficha.error()).contains("XAU");
    }

    private void divisa(String codigo) {
        CurrencyRateEntity tasa = mock(CurrencyRateEntity.class);
        when(tasa.isActive()).thenReturn(true);
        when(currencyRateService.find(codigo)).thenReturn(Optional.of(tasa));
    }

    private void conPrecio(ProductEntity producto) {
        divisa("EUR");
        PricingService.PricedAmount precio = mock(PricingService.PricedAmount.class);
        when(precio.displayAmount()).thenReturn(BigDecimal.TEN);
        when(pricingService.priceFor(producto, (ProductVariantEntity) null)).thenReturn(precio);
    }

    private ProductEntity producto(ProductStatus status, ProductTranslationEntity texto) {
        ProductEntity p = new ProductEntity();
        p.setStatus(status);
        p.setTitleZh("衬衫");
        p.setBrand("Fábrica");
        p.setBasePrice(new BigDecimal("12.00"));
        p.setTranslations(new ArrayList<>(List.of(texto)));
        when(productRepository.findById(id)).thenReturn(Optional.of(p));
        return p;
    }

    private static ProductTranslationEntity texto(String lang, String title, String description) {
        ProductTranslationEntity t = new ProductTranslationEntity();
        t.setLanguage(lang);
        t.setTitle(title);
        t.setDescription(description);
        return t;
    }
}
