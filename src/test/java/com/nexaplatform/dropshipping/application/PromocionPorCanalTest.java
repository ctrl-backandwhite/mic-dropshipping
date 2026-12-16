package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.LivePromotionView;
import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.mapper.CatalogStorefrontReadService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.service.PromotionService.CouponCheck;
import com.nexaplatform.dropshipping.application.service.PromotionService.Discounted;
import com.nexaplatform.dropshipping.application.service.PromotionShowcaseService;
import com.nexaplatform.dropshipping.domain.enums.PromotionAudience;
import com.nexaplatform.dropshipping.domain.enums.PromotionKind;
import com.nexaplatform.dropshipping.domain.enums.PromotionScope;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentClientHolder;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cada promoción va a la web, a la app o a ambas (decisión del titular, 16-dic-2026).
 *
 * <p>Qué se rompería en producción: una rebaja pensada solo para la app se vería también en la web (o al revés), o un
 * cupón de la app se canjearía en la web, y el titular no tendría forma de dirigir una campaña a un canal.
 */
class PromocionPorCanalTest {

    private static final BigDecimal PRECIO = new BigDecimal("100.00");

    private final PromotionRepository promotionRepository = mock(PromotionRepository.class);
    private final PromotionTargetRepository targetRepository = mock(PromotionTargetRepository.class);
    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final PromotionRedemptionRepository redemptionRepository = mock(PromotionRedemptionRepository.class);

    private PromotionService servicio() {
        return new PromotionService(promotionRepository, targetRepository, categoryRepository, redemptionRepository,
                null);
    }

    @AfterEach
    void limpiar() {
        PaymentClientHolder.clear();
    }

    private static PromotionEntity rebaja(String nombre, PromotionAudience audiencia) {
        return PromotionEntity.builder().id(UUID.randomUUID()).name(nombre).kind(PromotionKind.SEASONAL)
                .scope(PromotionScope.ALL).percentOff(new BigDecimal("30")).audience(audiencia).active(true)
                .createdAt(Instant.now()).build();
    }

    private static ProductEntity producto() {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        return p;
    }

    private Discounted precioEn(String cliente, PromotionAudience audiencia) {
        PaymentClientHolder.set(cliente);
        when(promotionRepository.findLive(any())).thenReturn(List.of(rebaja("Solo un canal", audiencia)));
        return servicio().applyAutomatic(producto(), PRECIO, null);
    }

    @Test
    @DisplayName("una rebaja solo para la app no rebaja en la web y sí en la app")
    void rebajaDeLaApp() {
        assertThat(precioEn(null, PromotionAudience.APP).applies()).isFalse();
        assertThat(precioEn("mobile", PromotionAudience.APP).finalAmount()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("una rebaja solo para la web rebaja en la web y no en la app")
    void rebajaDeLaWeb() {
        assertThat(precioEn(null, PromotionAudience.WEB).finalAmount()).isEqualByComparingTo("70.00");
        assertThat(precioEn("mobile", PromotionAudience.WEB).applies()).isFalse();
    }

    @Test
    @DisplayName("una rebaja para ambos rebaja en la web y en la app")
    void rebajaParaAmbos() {
        assertThat(precioEn(null, PromotionAudience.BOTH).finalAmount()).isEqualByComparingTo("70.00");
        assertThat(precioEn("mobile", PromotionAudience.BOTH).finalAmount()).isEqualByComparingTo("70.00");
    }

    private CouponCheck comprobar(String cliente, PromotionAudience audiencia) {
        PaymentClientHolder.set(cliente);
        PromotionEntity cupon = rebaja("Cupón", audiencia);
        cupon.setKind(PromotionKind.COUPON);
        cupon.setCode("SOLOWEB");
        when(promotionRepository.findByCodeIgnoreCase("SOLOWEB")).thenReturn(Optional.of(cupon));
        return servicio().checkCoupon("SOLOWEB", UUID.randomUUID(), 10_000);
    }

    @Test
    @DisplayName("un cupón de la web se rechaza en la app, con el motivo")
    void cuponWebRechazadoEnLaApp() {
        CouponCheck check = comprobar("mobile", PromotionAudience.WEB);

        assertThat(check.valid()).isFalse();
        assertThat(check.reason()).isEqualTo("Este cupón no es válido en la app");
        assertThat(comprobar(null, PromotionAudience.WEB).valid()).isTrue();
    }

    @Test
    @DisplayName("un cupón de la app se rechaza en la web, con el motivo")
    void cuponAppRechazadoEnLaWeb() {
        CouponCheck check = comprobar(null, PromotionAudience.APP);

        assertThat(check.valid()).isFalse();
        assertThat(check.reason()).isEqualTo("Este cupón no es válido en la web");
        assertThat(comprobar("mobile", PromotionAudience.APP).valid()).isTrue();
    }

    @Test
    @DisplayName("un cupón para ambos vale en los dos canales")
    void cuponParaAmbos() {
        assertThat(comprobar(null, PromotionAudience.BOTH).valid()).isTrue();
        assertThat(comprobar("mobile", PromotionAudience.BOTH).valid()).isTrue();
    }

    private List<LivePromotionView> cartel(String cliente, PromotionAudience... audiencias) {
        PaymentClientHolder.set(cliente);
        CatalogStorefrontReadService lectura = mock(CatalogStorefrontReadService.class);
        when(lectura.productList(anyInt(), anyInt(), anyString(), any(), any(), any(), any(), any(), anyString()))
                .thenReturn(new PageResponse<ProductSummaryView>(List.of(), 0, 0, 0, 1));
        List<PromotionEntity> todas = new java.util.ArrayList<>();
        for (PromotionAudience a : audiencias) {
            todas.add(rebaja("Para " + a, a));
        }
        when(promotionRepository.findAll()).thenReturn(todas);
        return new PromotionShowcaseService(promotionRepository, targetRepository, lectura).live("es");
    }

    @Test
    @DisplayName("el cartel de la portada enseña solo las rebajas que alcanzan al cliente")
    void cartelPorCliente() {
        assertThat(cartel(null, PromotionAudience.WEB, PromotionAudience.APP, PromotionAudience.BOTH))
                .extracting(LivePromotionView::name).containsExactlyInAnyOrder("Para WEB", "Para BOTH");
        assertThat(cartel("mobile", PromotionAudience.WEB, PromotionAudience.APP, PromotionAudience.BOTH))
                .extracting(LivePromotionView::name).containsExactlyInAnyOrder("Para APP", "Para BOTH");
    }

    @Test
    @DisplayName("el filtro de «ver los productos» de una rebaja de otro canal no existe para este cliente")
    void filtroDeOtroCanal() {
        PromotionEntity deLaApp = rebaja("Solo app", PromotionAudience.APP);
        deLaApp.setScope(PromotionScope.PRODUCT);
        when(promotionRepository.findById(deLaApp.getId())).thenReturn(Optional.of(deLaApp));

        assertThat(servicio().reachFilter(deLaApp.getId())).isEmpty();
    }
}
