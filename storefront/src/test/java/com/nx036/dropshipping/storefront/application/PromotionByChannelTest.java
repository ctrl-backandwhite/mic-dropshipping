package com.nx036.dropshipping.storefront.application;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.LivePromotionView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.infrastructure.integration.payment.PaymentClientHolder;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.pricing.application.service.PromotionService.CouponCheck;
import com.nx036.dropshipping.pricing.application.service.PromotionService.Discounted;
import com.nx036.dropshipping.pricing.domain.enums.CouponMessage;
import com.nx036.dropshipping.pricing.domain.enums.PromotionAudience;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
import com.nx036.dropshipping.storefront.api.mapper.CatalogStorefrontReadService;
import com.nx036.dropshipping.storefront.application.service.PromotionShowcaseService;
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
class PromotionByChannelTest {

    private static final BigDecimal PRICE = new BigDecimal("100.00");

    private final PromotionRepository promotionRepository = mock(PromotionRepository.class);
    private final PromotionTargetRepository targetRepository = mock(PromotionTargetRepository.class);
    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final PromotionRedemptionRepository redemptionRepository = mock(PromotionRedemptionRepository.class);

    private PromotionService service() {
        return new PromotionService(promotionRepository, targetRepository, categoryRepository, redemptionRepository,
                null);
    }

    @AfterEach
    void clear() {
        PaymentClientHolder.clear();
    }

    private static PromotionEntity discount(String name, PromotionAudience audience) {
        return PromotionEntity.builder().id(UUID.randomUUID()).name(name).kind(PromotionKind.SEASONAL)
                .scope(PromotionScope.ALL).percentOff(new BigDecimal("30")).audience(audience).active(true)
                .createdAt(Instant.now()).build();
    }

    private static ProductEntity producto() {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        return p;
    }

    private Discounted priceOn(String client, PromotionAudience audience) {
        PaymentClientHolder.set(client);
        when(promotionRepository.findLive(any())).thenReturn(List.of(discount("Solo un canal", audience)));
        return service().applyAutomatic(producto(), PRICE, null);
    }

    @Test
    @DisplayName("una rebaja solo para la app no rebaja en la web y sí en la app")
    void appDiscount() {
        assertThat(priceOn(null, PromotionAudience.APP).applies()).isFalse();
        assertThat(priceOn("mobile", PromotionAudience.APP).finalAmount()).isEqualByComparingTo("70.00");
    }

    @Test
    @DisplayName("una rebaja solo para la web rebaja en la web y no en la app")
    void webDiscount() {
        assertThat(priceOn(null, PromotionAudience.WEB).finalAmount()).isEqualByComparingTo("70.00");
        assertThat(priceOn("mobile", PromotionAudience.WEB).applies()).isFalse();
    }

    @Test
    @DisplayName("una rebaja para ambos rebaja en la web y en la app")
    void discountForBoth() {
        assertThat(priceOn(null, PromotionAudience.BOTH).finalAmount()).isEqualByComparingTo("70.00");
        assertThat(priceOn("mobile", PromotionAudience.BOTH).finalAmount()).isEqualByComparingTo("70.00");
    }

    private CouponCheck check(String client, PromotionAudience audience) {
        PaymentClientHolder.set(client);
        PromotionEntity coupon = discount("Cupón", audience);
        coupon.setKind(PromotionKind.COUPON);
        coupon.setCode("SOLOWEB");
        when(promotionRepository.findByCodeIgnoreCase("SOLOWEB")).thenReturn(Optional.of(coupon));
        return service().checkCoupon("SOLOWEB", UUID.randomUUID(), 10_000);
    }

    @Test
    @DisplayName("un cupón de la web se rechaza en la app, con el motivo")
    void webCouponRejectedOnTheApp() {
        CouponCheck check = check("mobile", PromotionAudience.WEB);

        assertThat(check.valid()).isFalse();
        assertThat(check.reason()).isEqualTo(CouponMessage.COUPON_NOT_FOR_APP.of("es"));
        assertThat(check(null, PromotionAudience.WEB).valid()).isTrue();
    }

    @Test
    @DisplayName("un cupón de la app se rechaza en la web, con el motivo")
    void appCouponRejectedOnTheWeb() {
        CouponCheck check = check(null, PromotionAudience.APP);

        assertThat(check.valid()).isFalse();
        assertThat(check.reason()).isEqualTo(CouponMessage.COUPON_NOT_FOR_WEB.of("es"));
        assertThat(check("mobile", PromotionAudience.APP).valid()).isTrue();
    }

    @Test
    @DisplayName("un cupón para ambos vale en los dos canales")
    void couponForBoth() {
        assertThat(check(null, PromotionAudience.BOTH).valid()).isTrue();
        assertThat(check("mobile", PromotionAudience.BOTH).valid()).isTrue();
    }

    private List<LivePromotionView> cartel(String client, PromotionAudience... audiences) {
        PaymentClientHolder.set(client);
        CatalogStorefrontReadService reading = mock(CatalogStorefrontReadService.class);
        when(reading.productList(anyInt(), anyInt(), anyString(), any(), any(), any(), any(), any(), anyString()))
                .thenReturn(new PageResponse<ProductSummaryView>(List.of(), 0, 0, 0, 1));
        List<PromotionEntity> allOnes = new java.util.ArrayList<>();
        for (PromotionAudience a : audiences) {
            allOnes.add(discount("Para " + a, a));
        }
        when(promotionRepository.findAll()).thenReturn(allOnes);
        return new PromotionShowcaseService(promotionRepository, targetRepository, reading).live("es");
    }

    @Test
    @DisplayName("el cartel de la portada enseña solo las rebajas que alcanzan al cliente")
    void bannerPerClient() {
        assertThat(cartel(null, PromotionAudience.WEB, PromotionAudience.APP, PromotionAudience.BOTH))
                .extracting(LivePromotionView::name).containsExactlyInAnyOrder("Para WEB", "Para BOTH");
        assertThat(cartel("mobile", PromotionAudience.WEB, PromotionAudience.APP, PromotionAudience.BOTH))
                .extracting(LivePromotionView::name).containsExactlyInAnyOrder("Para APP", "Para BOTH");
    }

    @Test
    @DisplayName("el filtro de «ver los productos» de una rebaja de otro canal no existe para este cliente")
    void filterOfAnotherChannel() {
        PromotionEntity deLaApp = discount("Solo app", PromotionAudience.APP);
        deLaApp.setScope(PromotionScope.PRODUCT);
        when(promotionRepository.findById(deLaApp.getId())).thenReturn(Optional.of(deLaApp));

        assertThat(service().reachFilter(deLaApp.getId())).isEmpty();
    }
}
