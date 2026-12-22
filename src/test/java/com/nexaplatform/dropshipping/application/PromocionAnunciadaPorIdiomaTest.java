package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.AvisoEnElIdioma;
import com.nexaplatform.dropshipping.application.service.PromotionAdminService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase.TextoDeAviso;
import com.nexaplatform.dropshipping.application.usecase.impl.NotificationUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.PromotionKind;
import com.nexaplatform.dropshipping.domain.enums.PromotionScope;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionTargetEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Qué se rompía: el aviso «Ya está activa: -10% en toda la tienda» salía en español para TODOS los usuarios, y
 * con una rebaja de categorías los nombres salían en chino (se leía {@code nameZh}). Un comprador alemán
 * recibía el aviso y el push en español.
 */
class PromocionAnunciadaPorIdiomaTest {

    private final NotificationUseCase useCase = mock(NotificationUseCase.class);
    private final PromotionTargetRepository targets = mock(PromotionTargetRepository.class);
    private final CategoryRepository categorias = mock(CategoryRepository.class);
    private final PromotionAdminService admin = new PromotionAdminService(mock(PromotionRepository.class), targets,
            categorias, useCase, mock(InvalidacionDePreciosEntreReplicas.class));

    @SuppressWarnings("unchecked")
    private Function<String, TextoDeAviso> anunciar(PromotionEntity p) {
        ArgumentCaptor<Function<String, TextoDeAviso>> captor = ArgumentCaptor.forClass(Function.class);
        when(useCase.broadcast(captor.capture(), eq("PROMOTION_STARTED"))).thenReturn(1);
        admin.announce(p);
        return captor.getValue();
    }

    private static PromotionEntity rebaja(PromotionScope alcance) {
        return PromotionEntity.builder().id(UUID.randomUUID()).name("Black Friday").kind(PromotionKind.SEASONAL)
                .scope(alcance).percentOff(BigDecimal.TEN).active(true).createdAt(Instant.now()).build();
    }

    @Test
    void elCuerpoSaleEnElIdiomaDeCadaUsuario() {
        Function<String, TextoDeAviso> texto = anunciar(rebaja(PromotionScope.ALL));

        assertThat(texto.apply("es").body()).isEqualTo("Ya está activa: -10% en toda la tienda.");
        assertThat(texto.apply("de").body()).isEqualTo("Ab jetzt aktiv: -10% auf den gesamten Shop.");
        assertThat(texto.apply("pt").body()).isEqualTo("Já está ativa: -10% em toda a loja.");
        assertThat(texto.apply("zh").body()).contains("整个商店").doesNotContain("Ya está");
        // El nombre de la promoción lo escribe el admin: es el mismo en todos.
        assertThat(texto.apply("fr").title()).isEqualTo("Black Friday");
    }

    @Test
    void conFechaDeFinSeAnadeElHastaEnSuIdioma() {
        PromotionEntity p = rebaja(PromotionScope.ALL);
        p.setEndsAt(Instant.parse("2026-12-31T10:00:00Z"));

        Function<String, TextoDeAviso> texto = anunciar(p);

        assertThat(texto.apply("it").body()).endsWith("Fino al 2026-12-31.");
        assertThat(texto.apply("nl").body()).endsWith("Tot 2026-12-31.");
    }

    @Test
    void losNombresDeCategoriaSalenEnElIdiomaDelUsuarioYNuncaEnChino() {
        PromotionEntity p = rebaja(PromotionScope.CATEGORY);
        UUID cat = UUID.randomUUID();
        when(targets.findByPromotionId(p.getId()))
                .thenReturn(List.of(PromotionTargetEntity.builder().promotionId(p.getId()).categoryId(cat).build()));
        CategoryEntity c = CategoryEntity.builder().slug("zapatos").nameZh("鞋子").translations(new ArrayList<>())
                .build();
        c.getTranslations().add(CategoryTranslationEntity.builder().category(c).language("es").name("Zapatos").build());
        c.getTranslations().add(CategoryTranslationEntity.builder().category(c).language("de").name("Schuhe").build());
        when(categorias.findById(cat)).thenReturn(Optional.of(c));

        Function<String, TextoDeAviso> texto = anunciar(p);

        assertThat(texto.apply("de").body()).contains("Schuhe").doesNotContain("鞋子");
        assertThat(texto.apply("es").body()).contains("Zapatos");
        // Sin traducción a ese idioma: se cae al español, nunca al chino.
        assertThat(texto.apply("nl").body()).contains("Zapatos").doesNotContain("鞋子");
    }

    @Test
    void variosProductosSeCuentanEnPluralYUnoEnSingular() {
        PromotionEntity p = rebaja(PromotionScope.PRODUCT);
        when(targets.findByPromotionId(p.getId())).thenReturn(
                List.of(PromotionTargetEntity.builder().promotionId(p.getId()).productId(UUID.randomUUID()).build(),
                        PromotionTargetEntity.builder().promotionId(p.getId()).productId(UUID.randomUUID()).build()));

        assertThat(anunciar(p).apply("en").body()).isEqualTo("It's live now: -10% on 2 products.");
    }

    @Test
    void broadcastPorIdiomaGuardaACadaUsuarioSuTextoYCalculaCadaIdiomaUnaVez() {
        NotificationRepository repo = mock(NotificationRepository.class);
        UserRepository usuarios = mock(UserRepository.class);
        NotificationUseCaseImpl impl = new NotificationUseCaseImpl(repo, usuarios, mock(EmailQueueService.class));
        UUID ana = UUID.randomUUID();
        UUID hans = UUID.randomUUID();
        UUID otroAleman = UUID.randomUUID();
        UUID sinIdioma = UUID.randomUUID();
        when(usuarios.findAll()).thenReturn(
                List.of(User.builder().id(ana).language("es").build(), User.builder().id(hans).language("de").build(),
                        User.builder().id(otroAleman).language("DE").build(), User.builder().id(sinIdioma).build()));
        AtomicInteger llamadas = new AtomicInteger();

        int n = impl.broadcast(lang -> {
            llamadas.incrementAndGet();
            return new TextoDeAviso("T", "cuerpo-" + lang);
        }, "PROMOTION_STARTED");

        assertThat(n).isEqualTo(4);
        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(repo, times(4)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(PlatformNotification::getBody).containsExactly("cuerpo-es",
                "cuerpo-de", "cuerpo-de", "cuerpo-es");
        // Los ocho textos se calculan una sola vez, no uno por usuario.
        assertThat(llamadas.get()).isEqualTo(8);
        // Y van guardados: quien cambia la web a francés lee la campaña en francés.
        AvisoEnElIdioma lector = new AvisoEnElIdioma(mock(ProductRepository.class), categorias);
        assertThat(lector.en("fr", captor.getAllValues())).extracting(PlatformNotification::getBody)
                .containsOnly("cuerpo-fr");
    }
}
