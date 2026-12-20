package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductImageEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.ProductMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.SupplierMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductMapperTest {

    private SupplierMapper supplierMapper;
    private CurrencyRateService currencyService;
    private MarginService marginService;
    private PricingService pricingService;
    private ProductMapper productMapper;

    @BeforeEach
    void setup() {
        supplierMapper = mock(SupplierMapper.class);

        // CurrencyRateService stub: pass-through (no actual conversion)
        currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        // MarginService stub: no margin applied
        marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(inv -> new MarginService.PriceWithMargin(inv.getArgument(0), inv.getArgument(0), null,
                        BigDecimal.ZERO));

        CustomsValuationService aduanas = mock(CustomsValuationService.class);
        lenient().when(aduanas.perArticleFeeUsdCents(any())).thenReturn(0);
        pricingService = new PricingService(currencyService, sinPromociones(), marginService, aduanas,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class));

        productMapper = new ProductMapper(supplierMapper, pricingService, currencyService, marginService,
                mock(com.nexaplatform.dropshipping.application.service.EuComplianceService.class));
    }

    @Test
    void summary_picks_es_title_when_available() {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").titleZh("中文标题")
                .basePrice(new BigDecimal("9.99")).currency("CNY").monthlySales(10).build();
        ProductTranslationEntity tr = ProductTranslationEntity.builder().product(p).language("es").title("Título")
                .build();
        p.setTranslations(new ArrayList<>());
        p.getTranslations().add(tr);
        p.setImages(new ArrayList<>());

        var view = productMapper.toSummary(p, "es");
        assertThat(view.title()).isEqualTo("Título");
        // Sin sesión de admin NO se devuelve el coste del proveedor: `basePrice` es lo que se paga en CNY,
        // la base sobre la que se aplica el margen, y publicarlo junto al precio final deja calcular la
        // ganancia exacta. El listado lo enviaba a todo el mundo mientras la ficha ya lo filtraba.
        assertThat(view.basePrice()).as("el coste del proveedor no puede viajar a un no-admin").isNull();
        assertThat(view.currency()).as("la etiqueta CNY delata el coste igual que el importe").isNull();
    }

    @Test
    void summary_expone_el_coste_solo_cuando_quien_pregunta_es_admin() {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").titleZh("中文标题")
                .basePrice(new BigDecimal("9.99")).currency("CNY").monthlySales(10).build();
        p.setTranslations(new ArrayList<>());
        p.setImages(new ArrayList<>());

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("admin", "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {
            var view = productMapper.toSummary(p, "es");
            assertThat(view.basePrice()).isEqualByComparingTo("9.99");
            assertThat(view.currency()).isEqualTo("CNY");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void summary_falls_back_to_zh_when_translation_missing() {
        ProductEntity p = ProductEntity.builder().titleZh("Fallback ZH").basePrice(new BigDecimal("1")).build();
        p.setTranslations(new ArrayList<>());
        p.setImages(new ArrayList<>());
        var view = productMapper.toSummary(p, "en");
        assertThat(view.title()).isEqualTo("Fallback ZH");
    }

    @Test
    void image_url_prefers_cdn_over_source() {
        ProductEntity p = ProductEntity.builder().titleZh("p").basePrice(new BigDecimal("1")).build();
        ProductImageEntity img = ProductImageEntity.builder().sourceUrl("https://cbu01.alicdn.com/x.jpg")
                .cdnUrl("https://cdn.nexadrop.io/x.webp").position(0).build();
        p.setImages(new ArrayList<>(java.util.List.of(img)));
        p.setTranslations(new ArrayList<>());
        var view = productMapper.toSummary(p, "es");
        assertThat(view.mainImage()).isEqualTo("https://cdn.nexadrop.io/x.webp");
    }

    @Test
    void image_url_falls_back_to_source_when_cdn_blank() {
        ProductEntity p = ProductEntity.builder().titleZh("p").basePrice(new BigDecimal("1")).build();
        ProductImageEntity img = ProductImageEntity.builder().sourceUrl("https://cbu01.alicdn.com/x.jpg").cdnUrl("")
                .position(0).build();
        p.setImages(new ArrayList<>(java.util.List.of(img)));
        p.setTranslations(new ArrayList<>());
        var view = productMapper.toSummary(p, "es");
        assertThat(view.mainImage()).isEqualTo("https://cbu01.alicdn.com/x.jpg");
    }

    @Test
    void summary_lleva_los_paises_del_producto_ordenados_y_nunca_nulos() {
        ProductEntity con = ProductEntity.builder().titleZh("p").basePrice(new BigDecimal("1")).build();
        con.setTranslations(new ArrayList<>());
        con.setImages(new ArrayList<>());
        con.getStockCountries().addAll(List.of("ES", "CN"));
        ProductEntity sin = ProductEntity.builder().titleZh("q").basePrice(new BigDecimal("1")).build();
        sin.setTranslations(new ArrayList<>());
        sin.setImages(new ArrayList<>());

        assertThat(productMapper.toSummary(con, "es").stockCountries()).containsExactly("CN", "ES");
        // Sin país, lista vacía y no nulo: el front no tiene que distinguir ausente de vacío.
        assertThat(productMapper.toSummary(sin, "es").stockCountries()).isNotNull().isEmpty();
    }

    @Test
    void summary_conserva_los_paises_aunque_se_decore_con_arancel_o_porte() {
        // `withDuty` y `withShippingCovered` reconstruyen el record: si olvidasen el campo, el listado
        // perdería los países justo en las páginas que llevan el distintivo de arancel.
        ProductEntity p = ProductEntity.builder().titleZh("p").basePrice(new BigDecimal("1")).build();
        p.setTranslations(new ArrayList<>());
        p.setImages(new ArrayList<>());
        p.getStockCountries().add("ES");

        var view = productMapper.toSummary(p, "es").withDuty(100, "1 €", java.util.UUID.randomUUID(), true)
                .withShippingCovered(true);

        assertThat(view.stockCountries()).containsExactly("ES");
    }

    @Test
    void ficha_lleva_los_paises_y_sobrevive_a_los_recortes_publicos() {
        // Es un dato PÚBLICO: la ficha del escaparate (sinDatosInternos) y la del revisor (sinImportesInternos) lo
        // conservan. Si el recorte copiase el record sin él, la web nunca enseñaría «Está en…».
        ProductEntity p = ProductEntity.builder().titleZh("p").basePrice(new BigDecimal("1")).build();
        p.setTranslations(new ArrayList<>());
        p.setImages(new ArrayList<>());
        p.getStockCountries().addAll(List.of("ES", "CN"));

        var ficha = productMapper.toDetail(p, "es", null);

        assertThat(ficha.stockCountries()).containsExactly("CN", "ES");
        assertThat(ficha.sinDatosInternos().stockCountries()).containsExactly("CN", "ES");
        assertThat(ficha.sinImportesInternos().stockCountries()).containsExactly("CN", "ES");
        assertThat(ficha.withDuty(null, null, null, false).stockCountries()).containsExactly("CN", "ES");
    }

    /**
     * Motor de promociones que no rebaja nada: estas pruebas miden el pipeline de precio (coste →
     * margen → divisa), no las rebajas, y una promoción activa cambiaría todos los importes esperados.
     */
    private static PromotionService sinPromociones() {
        PromotionService p = mock(PromotionService.class);
        lenient().when(p.applyAutomatic(any(), any(), any())).thenAnswer(inv -> {
            java.math.BigDecimal precio = inv.getArgument(1);
            return new PromotionService.Discounted(precio, precio, java.math.BigDecimal.ZERO, null, null);
        });
        return p;
    }
}
