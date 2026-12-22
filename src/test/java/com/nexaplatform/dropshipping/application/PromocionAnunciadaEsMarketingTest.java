package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.PromotionAdminService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase.TextoDeAviso;
import com.nexaplatform.dropshipping.application.usecase.impl.NotificationUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.PromotionKind;
import com.nexaplatform.dropshipping.domain.enums.PromotionScope;
import com.nexaplatform.dropshipping.domain.enums.PushCategory;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionTargetRepository;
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
class PromocionAnunciadaEsMarketingTest {

    @Test
    void anunciarUnaRebajaUsaElTipoDePromocion() {
        NotificationUseCase useCase = mock(NotificationUseCase.class);
        PromotionAdminService admin = new PromotionAdminService(mock(PromotionRepository.class),
                mock(PromotionTargetRepository.class), mock(CategoryRepository.class), useCase,
                mock(InvalidacionDePreciosEntreReplicas.class));
        PromotionEntity p = PromotionEntity.builder().id(UUID.randomUUID()).name("Black Friday")
                .kind(PromotionKind.SEASONAL).scope(PromotionScope.ALL).percentOff(BigDecimal.TEN).active(true)
                .createdAt(Instant.now()).build();
        when(useCase.broadcast(any(java.util.function.Function.class), eq("PROMOTION_STARTED"))).thenReturn(3);

        assertThat(admin.announce(p)).isEqualTo(3);

        verify(useCase).broadcast(any(java.util.function.Function.class), eq("PROMOTION_STARTED"));
    }

    @Test
    void elTipoDePromocionYElBroadcastDelAdminSonMarketing() {
        assertThat(PushCategory.deTipo("PROMOTION_STARTED")).isEqualTo(PushCategory.MARKETING);
        assertThat(PushCategory.deTipo("ADMIN_BROADCAST")).isEqualTo(PushCategory.MARKETING);
    }

    @Test
    void broadcastGuardaUnAvisoPorUsuarioConElTipoPedido() {
        NotificationRepository repo = mock(NotificationRepository.class);
        UserRepository usuarios = mock(UserRepository.class);
        NotificationUseCaseImpl useCase = new NotificationUseCaseImpl(repo, usuarios, mock(EmailQueueService.class));
        when(usuarios.findAll()).thenReturn(
                List.of(User.builder().id(UUID.randomUUID()).build(), User.builder().id(UUID.randomUUID()).build()));

        assertThat(useCase.broadcast(l -> new TextoDeAviso("T", "B"), "PROMOTION_STARTED")).isEqualTo(2);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(repo, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(n -> {
            assertThat(n.getEventType()).isEqualTo("PROMOTION_STARTED");
            assertThat(n.getTitle()).isEqualTo("T");
        });
    }
}
