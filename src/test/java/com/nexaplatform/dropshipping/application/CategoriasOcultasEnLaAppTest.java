package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.service.CategoriasOcultasEnLaApp;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentClientHolder;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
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
class CategoriasOcultasEnLaAppTest {

    private final CategoryRepository categorias = mock(CategoryRepository.class);
    private final UUID lenceria = UUID.randomUUID();
    private final UUID hija = UUID.randomUUID();
    private final UUID visible = UUID.randomUUID();
    private CategoriasOcultasEnLaApp regla;

    @BeforeEach
    void montar() {
        when(categorias.idsOcultosEnLaApp()).thenReturn(List.of(lenceria, hija));
        regla = new CategoriasOcultasEnLaApp(categorias);
    }

    @AfterEach
    void limpiar() {
        PaymentClientHolder.clear();
    }

    private static ProductEntity productoDe(UUID categoria) {
        CategoryEntity c = new CategoryEntity();
        c.setId(categoria);
        ProductEntity p = new ProductEntity();
        p.setCategory(categoria == null ? null : c);
        return p;
    }

    @Test
    @DisplayName("sin cabecera X-Client (web) no se oculta nada y no se consulta la base")
    void laWebNoCambia() {
        assertThat(regla.activa()).isFalse();
        assertThat(regla.ocultas()).isEmpty();
        assertThat(regla.oculta(lenceria)).isFalse();
        assertThat(regla.oculto(productoDe(hija))).isFalse();
        assertThatCode(() -> regla.exigeVisible(lenceria)).doesNotThrowAnyException();
        assertThat(regla.claveDeCache()).isEqualTo("web");
        verify(categorias, times(0)).idsOcultosEnLaApp();
    }

    @Test
    @DisplayName("con X-Client: mobile se ocultan la categoría marcada y sus descendientes, y solo ellas")
    void laAppOcultaElArbol() {
        PaymentClientHolder.set("mobile");

        assertThat(regla.activa()).isTrue();
        assertThat(regla.oculta(lenceria)).isTrue();
        assertThat(regla.oculta(hija)).isTrue();
        assertThat(regla.oculta(visible)).isFalse();
        assertThat(regla.oculto(productoDe(hija))).isTrue();
        assertThat(regla.oculto(productoDe(visible))).isFalse();
        assertThat(regla.claveDeCache()).isEqualTo("app");
    }

    @Test
    @DisplayName("un producto sin categoría o un id nulo nunca se oculta (no es NPE ni 404)")
    void nulos() {
        PaymentClientHolder.set("mobile");

        assertThat(regla.oculto(productoDe(null))).isFalse();
        assertThat(regla.oculto(null)).isFalse();
        assertThat(regla.oculta(null)).isFalse();
    }

    @Test
    @DisplayName("exigeVisible lanza NotFound para una categoría oculta: la ficha da 404, no 403")
    void exigeVisible() {
        PaymentClientHolder.set("mobile");

        assertThatThrownBy(() -> regla.exigeVisible(hija)).isInstanceOf(NotFoundException.class);
        assertThatCode(() -> regla.exigeVisible(visible)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("una cabecera desconocida cuenta como web")
    void cabeceraDesconocida() {
        PaymentClientHolder.set("iphone-de-juguete");

        assertThat(regla.activa()).isFalse();
    }

    @Test
    @DisplayName("para las consultas, la web recibe un conjunto con un id nulo-uuid (NOT IN no admite vacío) y la app, el real")
    void idsParaConsulta() {
        assertThat(regla.idsParaConsulta()).containsExactly(new UUID(0, 0));

        PaymentClientHolder.set("mobile");
        assertThat(regla.idsParaConsulta()).containsExactlyInAnyOrder(lenceria, hija);
    }

    @Test
    @DisplayName("el conjunto se cachea: varias peticiones de la app leen la base una sola vez")
    void cache() {
        PaymentClientHolder.set("mobile");

        regla.ocultas();
        regla.ocultas();
        regla.oculta(lenceria);

        verify(categorias, times(1)).idsOcultosEnLaApp();
    }

    @Test
    @DisplayName("invalidar fuerza a releer, para que un cambio de marca no espere al TTL")
    void invalidar() {
        PaymentClientHolder.set("mobile");
        regla.ocultas();
        regla.invalida();
        regla.ocultas();

        verify(categorias, times(2)).idsOcultosEnLaApp();
    }
}
