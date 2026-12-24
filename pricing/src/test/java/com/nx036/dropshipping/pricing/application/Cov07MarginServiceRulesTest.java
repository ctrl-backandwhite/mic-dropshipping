package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupMemberRepository;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.domain.enums.MarginType;
import com.nx036.dropshipping.pricing.domain.enums.PriceRuleScope;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PriceRuleEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PriceRuleRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Precedencia y desempate de las reglas de margen. Que el precio dependa del orden de iteración de la
 * base de datos sería un defecto de cobro: la misma ficha valdría distinto en dos peticiones seguidas.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov07MarginServiceRulesTest {

    @Mock
    PriceRuleRepository repository;
    @Mock
    ProductGroupMemberRepository groupMemberRepository;
    @Mock
    CategoryGroupMemberRepository categoryGroupMemberRepository;
    @Mock
    com.nx036.dropshipping.pricing.infrastructure.persistence.repository.MoqMarginSettingRepository moqRepository;

    @Mock

    CategoryRepository categoryRepository;

    @InjectMocks
    MarginService service;

    @AfterEach
    void tearDown() {
        // El canal y el país viven en ThreadLocal: si no se limpian, contaminan el resto de tests del hilo.
        PricingChannelHolder.clear();
        PricingCountryHolder.clear();
    }

    @Test
    void aCountryRuleBeatsTheGlobalOneWhenTheCountryMatches() {
        PriceRuleEntity global = rule(PriceRuleScope.GLOBAL, null, "100"); // cualquier país: 100%
        PriceRuleEntity germany = rule(PriceRuleScope.GLOBAL, null, "120"); // DE: 120%
        germany.setCountryCode("DE");
        rules(global, germany);

        // Comprador en Alemania: gana la regla del país (120%) → 10 × 2,20 = 22,00
        PricingCountryHolder.set("DE");
        assertThat(service.apply(new BigDecimal("10"), null, null).retailUsd()).isEqualByComparingTo("22.0000");

        // Comprador en Francia (sin regla propia) o sin país: cae a la global (100%) → 10 × 2 = 20,00
        PricingCountryHolder.set("FR");
        assertThat(service.apply(new BigDecimal("10"), null, null).retailUsd()).isEqualByComparingTo("20.0000");
        PricingCountryHolder.clear();
        assertThat(service.apply(new BigDecimal("10"), null, null).retailUsd()).isEqualByComparingTo("20.0000");
    }

    /* ==================== precedencia entre ámbitos ==================== */

    @Test
    void variantBeatsProductAndProductBeatsSupplier() {
        UUID variantId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID supplierId = UUID.randomUUID();
        rules(rule(PriceRuleScope.SUPPLIER, supplierId, "10"), rule(PriceRuleScope.PRODUCT, productId, "20"),
                rule(PriceRuleScope.VARIANT, variantId, "30"));
        ProductEntity product = product(productId, supplierId, null);

        assertThat(resolvedScope(product, variant(variantId))).isEqualTo(PriceRuleScope.VARIANT);
    }

    @Test
    void supplierBeatsCategoryAndCategoryBeatsGlobal() {
        UUID supplierId = UUID.randomUUID();
        UUID categoryId = UUID.randomUUID();
        rules(rule(PriceRuleScope.GLOBAL, null, "10"), rule(PriceRuleScope.CATEGORY, categoryId, "20"),
                rule(PriceRuleScope.SUPPLIER, supplierId, "30"));
        ProductEntity product = product(UUID.randomUUID(), supplierId, categoryId);

        assertThat(resolvedScope(product, null)).isEqualTo(PriceRuleScope.SUPPLIER);
    }

    @Test
    void theProductGroupSitsBetweenProductAndSupplier() {
        UUID productId = UUID.randomUUID();
        UUID supplierId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        rules(rule(PriceRuleScope.SUPPLIER, supplierId, "10"), rule(PriceRuleScope.PRODUCT_GROUP, groupId, "20"));
        when(groupMemberRepository.findGroupIdsByProductId(productId)).thenReturn(List.of(groupId));

        assertThat(resolvedScope(product(productId, supplierId, null), null)).isEqualTo(PriceRuleScope.PRODUCT_GROUP);
    }

    @Test
    void aProductOutsideTheGroupFallsToTheLessSpecificScope() {
        UUID productId = UUID.randomUUID();
        UUID supplierId = UUID.randomUUID();
        rules(rule(PriceRuleScope.SUPPLIER, supplierId, "10"),
                rule(PriceRuleScope.PRODUCT_GROUP, UUID.randomUUID(), "20"));
        when(groupMemberRepository.findGroupIdsByProductId(productId)).thenReturn(List.of());

        assertThat(resolvedScope(product(productId, supplierId, null), null)).isEqualTo(PriceRuleScope.SUPPLIER);
    }

    @Test
    void theCategoryGroupSitsBetweenCategoryAndGlobal() {
        UUID categoryId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        rules(rule(PriceRuleScope.GLOBAL, null, "10"), rule(PriceRuleScope.CATEGORY_GROUP, groupId, "20"));
        when(categoryGroupMemberRepository.findGroupIdsByCategoryId(categoryId)).thenReturn(List.of(groupId));

        assertThat(resolvedScope(product(UUID.randomUUID(), null, categoryId), null))
                .isEqualTo(PriceRuleScope.CATEGORY_GROUP);
    }

    @Test
    void aDisabledRuleDoesNotApplyEvenIfMostSpecific() {
        UUID productId = UUID.randomUUID();
        PriceRuleEntity disabled = rule(PriceRuleScope.PRODUCT, productId, "999");
        disabled.setActive(false);
        rules(disabled, rule(PriceRuleScope.GLOBAL, null, "10"));

        assertThat(resolvedScope(product(productId, null, null), null)).isEqualTo(PriceRuleScope.GLOBAL);
    }

    @Test
    void withoutAnyApplicableRuleThePriceIsTheCost() {
        rules(rule(PriceRuleScope.PRODUCT, UUID.randomUUID(), "100"));

        MarginService.PriceWithMargin result = service.apply(new BigDecimal("10"), null, null);

        assertThat(result.retailUsd()).isEqualByComparingTo("10");
        assertThat(result.appliedRule()).isNull();
        assertThat(result.appliedPercentage()).isEqualByComparingTo("0");
    }

    @Test
    void theIntegrationChannelUsesItsOwnRule() {
        PriceRuleEntity storefront = rule(PriceRuleScope.GLOBAL, null, "150");
        PriceRuleEntity integration = rule(PriceRuleScope.GLOBAL, null, "75");
        integration.setChannel(PriceRuleChannel.INTEGRATION);
        rules(storefront, integration);
        PricingChannelHolder.set(PriceRuleChannel.INTEGRATION);

        // Conviven el margen del escaparate y el de integración sin pisarse.
        assertThat(service.apply(new BigDecimal("10"), null, null).retailUsd()).isEqualByComparingTo("17.5000");
    }

    /* ==================== desempate dentro del mismo ámbito ==================== */

    @Test
    void amongSameScopeRulesTheNarrowestCostRangeWins() {
        UUID productId = UUID.randomUUID();
        PriceRuleEntity wide = rule(PriceRuleScope.PRODUCT, productId, "10", null, null);
        PriceRuleEntity halfOpen = rule(PriceRuleScope.PRODUCT, productId, "20", "1", null);
        PriceRuleEntity narrow = rule(PriceRuleScope.PRODUCT, productId, "30", "5", "15");
        rules(wide, halfOpen, narrow);

        assertThat(resolvedMargin(product(productId, null, null))).isEqualByComparingTo("30");
    }

    @Test
    void aRangeOpenOnOneSideIsLessSpecificThanAClosedOne() {
        UUID productId = UUID.randomUUID();
        rules(rule(PriceRuleScope.PRODUCT, productId, "10", null, "1000000000"),
                rule(PriceRuleScope.PRODUCT, productId, "20", null, null));

        // Acotar un extremo, por alto que sea el tope, es más concreto que "cualquier coste".
        assertThat(resolvedMargin(product(productId, null, null))).isEqualByComparingTo("10");
    }

    @Test
    void onEqualRangeTheLowestPositionWins() {
        UUID productId = UUID.randomUUID();
        PriceRuleEntity second = rule(PriceRuleScope.PRODUCT, productId, "10", "1", "100");
        second.setPosition(5);
        PriceRuleEntity first = rule(PriceRuleScope.PRODUCT, productId, "20", "1", "100");
        first.setPosition(1);
        rules(second, first);

        assertThat(resolvedMargin(product(productId, null, null))).isEqualByComparingTo("20");
    }

    @Test
    void onEqualPositionTheMostRecentlyCreatedRuleWins() {
        UUID productId = UUID.randomUUID();
        PriceRuleEntity oldOne = rule(PriceRuleScope.PRODUCT, productId, "10", "1", "100");
        oldOne.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        PriceRuleEntity newOne = rule(PriceRuleScope.PRODUCT, productId, "20", "1", "100");
        newOne.setCreatedAt(Instant.parse("2026-06-01T00:00:00Z"));
        rules(oldOne, newOne);

        assertThat(resolvedMargin(product(productId, null, null))).isEqualByComparingTo("20");
    }

    @Test
    void resolutionIsStableEvenIfRulesArriveInAnotherOrder() {
        UUID productId = UUID.randomUUID();
        PriceRuleEntity a = rule(PriceRuleScope.PRODUCT, productId, "10", "1", "100");
        a.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        PriceRuleEntity b = rule(PriceRuleScope.PRODUCT, productId, "20", "1", "100");
        b.setId(UUID.fromString("00000000-0000-0000-0000-000000000002"));

        when(repository.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(a, b));
        BigDecimal first = resolvedMargin(product(productId, null, null));
        service.invalidateCache();
        when(repository.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(b, a));
        BigDecimal second = resolvedMargin(product(productId, null, null));

        // Sin el desempate por id, el mismo producto cambiaría de precio según cómo ordenara la BD.
        assertThat(first).isEqualByComparingTo(second).isEqualByComparingTo("10");
    }

    /* ==================== rangos de coste ==================== */

    @Test
    void aCostExactlyAtTheRangeBoundsIsIncluded() {
        rules(rule(PriceRuleScope.GLOBAL, null, "100", "5", "8"));

        assertThat(service.resolve(null, null, new BigDecimal("5"))).isPresent();
        assertThat(service.resolve(null, null, new BigDecimal("8"))).isPresent();
        assertThat(service.resolve(null, null, new BigDecimal("4.99"))).isEmpty();
        assertThat(service.resolve(null, null, new BigDecimal("8.01"))).isEmpty();
    }

    @Test
    void aRangeWithOnlyMinimumHasNoUpperBound() {
        rules(rule(PriceRuleScope.GLOBAL, null, "100", "5", null));

        assertThat(service.resolve(null, null, new BigDecimal("1000000"))).isPresent();
        assertThat(service.resolve(null, null, new BigDecimal("1"))).isEmpty();
    }

    /* ==================== caché ==================== */

    @Test
    void theCacheAvoidsQueryingRulesOnEveryPrice() {
        rules(rule(PriceRuleScope.GLOBAL, null, "100"));

        service.warm();
        service.resolve(null, null, new BigDecimal("10"));
        service.resolve(null, null, new BigDecimal("10"));

        // El cálculo del precio está en el camino caliente: una consulta por producto lo hundiría.
        verify(repository, times(1)).findByActiveTrueOrderByPositionAsc();
    }

    @Test
    void invalidatingTheCacheForcesRulesToBeReadAgain() {
        rules(rule(PriceRuleScope.GLOBAL, null, "100"));
        service.warm();

        service.invalidateCache();
        service.resolve(null, null, new BigDecimal("10"));

        verify(repository, times(2)).findByActiveTrueOrderByPositionAsc();
    }

    @Test
    void theRuleListIsAnImmutableCopy() {
        rules(rule(PriceRuleScope.GLOBAL, null, "100"));

        List<PriceRuleEntity> listed = service.listAll();

        assertThat(listed).hasSize(1);
        // La regla se construye fuera de la lambda: dentro solo debe quedar la llamada que se espera que falle.
        PriceRuleEntity other = rule(PriceRuleScope.GLOBAL, null, "1");
        assertThatThrownBy(() -> listed.add(other)).isInstanceOf(UnsupportedOperationException.class);
    }

    /* ==================== helpers ==================== */

    private void rules(PriceRuleEntity... rs) {
        when(repository.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(rs));
    }

    private PriceRuleScope resolvedScope(ProductEntity product, ProductVariantEntity variant) {
        Optional<PriceRuleEntity> resolved = service.resolve(product, variant, new BigDecimal("10"));
        assertThat(resolved).isPresent();
        return resolved.get().getScope();
    }

    private BigDecimal resolvedMargin(ProductEntity product) {
        Optional<PriceRuleEntity> resolved = service.resolve(product, null, new BigDecimal("10"));
        assertThat(resolved).isPresent();
        return resolved.get().getMarginValue();
    }

    /**
     * El refresco de reglas NO puede dejar el catálogo sin margen ni un instante.
     *
     * <p>Quien está tarificando en ese momento ya pasó por {@code ensureFresh()} y lee la lista tal cual,
     * sin sincronizarse con nadie. Si la encuentra vacía, {@code resolve()} no halla regla y
     * {@code apply()} devuelve {@code retail = coste}: el producto se pone a la venta por lo que le
     * pagamos al proveedor, 0% de margen. Y como el listado y la ficha se guardan cinco minutos en
     * Caffeine, ese precio se queda fijado y se le sirve a todo el mundo hasta que expire.
     *
     * <p>Se observa DENTRO de la consulta al repositorio porque es el único instante en que el estado
     * intermedio existe: cargar primero y sustituir después hace que las reglas vigentes sigan ahí;
     * vaciar primero y cargar después abre la ventana.
     */
    @Test
    void refreshingRulesNeverLeavesTheCatalogWithoutMargin() {
        PriceRuleEntity global = rule(PriceRuleScope.GLOBAL, null, "150");
        rules(global);
        // Primer uso: deja las reglas en memoria y el sello fresco.
        assertThat(service.apply(new BigDecimal("10"), null, null).retailUsd()).isEqualByComparingTo("25.0000");

        // El panel toca una regla (o vence el TTL): el siguiente que tarifique dispara el refresco.
        service.invalidateCache();
        AtomicInteger rulesVisibleWhileReloading = new AtomicInteger(-1);
        when(repository.findByActiveTrueOrderByPositionAsc()).thenAnswer(invocation -> {
            rulesVisibleWhileReloading.set(inMemoryRules().size());
            return List.of(global);
        });

        service.apply(new BigDecimal("10"), null, null);

        assertThat(rulesVisibleWhileReloading.get())
                .as("durante la recarga no había ninguna regla aplicable: quien tarifique ahí vende a coste")
                .isNotZero();
    }

    @SuppressWarnings("unchecked")
    private List<PriceRuleEntity> inMemoryRules() {
        return (List<PriceRuleEntity>) ReflectionTestUtils.getField(service, "cache");
    }

    private static PriceRuleEntity rule(PriceRuleScope scope, UUID scopeId, String margin) {
        return rule(scope, scopeId, margin, null, null);
    }

    private static PriceRuleEntity rule(PriceRuleScope scope, UUID scopeId, String margin, String min, String max) {
        PriceRuleEntity rule = PriceRuleEntity.builder().scope(scope).scopeId(scopeId)
                .channel(PriceRuleChannel.STOREFRONT).marginType(MarginType.PERCENTAGE)
                .marginValue(new BigDecimal(margin)).active(true).minCostUsd(min == null ? null : new BigDecimal(min))
                .maxCostUsd(max == null ? null : new BigDecimal(max)).build();
        rule.setId(UUID.randomUUID());
        return rule;
    }

    private static ProductEntity product(UUID productId, UUID supplierId, UUID categoryId) {
        ProductEntity product = ProductEntity.builder().build();
        product.setId(productId);
        if (supplierId != null) {
            SupplierEntity supplier = new SupplierEntity();
            supplier.setId(supplierId);
            product.setSupplier(supplier);
        }
        if (categoryId != null) {
            CategoryEntity category = new CategoryEntity();
            category.setId(categoryId);
            product.setCategory(category);
        }
        return product;
    }

    private static ProductVariantEntity variant(UUID variantId) {
        ProductVariantEntity variant = ProductVariantEntity.builder().build();
        variant.setId(variantId);
        return variant;
    }
}
