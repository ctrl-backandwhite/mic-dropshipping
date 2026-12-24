package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.integration.payment.PaymentClientHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La regla de las categorías que la app móvil no enseña (políticas de Google Play). Lo que se rompería si falla:
 * que la revisión de Play encuentre lencería o cuchillos en la app (la ficha se rechaza), o —al revés— que la web
 * pierda productos porque la regla se aplicó sin la cabecera.
 */
@DisplayName("Categorías ocultas en la app móvil")
class AppHiddenCategoriesTest {

    private final CategoryRepository categories = mock(CategoryRepository.class);
    private final UUID lingerie = UUID.randomUUID();
    private final UUID child = UUID.randomUUID();
    private final UUID visible = UUID.randomUUID();
    private AppHiddenCategories rule;

    @BeforeEach
    void setUp() {
        when(categories.idsHiddenInApp()).thenReturn(List.of(lingerie, child));
        rule = new AppHiddenCategories(categories);
    }

    @AfterEach
    void clear() {
        PaymentClientHolder.clear();
    }

    private static ProductEntity productOf(UUID category) {
        CategoryEntity c = new CategoryEntity();
        c.setId(category);
        ProductEntity p = new ProductEntity();
        p.setCategory(category == null ? null : c);
        return p;
    }

    @Test
    @DisplayName("sin cabecera X-Client (web) no se oculta nada y no se consulta la base")
    void theWebDoesNotChange() {
        assertThat(rule.isActiveEntry()).isFalse();
        assertThat(rule.hiddenOnes()).isEmpty();
        assertThat(rule.hidden(lingerie)).isFalse();
        assertThat(rule.masked(productOf(child))).isFalse();
        assertThatCode(() -> rule.requireVisible(lingerie)).doesNotThrowAnyException();
        assertThat(rule.cacheKey()).isEqualTo("web");
        verify(categories, times(0)).idsHiddenInApp();
    }

    @Test
    @DisplayName("con X-Client: mobile se ocultan la categoría marcada y sus descendientes, y solo ellas")
    void appHidesTheTree() {
        PaymentClientHolder.set("mobile");

        assertThat(rule.isActiveEntry()).isTrue();
        assertThat(rule.hidden(lingerie)).isTrue();
        assertThat(rule.hidden(child)).isTrue();
        assertThat(rule.hidden(visible)).isFalse();
        assertThat(rule.masked(productOf(child))).isTrue();
        assertThat(rule.masked(productOf(visible))).isFalse();
        assertThat(rule.cacheKey()).isEqualTo("app");
    }

    @Test
    @DisplayName("un producto sin categoría o un id nulo nunca se oculta (no es NPE ni 404)")
    void nulls() {
        PaymentClientHolder.set("mobile");

        assertThat(rule.masked(productOf(null))).isFalse();
        assertThat(rule.masked(null)).isFalse();
        assertThat(rule.hidden(null)).isFalse();
    }

    @Test
    @DisplayName("requireVisible lanza NotFound para una categoría oculta: la ficha da 404, no 403")
    void requireVisible() {
        PaymentClientHolder.set("mobile");

        assertThatThrownBy(() -> rule.requireVisible(child)).isInstanceOf(NotFoundException.class);
        assertThatCode(() -> rule.requireVisible(visible)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("una cabecera desconocida cuenta como web")
    void unknownHeader() {
        PaymentClientHolder.set("iphone-de-juguete");

        assertThat(rule.isActiveEntry()).isFalse();
    }

    @Test
    @DisplayName("para las consultas, la web recibe un conjunto con un id nulo-uuid (NOT IN no admite vacío) y la app, el real")
    void idsForQuery() {
        assertThat(rule.idsForQuery()).containsExactly(new UUID(0, 0));

        PaymentClientHolder.set("mobile");
        assertThat(rule.idsForQuery()).containsExactlyInAnyOrder(lingerie, child);
    }

    @Test
    @DisplayName("el conjunto se cachea: varias peticiones de la app leen la base una sola vez")
    void cache() {
        PaymentClientHolder.set("mobile");

        rule.hiddenOnes();
        rule.hiddenOnes();
        rule.hidden(lingerie);

        verify(categories, times(1)).idsHiddenInApp();
    }

    @Test
    @DisplayName("invalidar fuerza a releer, para que un cambio de marca no espere al TTL")
    void invalidate() {
        PaymentClientHolder.set("mobile");
        rule.hiddenOnes();
        rule.invalidate();
        rule.hiddenOnes();

        verify(categories, times(2)).idsHiddenInApp();
    }
}
