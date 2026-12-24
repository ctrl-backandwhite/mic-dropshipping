package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.pricing.api.dto.in.AdminPromotionDtoIn;
import com.nx036.dropshipping.pricing.application.service.PromotionAdminService;
import com.nx036.dropshipping.pricing.domain.enums.PromotionKind;
import com.nx036.dropshipping.pricing.domain.enums.PromotionScope;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tocar una promoción vacía las cachés con precio y avisa a las demás réplicas.
 *
 * <p>Qué se rompía en producción: la portada ({@code home-sections}) seguía enseñando la rebaja vieja hasta cinco
 * minutos, y la otra réplica sirvió precios viejos hasta veinte sin ningún error.
 */
class PromotionAdminServiceCachesTest {

    private final PromotionRepository promotionRepository = mock(PromotionRepository.class);
    private final CrossReplicaPriceInvalidation invalidation = mock(CrossReplicaPriceInvalidation.class);
    private PromotionAdminService admin;
    private PromotionEntity existing;

    @BeforeEach
    void prepare() {
        admin = new PromotionAdminService(promotionRepository, mock(PromotionTargetRepository.class),
                mock(CategoryRepository.class), mock(NotificationUseCase.class), invalidation);
        existing = PromotionEntity.builder().id(UUID.randomUUID()).name("X").kind(PromotionKind.SEASONAL)
                .scope(PromotionScope.ALL).percentOff(BigDecimal.TEN).active(true).createdAt(Instant.now()).build();
        when(promotionRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(promotionRepository.save(any(PromotionEntity.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static List<String> cachesItClears(String method) {
        Method m = Arrays.stream(PromotionAdminService.class.getDeclaredMethods())
                .filter(x -> x.getName().equals(method)).findFirst().orElseThrow();
        return Arrays.stream(m.getAnnotation(Caching.class).evict()).map(CacheEvict::value).flatMap(Arrays::stream)
                .toList();
    }

    @Test
    @DisplayName("crear, editar, pausar y borrar vacían también la portada")
    void clearTheHomePage() {
        for (String method : List.of("create", "update", "toggle", "delete")) {
            assertThat(cachesItClears(method)).as(method).contains(CacheNames.CACHE_HOME_SECTIONS,
                    CacheNames.CACHE_PRICING_AMOUNT, CacheNames.CACHE_PRODUCT_DETAIL, CacheNames.CACHE_PRODUCT_SUMMARY,
                    CacheNames.CACHE_PRODUCT_LIST, CacheNames.CACHE_SEARCH);
        }
    }

    @Test
    @DisplayName("crear, editar, pausar y borrar avisan a las demás réplicas")
    void notifyTheReplicas() {
        AdminPromotionDtoIn req = AdminPromotionDtoIn.builder().name("N").kind("SEASONAL").scope("ALL")
                .percentOff(BigDecimal.TEN).build();

        admin.create(req);
        admin.update(existing.getId(), req);
        admin.toggle(existing.getId());
        admin.delete(existing.getId());

        verify(invalidation, times(4)).publishAfterCommit();
    }
}
