package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupMemberRepository;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.domain.enums.MarginType;
import com.nx036.dropshipping.pricing.domain.enums.PriceRuleScope;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.MoqMarginSettingEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PriceRuleEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PriceRuleRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarginServiceTest {

    @Mock
    PriceRuleRepository repository;
    @Mock
    ProductGroupMemberRepository groupMemberRepository;
    @Mock
    CategoryGroupMemberRepository categoryGroupMemberRepository;
    @Mock
    MoqMarginSettingRepository moqRepository;
    @Mock
    CategoryRepository categoryRepository;
    @InjectMocks
    MarginService service;

    private static PriceRuleEntity rule(PriceRuleScope scope, UUID scopeId, MarginType type, String value, String min,
            String max) {
        return PriceRuleEntity.builder().scope(scope).scopeId(scopeId).channel(PriceRuleChannel.STOREFRONT)
                .marginType(type).marginValue(new BigDecimal(value)).active(true)
                .minCostUsd(min == null ? null : new BigDecimal(min))
                .maxCostUsd(max == null ? null : new BigDecimal(max)).build();
    }

    private void rules(PriceRuleEntity... rs) {
        when(repository.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(rs));
    }

    @Test
    void apply_identityWhenCostNullOrNonPositive() {
        MarginService.PriceWithMargin zero = service.apply(BigDecimal.ZERO, null, null);
        assertThat(zero.retailUsd()).isEqualByComparingTo("0");
        assertThat(zero.appliedRule()).isNull();
        assertThat(service.apply(null, null, null).appliedRule()).isNull();
        // Sin coste válido no se consulta el repositorio de reglas.
        verifyNoInteractions(repository);
    }

    @Test
    void apply_percentageMarkup() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "150", null, null));
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), null, null);
        // 10 * (1 + 150/100) = 25
        assertThat(r.retailUsd()).isEqualByComparingTo("25.0000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("150");
        assertThat(r.appliedRule()).isNotNull();
    }

    @Test
    void apply_fixedMarkupDerivesPercentage() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.FIXED, "5", null, null));
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), null, null);
        // 10 + 5 = 15; pct = 5*100/10 = 50
        assertThat(r.retailUsd()).isEqualByComparingTo("15.0000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("50");
    }

    @Test
    void apply_moqGreaterThanOneHalvesPercentageMargin() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "150", null, null));
        ProductEntity product = product(UUID.randomUUID());
        product.setMoq(2);
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), product, null);
        // moq>1 → margen 150% a la mitad = 75% → 10 * 1.75 = 17.5
        assertThat(r.retailUsd()).isEqualByComparingTo("17.5000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("75");
    }

    @Test
    void apply_moqOneKeepsFullMargin() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "150", null, null));
        ProductEntity product = product(UUID.randomUUID());
        product.setMoq(1);
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), product, null);
        // moq=1 → margen completo 150% → 10 * 2.5 = 25
        assertThat(r.retailUsd()).isEqualByComparingTo("25.0000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("150");
    }

    @Test
    void apply_moqGreaterThanOneHalvesFixedMargin() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.FIXED, "5", null, null));
        ProductEntity product = product(UUID.randomUUID());
        product.setMoq(2);
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), product, null);
        // moq>1 → margen fijo 5 a la mitad = 2.5 → 10 + 2.5 = 12.5; pct = 2.5*100/10 = 25
        assertThat(r.retailUsd()).isEqualByComparingTo("12.5000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("25");
    }

    @Test
    void apply_moqReductionDisabledKeepsFullMargin() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "150", null, null));
        when(moqRepository.findById((short) 1)).thenReturn(Optional.of(moqSetting(false, "50")));
        ProductEntity product = product(UUID.randomUUID());
        product.setMoq(2);
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), product, null);
        // Ajuste desactivado → margen completo 150% aunque moq>1 → 10 * 2.5 = 25
        assertThat(r.retailUsd()).isEqualByComparingTo("25.0000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("150");
    }

    @Test
    void apply_moqReductionUsesConfiguredFactor() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "150", null, null));
        when(moqRepository.findById((short) 1)).thenReturn(Optional.of(moqSetting(true, "40")));
        ProductEntity product = product(UUID.randomUUID());
        product.setMoq(2);
        MarginService.PriceWithMargin r = service.apply(new BigDecimal("10"), product, null);
        // moq>1 con factor 40% → 150% * 0.4 = 60% → 10 * 1.6 = 16
        assertThat(r.retailUsd()).isEqualByComparingTo("16.0000");
        assertThat(r.appliedPercentage()).isEqualByComparingTo("60.000000");
    }

    private static MoqMarginSettingEntity moqSetting(boolean enabled, String percent) {
        MoqMarginSettingEntity e = new MoqMarginSettingEntity();
        e.setId((short) 1);
        e.setEnabled(enabled);
        e.setFactorPercent(new BigDecimal(percent));
        return e;
    }

    @Test
    void resolve_picksMoreSpecificProductScopeOverGlobal() {
        UUID productId = UUID.randomUUID();
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "100", null, null),
                rule(PriceRuleScope.PRODUCT, productId, MarginType.PERCENTAGE, "200", null, null));
        ProductEntity product = product(productId);

        Optional<PriceRuleEntity> resolved = service.resolve(product, null, new BigDecimal("10"));

        assertThat(resolved).isPresent();
        assertThat(resolved.get().getScope()).isEqualTo(PriceRuleScope.PRODUCT);
    }

    @Test
    void resolve_ignoresRulesFromOtherChannel() {
        PriceRuleEntity integrationOnly = rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "100", null, null);
        integrationOnly.setChannel(PriceRuleChannel.INTEGRATION);
        rules(integrationOnly);
        // Canal por defecto del request = STOREFRONT, así que la regla de INTEGRATION no aplica.
        assertThat(service.resolve(null, null, new BigDecimal("10"))).isEmpty();
    }

    @Test
    void resolve_respectsCostRange() {
        rules(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "100", "5", "8"));
        assertThat(service.resolve(null, null, new BigDecimal("10"))).isEmpty(); // fuera de rango
        // dentro de rango: re-crea el servicio implícito no hace falta, mismo cache
        assertThat(service.resolve(null, null, new BigDecimal("6"))).isPresent();
    }

    @Test
    void groupRepositoriesAreNotTouchedWithoutGroupRules() {
        lenient().when(repository.findByActiveTrueOrderByPositionAsc())
                .thenReturn(List.of(rule(PriceRuleScope.GLOBAL, null, MarginType.PERCENTAGE, "100", null, null)));
        service.resolve(product(UUID.randomUUID()), null, new BigDecimal("10"));
        verifyNoInteractions(groupMemberRepository, categoryGroupMemberRepository);
    }

    private static ProductEntity product(UUID id) {
        ProductEntity p = ProductEntity.builder().build();
        p.setId(id);
        return p;
    }
}
