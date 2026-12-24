package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupMemberRepository;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.domain.enums.MarginType;
import com.nx036.dropshipping.pricing.domain.enums.PriceRuleScope;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PriceRuleEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PriceRuleRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Una regla de margen por CATEGORÍA alcanza a todas sus subcategorías, y si una subcategoría tiene su propia
 * regla manda la suya: gana la del nivel más cercano al producto (decisión del titular, 17-dic-2026).
 *
 * <p>QUÉ SE ROMPÍA. La regla casaba solo con la categoría EXACTA del producto, y los productos cuelgan de
 * categorías de último nivel. Una regla sobre «Calzado» aparecía activa en el panel y no cobraba en ningún
 * producto: se vendía a coste sin que nada lo delatara.
 */
class CategoryRuleReachesSubcategoriesTest {

    private static final BigDecimal COSTE = new BigDecimal("10");

    // Árbol: moda › calzado › {zapatillas, botas}
    private final UUID fashion = UUID.randomUUID();
    private final UUID footwear = UUID.randomUUID();
    private final UUID sneakers = UUID.randomUUID();
    private final UUID boots = UUID.randomUUID();

    private final PriceRuleRepository rules = mock(PriceRuleRepository.class);
    private final CategoryRepository categorias = mock(CategoryRepository.class);
    private final List<Object[]> tree = new ArrayList<>(
            List.of(fila(fashion, null), fila(footwear, fashion), fila(sneakers, footwear), fila(boots, footwear)));

    @AfterEach
    void clearsTheCountry() {
        PricingCountryHolder.clear();
    }

    private MarginService service(PriceRuleEntity... rs) {
        when(rules.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(rs));
        when(categorias.findParentIds()).thenAnswer(inv -> List.copyOf(tree));
        return new MarginService(rules, mock(ProductGroupMemberRepository.class),
                mock(CategoryGroupMemberRepository.class), mock(MoqMarginSettingRepository.class),
                mock(CrossReplicaPriceInvalidation.class), categorias);
    }

    private static Object[] fila(UUID id, UUID padre) {
        return new Object[]{id, padre};
    }

    private static PriceRuleEntity regla(PriceRuleScope scope, UUID scopeId, String pct) {
        PriceRuleEntity r = PriceRuleEntity.builder().scope(scope).scopeId(scopeId).channel(PriceRuleChannel.STOREFRONT)
                .marginType(MarginType.PERCENTAGE).marginValue(new BigDecimal(pct)).active(true).build();
        r.setId(UUID.randomUUID());
        return r;
    }

    private static ProductEntity producto(UUID category) {
        ProductEntity p = ProductEntity.builder().build();
        p.setId(UUID.randomUUID());
        if (category != null) {
            CategoryEntity c = new CategoryEntity();
            c.setId(category);
            p.setCategory(c);
        }
        return p;
    }

    private static BigDecimal pct(MarginService s, ProductEntity p) {
        return s.apply(COSTE, p, null).appliedPercentage();
    }

    @Test
    @DisplayName("una regla en la raíz llega a un producto de tercer nivel")
    void theRootReachesTheThirdLevel() {
        MarginService s = service(regla(PriceRuleScope.CATEGORY, fashion, "100"));

        assertThat(pct(s, producto(sneakers))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("la regla de la subcategoría manda en la suya; la hermana sigue con la del padre")
    void theNearestOneWins() {
        MarginService s = service(regla(PriceRuleScope.CATEGORY, footwear, "100"),
                regla(PriceRuleScope.CATEGORY, sneakers, "60"));

        assertThat(pct(s, producto(sneakers))).isEqualByComparingTo("60");
        assertThat(pct(s, producto(boots))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("el nivel manda sobre la posición: la regla más cercana gana aunque esté más abajo en la lista")
    void theLevelWinsOverThePosition() {
        PriceRuleEntity padre = regla(PriceRuleScope.CATEGORY, fashion, "100");
        padre.setPosition(0);
        PriceRuleEntity child = regla(PriceRuleScope.CATEGORY, sneakers, "60");
        child.setPosition(99);
        MarginService s = service(padre, child);

        assertThat(pct(s, producto(sneakers))).isEqualByComparingTo("60");
    }

    @Test
    @DisplayName("el nivel manda antes que el país: una regla sin país en la hija gana a una de país en el padre")
    void theLevelWinsBeforeTheCountry() {
        // Decisión: lo específico de la categoría pesa más que lo específico del país. Quien quiera precio de
        // país para una subcategoría con regla propia, pone la regla de país en esa subcategoría.
        PriceRuleEntity parentSpain = regla(PriceRuleScope.CATEGORY, footwear, "100");
        parentSpain.setCountryCode("ES");
        MarginService s = service(parentSpain, regla(PriceRuleScope.CATEGORY, sneakers, "60"));
        PricingCountryHolder.set("ES");

        assertThat(pct(s, producto(sneakers))).isEqualByComparingTo("60");
        assertThat(pct(s, producto(boots))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("producto y proveedor siguen ganando a cualquier regla de categoría")
    void productAndSupplierBeatCategory() {
        ProductEntity p = producto(sneakers);
        SupplierEntity supplier = new SupplierEntity();
        supplier.setId(UUID.randomUUID());
        p.setSupplier(supplier);
        MarginService s = service(regla(PriceRuleScope.CATEGORY, sneakers, "60"),
                regla(PriceRuleScope.SUPPLIER, supplier.getId(), "40"), regla(PriceRuleScope.PRODUCT, p.getId(), "20"));

        assertThat(pct(s, p)).isEqualByComparingTo("20");
    }

    @Test
    @DisplayName("sin categoría no casa ninguna regla de categoría y cae a la global")
    void withoutCategoryItFallsBackToTheGlobalOne() {
        MarginService s = service(regla(PriceRuleScope.CATEGORY, fashion, "100"),
                regla(PriceRuleScope.GLOBAL, null, "30"));

        assertThat(pct(s, producto(null))).isEqualByComparingTo("30");
    }

    @Test
    @DisplayName("una categoría fuera del árbol cargado casa solo consigo misma")
    void unknownCategoryMatchesItself() {
        UUID newOne = UUID.randomUUID();
        MarginService s = service(regla(PriceRuleScope.CATEGORY, newOne, "70"),
                regla(PriceRuleScope.CATEGORY, fashion, "100"));

        assertThat(pct(s, producto(newOne))).isEqualByComparingTo("70");
    }

    @Test
    @DisplayName("un ciclo en los datos del árbol no cuelga el cálculo del precio")
    void aCycleDoesNotHang() {
        // Un padre mal metido a mano (calzado ← zapatillas ← calzado) colgaría cada ficha del catálogo.
        tree.set(1, fila(footwear, sneakers));
        MarginService s = service(regla(PriceRuleScope.GLOBAL, null, "30"));

        assertThat(pct(s, producto(sneakers))).isEqualByComparingTo("30");
    }

    @Test
    @DisplayName("si una categoría cambia de padre, tras recargar manda el padre nuevo")
    void theTreeIsReloaded() {
        UUID household = UUID.randomUUID();
        tree.add(fila(household, null));
        MarginService s = service(regla(PriceRuleScope.CATEGORY, fashion, "100"),
                regla(PriceRuleScope.CATEGORY, household, "50"));
        assertThat(pct(s, producto(boots))).isEqualByComparingTo("100");

        tree.set(1, fila(footwear, household));
        s.invalidateCache();

        assertThat(pct(s, producto(boots))).isEqualByComparingTo("50");
    }
}
