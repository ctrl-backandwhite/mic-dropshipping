package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.VariantView;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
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

    private static final String FOREIGN_PHOTO = "https://cbu01.alicdn.com/img/ibank/1.jpg";

    @Mock
    CatalogUseCase catalogUseCase;
    @Mock
    CatalogStorefrontReadService storefrontRead;
    @InjectMocks
    PartnerCatalogController controller;

    @AfterEach
    void withoutSession() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void variantsComeWithoutSupplierIdOrPhoto() {
        UUID id = UUID.randomUUID();
        when(storefrontRead.variantById(id)).thenReturn(
                new VariantView(id, "SKU", "1688-99", "Roja", BigDecimal.TEN, 3, FOREIGN_PHOTO, Map.of(), true));

        VariantView vista = controller.variantDetail(id);

        assertThat(vista.externalId()).isNull();
        assertThat(vista.imageUrl()).isNull();
    }

    @Test
    void listsDoNotPublishThePhotoOnTheSupplierServer() {
        ProductSummaryView fila = new ProductSummaryView(UUID.randomUUID(), "s", "t", FOREIGN_PHOTO, BigDecimal.ONE,
                "CNY", BigDecimal.ONE, 1, 1, BigDecimal.ONE, "ACTIVE", BigDecimal.ONE, BigDecimal.TEN, "EUR", "€",
                "10 €", 1, 1, true);
        when(storefrontRead.productsByCategory("ropa", 0, 20, "es", null))
                .thenReturn(new PageResponse<>(List.of(fila), 0, 20, 1, 1));

        ProductSummaryView vista = controller.productsByCategory("ropa", 0, 20, "es", null).items().get(0);

        assertThat(vista.mainImage()).isNull();
        assertThat(vista.basePrice()).isNull();
        assertThat(vista.priceUsd()).isNull();
        assertThat(vista.displayFormatted()).isEqualTo("10 €");
    }

    @Test
    void suppliersDoNotExistForAPartner() {
        UUID id = UUID.randomUUID();

        assertThat(controller.suppliers()).isEmpty();
        assertThatThrownBy(() -> controller.supplierDetail(id)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> controller.productsBySupplier(id, 0, 20, "es", null))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> controller.detailByExternal("1688", "99", "es")).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(storefrontRead, catalogUseCase);
    }

    @Test
    void anAdminDoesSeeThem() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("jefe", "x",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        UUID id = UUID.randomUUID();
        VariantView complete = new VariantView(id, "SKU", "1688-99", "Roja", BigDecimal.TEN, 3, FOREIGN_PHOTO, Map.of(),
                true);
        when(storefrontRead.variantById(id)).thenReturn(complete);

        assertThat(controller.variantDetail(id)).isEqualTo(complete);
    }
}
