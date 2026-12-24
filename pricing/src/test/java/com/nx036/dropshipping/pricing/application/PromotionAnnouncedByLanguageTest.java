package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.port.CatalogNames;
import com.nx036.dropshipping.messaging.application.service.LocalizedNotice;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.messaging.application.usecase.impl.NotificationUseCaseImpl;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.pricing.application.service.PromotionAdminService;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionTargetEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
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
class PromotionAnnouncedByLanguageTest {

    private final NotificationUseCase useCase = mock(NotificationUseCase.class);
    private final PromotionTargetRepository targets = mock(PromotionTargetRepository.class);
    private final CategoryRepository categories = mock(CategoryRepository.class);
    private final PromotionAdminService admin = new PromotionAdminService(mock(PromotionRepository.class), targets,
            categories, useCase, mock(CrossReplicaPriceInvalidation.class));

    @SuppressWarnings("unchecked")
    private Function<String, NoticeText> announce(PromotionEntity p) {
        ArgumentCaptor<Function<String, NoticeText>> captor = ArgumentCaptor.forClass(Function.class);
        when(useCase.broadcast(captor.capture(), eq("PROMOTION_STARTED"))).thenReturn(1);
        admin.announce(p);
        return captor.getValue();
    }

    private static PromotionEntity discount(PromotionScope scope) {
        return PromotionEntity.builder().id(UUID.randomUUID()).name("Black Friday").kind(PromotionKind.SEASONAL)
                .scope(scope).percentOff(BigDecimal.TEN).active(true).createdAt(Instant.now()).build();
    }

    @Test
    void theBodyComesInEachUsersLanguage() {
        Function<String, NoticeText> text = announce(discount(PromotionScope.ALL));

        assertThat(text.apply("es").body()).isEqualTo("Ya está activa: -10% en toda la tienda.");
        assertThat(text.apply("de").body()).isEqualTo("Ab jetzt aktiv: -10% auf den gesamten Shop.");
        assertThat(text.apply("pt").body()).isEqualTo("Já está ativa: -10% em toda a loja.");
        assertThat(text.apply("zh").body()).contains("整个商店").doesNotContain("Ya está");
        // El nombre de la promoción lo escribe el admin: es el mismo en todos.
        assertThat(text.apply("fr").title()).isEqualTo("Black Friday");
    }

    @Test
    void withEndDateTheUntilIsAddedInTheirLanguage() {
        PromotionEntity p = discount(PromotionScope.ALL);
        p.setEndsAt(Instant.parse("2026-12-31T10:00:00Z"));

        Function<String, NoticeText> text = announce(p);

        assertThat(text.apply("it").body()).endsWith("Fino al 2026-12-31.");
        assertThat(text.apply("nl").body()).endsWith("Tot 2026-12-31.");
    }

    @Test
    void categoryNamesComeInTheUsersLanguageAndNeverInChinese() {
        PromotionEntity p = discount(PromotionScope.CATEGORY);
        UUID cat = UUID.randomUUID();
        when(targets.findByPromotionId(p.getId()))
                .thenReturn(List.of(PromotionTargetEntity.builder().promotionId(p.getId()).categoryId(cat).build()));
        CategoryEntity c = CategoryEntity.builder().slug("zapatos").nameZh("鞋子").translations(new ArrayList<>())
                .build();
        c.getTranslations().add(CategoryTranslationEntity.builder().category(c).language("es").name("Zapatos").build());
        c.getTranslations().add(CategoryTranslationEntity.builder().category(c).language("de").name("Schuhe").build());
        when(categories.findById(cat)).thenReturn(Optional.of(c));

        Function<String, NoticeText> text = announce(p);

        assertThat(text.apply("de").body()).contains("Schuhe").doesNotContain("鞋子");
        assertThat(text.apply("es").body()).contains("Zapatos");
        // Sin traducción a ese idioma: se cae al español, nunca al chino.
        assertThat(text.apply("nl").body()).contains("Zapatos").doesNotContain("鞋子");
    }

    @Test
    void severalProductsAreCountedInPluralAndOneInSingular() {
        PromotionEntity p = discount(PromotionScope.PRODUCT);
        when(targets.findByPromotionId(p.getId())).thenReturn(
                List.of(PromotionTargetEntity.builder().promotionId(p.getId()).productId(UUID.randomUUID()).build(),
                        PromotionTargetEntity.builder().promotionId(p.getId()).productId(UUID.randomUUID()).build()));

        assertThat(announce(p).apply("en").body()).isEqualTo("It's live now: -10% on 2 products.");
    }

    @Test
    void localizedBroadcastStoresEachUsersTextAndComputesEachLanguageOnce() {
        NotificationRepository repo = mock(NotificationRepository.class);
        UserRepository users = mock(UserRepository.class);
        NotificationUseCaseImpl impl = new NotificationUseCaseImpl(repo, users, mock(EmailQueueService.class));
        UUID ana = UUID.randomUUID();
        UUID hans = UUID.randomUUID();
        UUID anotherGerman = UUID.randomUUID();
        UUID withoutLanguage = UUID.randomUUID();
        when(users.findAll()).thenReturn(List.of(User.builder().id(ana).language("es").build(),
                User.builder().id(hans).language("de").build(), User.builder().id(anotherGerman).language("DE").build(),
                User.builder().id(withoutLanguage).build()));
        AtomicInteger calls = new AtomicInteger();

        int n = impl.broadcast(lang -> {
            calls.incrementAndGet();
            return new NoticeText("T", "cuerpo-" + lang);
        }, "PROMOTION_STARTED");

        assertThat(n).isEqualTo(4);
        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(repo, times(4)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(PlatformNotification::getBody).containsExactly("cuerpo-es",
                "cuerpo-de", "cuerpo-de", "cuerpo-es");
        // Los ocho textos se calculan una sola vez, no uno por usuario.
        assertThat(calls.get()).isEqualTo(8);
        // Y van guardados: quien cambia la web a francés lee la campaña en francés.
        LocalizedNotice lector = new LocalizedNotice(mock(CatalogNames.class));
        assertThat(lector.en("fr", captor.getAllValues())).extracting(PlatformNotification::getBody)
                .containsOnly("cuerpo-fr");
    }
}
