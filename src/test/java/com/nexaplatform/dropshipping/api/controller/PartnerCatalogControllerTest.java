package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.VariantView;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.api.mapper.CatalogStorefrontReadService;
import com.nexaplatform.dropshipping.application.usecase.CatalogUseCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Una clave de socio la saca cualquiera: por esa API no puede salir nada del proveedor. */
@ExtendWith(MockitoExtension.class)
class PartnerCatalogControllerTest {

    private static final String FOTO_AJENA = "https://cbu01.alicdn.com/img/ibank/1.jpg";

    @Mock
    CatalogUseCase catalogUseCase;
    @Mock
    CatalogStorefrontReadService storefrontRead;
    @InjectMocks
    PartnerCatalogController controller;

    @AfterEach
    void sinSesion() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void lasVariantesSalenSinIdentificadorNiFotoDelProveedor() {
        UUID id = UUID.randomUUID();
        when(storefrontRead.variantById(id)).thenReturn(
                new VariantView(id, "SKU", "1688-99", "Roja", BigDecimal.TEN, 3, FOTO_AJENA, Map.of(), true));

        VariantView vista = controller.variantDetail(id);

        assertThat(vista.externalId()).isNull();
        assertThat(vista.imageUrl()).isNull();
    }

    @Test
    void losListadosNoPublicanLaFotoEnElServidorDelProveedor() {
        ProductSummaryView fila = new ProductSummaryView(UUID.randomUUID(), "s", "t", FOTO_AJENA, BigDecimal.ONE, "CNY",
                BigDecimal.ONE, 1, 1, BigDecimal.ONE, "ACTIVE", BigDecimal.ONE, BigDecimal.TEN, "EUR", "€", "10 €", 1,
                1, true);
        when(storefrontRead.productsByCategory("ropa", 0, 20, "es", null))
                .thenReturn(new PageResponse<>(List.of(fila), 0, 20, 1, 1));

        ProductSummaryView vista = controller.productsByCategory("ropa", 0, 20, "es", null).items().get(0);

        assertThat(vista.mainImage()).isNull();
        assertThat(vista.basePrice()).isNull();
        assertThat(vista.priceUsd()).isNull();
        assertThat(vista.displayFormatted()).isEqualTo("10 €");
    }

    @Test
    void losProveedoresNoExistenParaUnSocio() {
        UUID id = UUID.randomUUID();

        assertThat(controller.suppliers()).isEmpty();
        assertThatThrownBy(() -> controller.supplierDetail(id)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> controller.productsBySupplier(id, 0, 20, "es", null))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> controller.detailByExternal("1688", "99", "es")).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(storefrontRead, catalogUseCase);
    }

    @Test
    void unAdministradorSiLosVe() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("jefe", "x",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        UUID id = UUID.randomUUID();
        VariantView completa = new VariantView(id, "SKU", "1688-99", "Roja", BigDecimal.TEN, 3, FOTO_AJENA, Map.of(),
                true);
        when(storefrontRead.variantById(id)).thenReturn(completa);

        assertThat(controller.variantDetail(id)).isEqualTo(completa);
    }
}
