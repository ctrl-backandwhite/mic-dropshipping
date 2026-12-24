package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.pricing.application.service.PromotionService.Discounted;
import com.nx036.dropshipping.pricing.domain.enums.CouponMessage;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionRedemptionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionTargetEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PromotionServiceTest {

    @Mock
    PromotionRepository promotionRepository;
    @Mock
    PromotionTargetRepository targetRepository;
    @Mock
    CategoryRepository categoryRepository;
    @Mock
    PromotionRedemptionRepository redemptionRepository;

    @InjectMocks
    PromotionService service;

    private static final BigDecimal PRICE = new BigDecimal("100.00");

    private static PromotionEntity promo(String name, String percent, PromotionScope scope, PromotionKind kind) {
        return PromotionEntity.builder().id(UUID.randomUUID()).name(name).percentOff(new BigDecimal(percent))
                .scope(scope).kind(kind).active(true).createdAt(Instant.now()).build();
    }

    private static ProductEntity product(UUID categoryId) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        if (categoryId != null) {
            CategoryEntity c = new CategoryEntity();
            c.setId(categoryId);
            p.setCategory(c);
        }
        return p;
    }

    private void live(PromotionEntity... promos) {
        when(promotionRepository.findLive(any())).thenReturn(List.of(promos));
    }

    // ─────────────────────── descuento básico ───────────────────────

    @Test
    void aGlobalDiscountDeductsThePercentageAndAnnouncesIt() {
        live(promo("Rebajas de invierno", "30", PromotionScope.ALL, PromotionKind.SEASONAL));

        Discounted d = service.applyAutomatic(product(null), PRICE, null);

        assertThat(d.applies()).isTrue();
        assertThat(d.finalAmount()).isEqualByComparingTo("70.00");
        assertThat(d.percentOff()).isEqualByComparingTo("30");
        assertThat(d.promotionName()).isEqualTo("Rebajas de invierno");
    }

    @Test
    void withoutPromotionsThePriceIsUntouched() {
        live();

        Discounted d = service.applyAutomatic(product(null), PRICE, null);

        assertThat(d.applies()).isFalse();
        assertThat(d.finalAmount()).isEqualByComparingTo(PRICE);
    }

    @Test
    void aFixedAmountDiscountSubtractsThatAmount() {
        PromotionEntity p = PromotionEntity.builder().id(UUID.randomUUID()).name("5 € menos").amountOffCents(500)
                .scope(PromotionScope.ALL).kind(PromotionKind.FLASH).active(true).createdAt(Instant.now()).build();
        live(p);

        assertThat(service.applyAutomatic(product(null), PRICE, null).finalAmount()).isEqualByComparingTo("95.00");
    }

    // ─────────────────────── regla 1: gana la mayor, no se acumulan ───────────────────────

    @Test
    void withTwoApplicableDiscountsTheBiggestOneWins() {
        live(promo("Invierno", "20", PromotionScope.ALL, PromotionKind.SEASONAL),
                promo("Liquidación", "45", PromotionScope.ALL, PromotionKind.CLEARANCE));

        Discounted d = service.applyAutomatic(product(null), PRICE, null);

        // 45%, NO 20+45 ni encadenado: se aplica una sola.
        assertThat(d.finalAmount()).isEqualByComparingTo("55.00");
        assertThat(d.promotionName()).isEqualTo("Liquidación");
    }

    // ─────────────────────── regla 2: nunca por debajo de coste ───────────────────────

    @Test
    void theCostFloorTrimsTheDiscountThatWouldSellAtALoss() {
        live(promo("Liquidación total", "80", PromotionScope.ALL, PromotionKind.CLEARANCE));

        // Coste + envío = 60. Un 80% dejaría el precio en 20: por debajo, cada venta pierde dinero.
        Discounted d = service.applyAutomatic(product(null), PRICE, new BigDecimal("60.00"));

        assertThat(d.finalAmount()).isEqualByComparingTo("60.00");
        // Y se anuncia el descuento REAL (40%), no el nominal del 80%.
        assertThat(d.percentOff()).isEqualByComparingTo("40");
    }

    @Test
    void ifTheFloorEatsTheWholeDiscountNoneIsAnnounced() {
        live(promo("Imposible", "30", PromotionScope.ALL, PromotionKind.SEASONAL));

        // El suelo ya está por encima del precio: no hay rebaja posible.
        Discounted d = service.applyAutomatic(product(null), PRICE, new BigDecimal("120.00"));

        assertThat(d.applies()).isFalse();
        assertThat(d.finalAmount()).isEqualByComparingTo(PRICE);
    }

    @Test
    void theFloorAppliesAfterChoosingTheBestPromotion() {
        // Si el suelo se aplicara ANTES, la del 80% quedaría recortada a 60 y perdería frente a la del
        // 30% (que da 70). Elegir primero y recortar después conserva la más ventajosa.
        live(promo("Suave", "30", PromotionScope.ALL, PromotionKind.SEASONAL),
                promo("Agresiva", "80", PromotionScope.ALL, PromotionKind.CLEARANCE));

        Discounted d = service.applyAutomatic(product(null), PRICE, new BigDecimal("60.00"));

        assertThat(d.promotionName()).isEqualTo("Agresiva");
        assertThat(d.finalAmount()).isEqualByComparingTo("60.00");
    }

    // ─────────────────────── regla 3: alcance ───────────────────────

    @Test
    void aProductDiscountOnlyReachesThatProduct() {
        ProductEntity inside = product(null);
        ProductEntity outside = product(null);
        PromotionEntity p = promo("Solo este", "50", PromotionScope.PRODUCT, PromotionKind.FLASH);
        live(p);
        when(targetRepository.findByPromotionId(p.getId())).thenReturn(
                List.of(PromotionTargetEntity.builder().promotionId(p.getId()).productId(inside.getId()).build()));

        assertThat(service.applyAutomatic(inside, PRICE, null).applies()).isTrue();
        assertThat(service.applyAutomatic(outside, PRICE, null).applies()).isFalse();
    }

    @Test
    void aCategoryDiscountAlsoReachesSubcategories() {
        // Rebajar «Ropa de mujer» tiene que alcanzar a «Vestidos», que cuelga de ella: si no, habría
        // que listar cada subcategoría a mano y las nuevas se quedarían fuera sin que nadie lo note.
        UUID parent = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        CategoryEntity parentEntity = new CategoryEntity();
        parentEntity.setId(parent);
        CategoryEntity sub = new CategoryEntity();
        sub.setId(child);
        sub.setParent(parentEntity);
        when(categoryRepository.findById(child)).thenReturn(Optional.of(sub));
        when(categoryRepository.findById(parent)).thenReturn(Optional.of(parentEntity));

        PromotionEntity p = promo("Ropa de mujer -25%", "25", PromotionScope.CATEGORY, PromotionKind.SEASONAL);
        live(p);
        when(targetRepository.findByPromotionId(p.getId()))
                .thenReturn(List.of(PromotionTargetEntity.builder().promotionId(p.getId()).categoryId(parent).build()));

        assertThat(service.applyAutomatic(product(child), PRICE, null).applies()).isTrue();
    }

    @Test
    void aCategoryDiscountDoesNotReachAnotherBranch() {
        UUID target = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        CategoryEntity other = new CategoryEntity();
        other.setId(foreign);
        when(categoryRepository.findById(foreign)).thenReturn(Optional.of(other));

        PromotionEntity p = promo("Calzado", "30", PromotionScope.CATEGORY, PromotionKind.SEASONAL);
        live(p);
        when(targetRepository.findByPromotionId(p.getId()))
                .thenReturn(List.of(PromotionTargetEntity.builder().promotionId(p.getId()).categoryId(target).build()));

        assertThat(service.applyAutomatic(product(foreign), PRICE, null).applies()).isFalse();
    }

    // ─────────────────────── vigencia ───────────────────────

    @Test
    void anExpiredOrFuturePromotionIsNotLive() {
        Instant now = Instant.now();
        PromotionEntity expired = promo("Verano pasado", "30", PromotionScope.ALL, PromotionKind.SEASONAL);
        expired.setEndsAt(now.minus(1, ChronoUnit.DAYS));
        PromotionEntity future = promo("Black Friday", "40", PromotionScope.ALL, PromotionKind.SEASONAL);
        future.setStartsAt(now.plus(30, ChronoUnit.DAYS));

        assertThat(expired.isLiveAt(now)).isFalse();
        assertThat(future.isLiveAt(now)).isFalse();
    }

    @Test
    void aDisabledPromotionIsNotAppliedEvenIfWithinDates() {
        PromotionEntity p = promo("Pausada", "30", PromotionScope.ALL, PromotionKind.SEASONAL);
        p.setActive(false);

        assertThat(p.isLiveAt(Instant.now())).isFalse();
    }

    @Test
    void anExhaustedCouponStopsBeingLive() {
        PromotionEntity p = promo("SOLO100", "20", PromotionScope.ALL, PromotionKind.COUPON);
        p.setMaxUses(100);
        p.setUsedCount(100);

        assertThat(p.isLiveAt(Instant.now())).isFalse();
    }

    @Test
    void aValidityOpenOnBothSidesIsLive() {
        assertThat(promo("Permanente", "10", PromotionScope.ALL, PromotionKind.SEASONAL).isLiveAt(Instant.now()))
                .isTrue();
    }

    // ─────────────────────── cupones ───────────────────────

    @Test
    void theCouponIsResolvedByCodeIgnoringCase() {
        PromotionEntity p = promo("VERANO25", "25", PromotionScope.ALL, PromotionKind.COUPON);
        p.setCode("VERANO25");
        when(promotionRepository.findByCodeIgnoreCase("verano25")).thenReturn(Optional.of(p));

        assertThat(service.findLiveCoupon("verano25")).isPresent();
    }

    @Test
    void anEmptyCodeResolvesNoCoupon() {
        assertThat(service.findLiveCoupon("  ")).isEmpty();
        assertThat(service.findLiveCoupon(null)).isEmpty();
    }

    @Test
    void couponsDoNotDiscountTheStorefront() {
        // Un cupón visible en el catálogo rebajaría el precio de toda la tienda sin que nadie lo canjee.
        live(promo("CUPON30", "30", PromotionScope.ALL, PromotionKind.COUPON));

        assertThat(service.applyAutomatic(product(null), PRICE, null).applies()).isFalse();
    }

    @Test
    void onlyAutomaticPromotionsAnnounceThemselves() {
        assertThat(PromotionKind.SEASONAL.isAutomatic()).isTrue();
        assertThat(PromotionKind.FLASH.isAutomatic()).isTrue();
        assertThat(PromotionKind.CLEARANCE.isAutomatic()).isTrue();
        assertThat(PromotionKind.COUPON.isAutomatic()).isFalse();
        assertThat(PromotionKind.REFERRAL.isAutomatic()).isFalse();
    }

    // ─────────────────────── condiciones de canje del cupón ───────────────────────

    private PromotionEntity coupon(String code) {
        PromotionEntity p = promo(code, "20", PromotionScope.ALL, PromotionKind.COUPON);
        p.setCode(code);
        when(promotionRepository.findByCodeIgnoreCase(code)).thenReturn(Optional.of(p));
        return p;
    }

    @Test
    void aNonexistentCodeSaysSoInsteadOfAGenericError() {
        when(promotionRepository.findByCodeIgnoreCase("NADA")).thenReturn(Optional.empty());

        PromotionService.CouponCheck c = service.checkCoupon("NADA", UUID.randomUUID(), 10_00);

        assertThat(c.valid()).isFalse();
        assertThat(c.reason()).isEqualTo(CouponMessage.COUPON_NOT_FOUND.of("es"));
    }

    @Test
    void anExpiredCouponSaysItExpired() {
        PromotionEntity p = coupon("VIEJO");
        p.setEndsAt(Instant.now().minus(1, ChronoUnit.DAYS));

        assertThat(service.checkCoupon("VIEJO", UUID.randomUUID(), 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_EXPIRED.of("es"));
    }

    @Test
    void aFutureCouponSaysItHasNotStartedYet() {
        PromotionEntity p = coupon("PRONTO");
        p.setStartsAt(Instant.now().plus(2, ChronoUnit.DAYS));

        assertThat(service.checkCoupon("PRONTO", UUID.randomUUID(), 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_NOT_STARTED.of("es"));
    }

    @Test
    void aGloballyExhaustedCouponIsNotRedeemed() {
        PromotionEntity p = coupon("AGOTADO");
        p.setMaxUses(50);
        p.setUsedCount(50);

        assertThat(service.checkCoupon("AGOTADO", UUID.randomUUID(), 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_EXHAUSTED.of("es"));
    }

    @Test
    void aPersonalCouponOnlyWorksForItsOwner() {
        UUID owner = UUID.randomUUID();
        PromotionEntity p = coupon("SOLOTUYO");
        p.setUserId(owner);

        assertThat(service.checkCoupon("SOLOTUYO", UUID.randomUUID(), 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_NOT_FOR_ACCOUNT.of("es"));
        assertThat(service.checkCoupon("SOLOTUYO", owner, 10_00).valid()).isTrue();
    }

    @Test
    void thePerPersonCapStopsOneUserFromExhaustingTheCoupon() {
        // Sin este tope, un cupón de 100 usos se lo lleva entero quien lo publique en un foro.
        UUID who = UUID.randomUUID();
        PromotionEntity p = coupon("UNAVEZ");
        p.setMaxUsesPerUser(1);
        when(redemptionRepository.countByPromotionIdAndUserId(p.getId(), who)).thenReturn(1L);

        assertThat(service.checkCoupon("UNAVEZ", who, 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_ALREADY_USED.of("es"));
    }

    @Test
    void theMinimumOrderIsReportedWithItsAmount() {
        PromotionEntity p = coupon("MIN50");
        p.setMinOrderCents(50_00);

        assertThat(service.checkCoupon("MIN50", UUID.randomUUID(), 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_MINIMUM_ORDER.of("es", "50.00"));
    }

    @Test
    void aPausedCouponIsNotRedeemedEvenIfWithinDates() {
        PromotionEntity p = coupon("PAUSADO");
        p.setActive(false);

        assertThat(service.checkCoupon("PAUSADO", UUID.randomUUID(), 10_00).reason())
                .isEqualTo(CouponMessage.COUPON_UNAVAILABLE.of("es"));
    }

    @Test
    void aValidCouponPassesTheFourConditions() {
        coupon("BUENO");

        assertThat(service.checkCoupon("BUENO", UUID.randomUUID(), 100_00).valid()).isTrue();
    }

    @Test
    void aPaymentRetryDoesNotRedeemTheSameCouponTwice() {
        UUID promo = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        PromotionEntity p = promo("X", "10", PromotionScope.ALL, PromotionKind.COUPON);
        when(promotionRepository.findById(promo)).thenReturn(Optional.of(p));
        when(redemptionRepository.existsByPromotionIdAndOrderId(promo, order)).thenReturn(true);

        service.recordUse(promo, UUID.randomUUID(), order, 500);

        verify(promotionRepository, never()).save(any());
    }

    @Test
    void cancellingAnUnpaidOrderReturnsTheCouponAndLowersTheCounter() {
        // Sin esto, el pedido sustituido o caducado se queda con el cupón gastado: el comprador no puede
        // usarlo en el pedido que SÍ paga (tope por persona) y el cupón consume un uso que nadie disfrutó.
        UUID promo = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        PromotionRedemptionEntity redemption = PromotionRedemptionEntity.builder().promotionId(promo)
                .userId(UUID.randomUUID()).orderId(order).amountCents(500).build();
        when(redemptionRepository.findByOrderId(order)).thenReturn(List.of(redemption));

        assertThat(service.releaseRedemption(order)).isEqualTo(1);

        verify(promotionRepository).returnUse(eq(promo), any());
        verify(redemptionRepository).deleteAll(List.of(redemption));
    }

    /** El último uso se lo lleva UN pedido: si la reserva no encuentra sitio, el pedido no sale con descuento. */
    @Test
    void ifTheCouponRunsOutDuringPaymentTheOrderIsRejected() {
        UUID promo = UUID.randomUUID();
        when(promotionRepository.findById(promo))
                .thenReturn(Optional.of(promo("X", "10", PromotionScope.ALL, PromotionKind.COUPON)));
        when(promotionRepository.reserveUse(eq(promo), any())).thenReturn(0);
        UUID buyer = UUID.randomUUID();
        UUID order = UUID.randomUUID();

        assertThatThrownBy(() -> service.recordUse(promo, buyer, order, 500)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "COUPON_JUST_EXHAUSTED");
        verify(redemptionRepository, never()).save(any());
    }

    /** Dos pedidos a la vez de la misma persona con un cupón de un uso por persona: el segundo no lo gasta. */
    @Test
    void thePerPersonCapIsCheckedAgainWithTheCouponReserved() {
        UUID promo = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        PromotionEntity p = promo("X", "10", PromotionScope.ALL, PromotionKind.COUPON);
        p.setId(promo);
        p.setMaxUsesPerUser(1);
        when(promotionRepository.findById(promo)).thenReturn(Optional.of(p));
        when(promotionRepository.reserveUse(eq(promo), any())).thenReturn(1);
        when(redemptionRepository.countByPromotionIdAndUserId(promo, buyer)).thenReturn(1L);

        assertThatThrownBy(() -> service.recordUse(promo, buyer, order, 500)).isInstanceOf(BusinessException.class);
    }

    @Test
    void releasingTheCouponOfAnOrderWithoutCouponTouchesNothing() {
        UUID order = UUID.randomUUID();
        when(redemptionRepository.findByOrderId(order)).thenReturn(List.of());

        assertThat(service.releaseRedemption(order)).isZero();
        assertThat(service.releaseRedemption(null)).isZero();

        verify(promotionRepository, never()).save(any());
    }

    /* ============================ reachFilter (botón «Ver los productos») ============================ */

    /** Una promoción global no filtra nada: el botón lleva al catálogo entero (vacío = sin filtro). */
    @Test
    void reachFilterOfAGlobalPromotionDoesNotFilter() {
        PromotionEntity p = promo("Invierno", "30", PromotionScope.ALL, PromotionKind.SEASONAL);
        when(promotionRepository.findById(p.getId())).thenReturn(java.util.Optional.of(p));

        assertThat(service.reachFilter(p.getId())).isEmpty();
    }

    /** Alcance por productos: solo pasan los IDs objetivo. */
    @Test
    void reachFilterByProductOnlyLetsTargetsThrough() {
        PromotionEntity p = promo("Selección", "20", PromotionScope.PRODUCT, PromotionKind.FLASH);
        ProductEntity inside = product(null);
        ProductEntity outside = product(null);
        when(promotionRepository.findById(p.getId())).thenReturn(java.util.Optional.of(p));
        when(targetRepository.findByPromotionId(p.getId()))
                .thenReturn(List.of(PromotionTargetEntity.builder().productId(inside.getId()).build()));

        java.util.function.Predicate<ProductEntity> f = service.reachFilter(p.getId()).orElseThrow();
        assertThat(f.test(inside)).isTrue();
        assertThat(f.test(outside)).isFalse();
    }

    /** Alcance por categoría: cuenta la jerarquía (un producto de una subcategoría de la objetivo entra). */
    @Test
    void reachFilterByCategoryCountsTheHierarchy() {
        UUID parentEntity = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        CategoryEntity parentCategory = new CategoryEntity();
        parentCategory.setId(parentEntity);
        CategoryEntity childCategory = new CategoryEntity();
        childCategory.setId(child);
        childCategory.setParent(parentCategory);
        when(categoryRepository.findById(child)).thenReturn(java.util.Optional.of(childCategory));
        when(categoryRepository.findById(parentEntity)).thenReturn(java.util.Optional.of(parentCategory));

        PromotionEntity p = promo("Ropa", "25", PromotionScope.CATEGORY, PromotionKind.SEASONAL);
        when(promotionRepository.findById(p.getId())).thenReturn(java.util.Optional.of(p));
        when(targetRepository.findByPromotionId(p.getId()))
                .thenReturn(List.of(PromotionTargetEntity.builder().categoryId(parentEntity).build()));

        java.util.function.Predicate<ProductEntity> f = service.reachFilter(p.getId()).orElseThrow();
        assertThat(f.test(product(child))).isTrue(); // subcategoría de la objetivo
        assertThat(f.test(product(UUID.randomUUID()))).isFalse(); // categoría ajena
    }

    /** Una promoción que no está viva (o no existe) no filtra: cae al catálogo completo. */
    @Test
    void reachFilterOfADisabledPromotionDoesNotFilter() {
        PromotionEntity p = promo("Apagada", "40", PromotionScope.PRODUCT, PromotionKind.FLASH);
        p.setActive(false);
        when(promotionRepository.findById(p.getId())).thenReturn(java.util.Optional.of(p));

        assertThat(service.reachFilter(p.getId())).isEmpty();
        assertThat(service.reachFilter(null)).isEmpty();
    }

    @Test
    @DisplayName("el motivo sale en el idioma de quien compra, no siempre en español")
    void theReasonComesInTheBuyersLanguage() {
        LocaleHolder.set("de");
        try {
            assertThat(service.checkCoupon("NO-EXISTE", UUID.randomUUID(), 10_00).reason())
                    .isEqualTo("Diesen Code gibt es nicht.");
        } finally {
            LocaleHolder.clear();
        }
    }
}
