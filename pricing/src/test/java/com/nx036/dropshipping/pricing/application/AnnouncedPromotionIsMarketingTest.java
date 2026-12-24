package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.NoticeText;
import com.nx036.dropshipping.messaging.application.usecase.impl.NotificationUseCaseImpl;
import com.nx036.dropshipping.messaging.domain.enums.PushCategory;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.pricing.application.service.PromotionAdminService;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Qué se rompía: anunciar una rebaja salía como «ADMIN_BROADCAST» a todos y el push iba a TODOS, también a
 * quien se dio de baja de marketing. Ahora lleva su propio tipo, que es MARKETING y por tanto lo filtra el
 * repartidor (el aviso del buzón sigue llegando a todos).
 */
@DisplayName("Rebajas anunciadas · categoría MARKETING")
class AnnouncedPromotionIsMarketingTest {

    @Test
    void announcingADiscountUsesThePromotionType() {
        NotificationUseCase useCase = mock(NotificationUseCase.class);
        PromotionAdminService admin = new PromotionAdminService(mock(PromotionRepository.class),
                mock(PromotionTargetRepository.class), mock(CategoryRepository.class), useCase,
                mock(CrossReplicaPriceInvalidation.class));
        PromotionEntity p = PromotionEntity.builder().id(UUID.randomUUID()).name("Black Friday")
                .kind(PromotionKind.SEASONAL).scope(PromotionScope.ALL).percentOff(BigDecimal.TEN).active(true)
                .createdAt(Instant.now()).build();
        when(useCase.broadcast(any(java.util.function.Function.class), eq("PROMOTION_STARTED"))).thenReturn(3);

        assertThat(admin.announce(p)).isEqualTo(3);

        verify(useCase).broadcast(any(java.util.function.Function.class), eq("PROMOTION_STARTED"));
    }

    @Test
    void thePromotionTypeAndTheAdminBroadcastAreMarketing() {
        assertThat(PushCategory.ofType("PROMOTION_STARTED")).isEqualTo(PushCategory.MARKETING);
        assertThat(PushCategory.ofType("ADMIN_BROADCAST")).isEqualTo(PushCategory.MARKETING);
    }

    @Test
    void broadcastStoresOneNoticePerUserWithTheRequestedType() {
        NotificationRepository repo = mock(NotificationRepository.class);
        UserRepository users = mock(UserRepository.class);
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(repo, users, mock(EmailQueueService.class));
        when(users.findAll()).thenReturn(
                List.of(User.builder().id(UUID.randomUUID()).build(), User.builder().id(UUID.randomUUID()).build()));

        assertThat(useCase.broadcast(l -> new NoticeText("T", "B"), "PROMOTION_STARTED")).isEqualTo(2);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(repo, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(n -> {
            assertThat(n.getEventType()).isEqualTo("PROMOTION_STARTED");
            assertThat(n.getTitle()).isEqualTo("T");
        });
    }
}
