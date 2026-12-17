package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.PricingCountryHolder;
import com.nexaplatform.dropshipping.domain.enums.MarginType;
import com.nexaplatform.dropshipping.domain.enums.PriceRuleChannel;
import com.nexaplatform.dropshipping.domain.enums.PriceRuleScope;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PriceRuleEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PriceRuleRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductGroupMemberRepository;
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
class ReglaDeCategoriaAlcanzaSubcategoriasTest {

    private static final BigDecimal COSTE = new BigDecimal("10");

    // Árbol: moda › calzado › {zapatillas, botas}
    private final UUID moda = UUID.randomUUID();
    private final UUID calzado = UUID.randomUUID();
    private final UUID zapatillas = UUID.randomUUID();
    private final UUID botas = UUID.randomUUID();

    private final PriceRuleRepository reglas = mock(PriceRuleRepository.class);
    private final CategoryRepository categorias = mock(CategoryRepository.class);
    private final List<Object[]> arbol = new ArrayList<>(
            List.of(fila(moda, null), fila(calzado, moda), fila(zapatillas, calzado), fila(botas, calzado)));

    @AfterEach
    void limpiaElPais() {
        PricingCountryHolder.clear();
    }

    private MarginService servicio(PriceRuleEntity... rs) {
        when(reglas.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(rs));
        when(categorias.findParentIds()).thenAnswer(inv -> List.copyOf(arbol));
        return new MarginService(reglas, mock(ProductGroupMemberRepository.class),
                mock(CategoryGroupMemberRepository.class), mock(MoqMarginSettingRepository.class),
                mock(InvalidacionDePreciosEntreReplicas.class), categorias);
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

    private static ProductEntity producto(UUID categoria) {
        ProductEntity p = ProductEntity.builder().build();
        p.setId(UUID.randomUUID());
        if (categoria != null) {
            CategoryEntity c = new CategoryEntity();
            c.setId(categoria);
            p.setCategory(c);
        }
        return p;
    }

    private static BigDecimal pct(MarginService s, ProductEntity p) {
        return s.apply(COSTE, p, null).appliedPercentage();
    }

    @Test
    @DisplayName("una regla en la raíz llega a un producto de tercer nivel")
    void laRaizLlegaAlTercerNivel() {
        MarginService s = servicio(regla(PriceRuleScope.CATEGORY, moda, "100"));

        assertThat(pct(s, producto(zapatillas))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("la regla de la subcategoría manda en la suya; la hermana sigue con la del padre")
    void mandaLaMasCercana() {
        MarginService s = servicio(regla(PriceRuleScope.CATEGORY, calzado, "100"),
                regla(PriceRuleScope.CATEGORY, zapatillas, "60"));

        assertThat(pct(s, producto(zapatillas))).isEqualByComparingTo("60");
        assertThat(pct(s, producto(botas))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("el nivel manda sobre la posición: la regla más cercana gana aunque esté más abajo en la lista")
    void elNivelMandaSobreLaPosicion() {
        PriceRuleEntity padre = regla(PriceRuleScope.CATEGORY, moda, "100");
        padre.setPosition(0);
        PriceRuleEntity hija = regla(PriceRuleScope.CATEGORY, zapatillas, "60");
        hija.setPosition(99);
        MarginService s = servicio(padre, hija);

        assertThat(pct(s, producto(zapatillas))).isEqualByComparingTo("60");
    }

    @Test
    @DisplayName("el nivel manda antes que el país: una regla sin país en la hija gana a una de país en el padre")
    void elNivelMandaAntesQueElPais() {
        // Decisión: lo específico de la categoría pesa más que lo específico del país. Quien quiera precio de
        // país para una subcategoría con regla propia, pone la regla de país en esa subcategoría.
        PriceRuleEntity padreEspana = regla(PriceRuleScope.CATEGORY, calzado, "100");
        padreEspana.setCountryCode("ES");
        MarginService s = servicio(padreEspana, regla(PriceRuleScope.CATEGORY, zapatillas, "60"));
        PricingCountryHolder.set("ES");

        assertThat(pct(s, producto(zapatillas))).isEqualByComparingTo("60");
        assertThat(pct(s, producto(botas))).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("producto y proveedor siguen ganando a cualquier regla de categoría")
    void productoYProveedorGananACategoria() {
        ProductEntity p = producto(zapatillas);
        SupplierEntity proveedor = new SupplierEntity();
        proveedor.setId(UUID.randomUUID());
        p.setSupplier(proveedor);
        MarginService s = servicio(regla(PriceRuleScope.CATEGORY, zapatillas, "60"),
                regla(PriceRuleScope.SUPPLIER, proveedor.getId(), "40"),
                regla(PriceRuleScope.PRODUCT, p.getId(), "20"));

        assertThat(pct(s, p)).isEqualByComparingTo("20");
    }

    @Test
    @DisplayName("sin categoría no casa ninguna regla de categoría y cae a la global")
    void sinCategoriaCaeALaGlobal() {
        MarginService s = servicio(regla(PriceRuleScope.CATEGORY, moda, "100"),
                regla(PriceRuleScope.GLOBAL, null, "30"));

        assertThat(pct(s, producto(null))).isEqualByComparingTo("30");
    }

    @Test
    @DisplayName("una categoría fuera del árbol cargado casa solo consigo misma")
    void categoriaDesconocidaCasaConsigoMisma() {
        UUID nueva = UUID.randomUUID();
        MarginService s = servicio(regla(PriceRuleScope.CATEGORY, nueva, "70"),
                regla(PriceRuleScope.CATEGORY, moda, "100"));

        assertThat(pct(s, producto(nueva))).isEqualByComparingTo("70");
    }

    @Test
    @DisplayName("un ciclo en los datos del árbol no cuelga el cálculo del precio")
    void unCicloNoCuelga() {
        // Un padre mal metido a mano (calzado ← zapatillas ← calzado) colgaría cada ficha del catálogo.
        arbol.set(1, fila(calzado, zapatillas));
        MarginService s = servicio(regla(PriceRuleScope.GLOBAL, null, "30"));

        assertThat(pct(s, producto(zapatillas))).isEqualByComparingTo("30");
    }

    @Test
    @DisplayName("si una categoría cambia de padre, tras recargar manda el padre nuevo")
    void elArbolSeRecarga() {
        UUID hogar = UUID.randomUUID();
        arbol.add(fila(hogar, null));
        MarginService s = servicio(regla(PriceRuleScope.CATEGORY, moda, "100"),
                regla(PriceRuleScope.CATEGORY, hogar, "50"));
        assertThat(pct(s, producto(botas))).isEqualByComparingTo("100");

        arbol.set(1, fila(calzado, hogar));
        s.invalidateCache();

        assertThat(pct(s, producto(botas))).isEqualByComparingTo("50");
    }
}
