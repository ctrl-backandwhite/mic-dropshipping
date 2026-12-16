package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.in.AdminPromotionDtoIn;
import com.nexaplatform.dropshipping.application.service.PromotionAdminService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.domain.enums.PromotionKind;
import com.nexaplatform.dropshipping.domain.enums.PromotionScope;
import com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionTargetRepository;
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
    private final InvalidacionDePreciosEntreReplicas invalidacion = mock(InvalidacionDePreciosEntreReplicas.class);
    private PromotionAdminService admin;
    private PromotionEntity existente;

    @BeforeEach
    void preparar() {
        admin = new PromotionAdminService(promotionRepository, mock(PromotionTargetRepository.class),
                mock(CategoryRepository.class), mock(NotificationUseCase.class), invalidacion);
        existente = PromotionEntity.builder().id(UUID.randomUUID()).name("X").kind(PromotionKind.SEASONAL)
                .scope(PromotionScope.ALL).percentOff(BigDecimal.TEN).active(true).createdAt(Instant.now()).build();
        when(promotionRepository.findById(existente.getId())).thenReturn(Optional.of(existente));
        when(promotionRepository.save(any(PromotionEntity.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static List<String> cachesQueVacia(String metodo) {
        Method m = Arrays.stream(PromotionAdminService.class.getDeclaredMethods())
                .filter(x -> x.getName().equals(metodo)).findFirst().orElseThrow();
        return Arrays.stream(m.getAnnotation(Caching.class).evict()).map(CacheEvict::value).flatMap(Arrays::stream)
                .toList();
    }

    @Test
    @DisplayName("crear, editar, pausar y borrar vacían también la portada")
    void vacianLaPortada() {
        for (String metodo : List.of("create", "update", "toggle", "delete")) {
            assertThat(cachesQueVacia(metodo)).as(metodo).contains(CacheConfig.CACHE_HOME_SECTIONS,
                    CacheConfig.CACHE_PRICING_AMOUNT, CacheConfig.CACHE_PRODUCT_DETAIL,
                    CacheConfig.CACHE_PRODUCT_SUMMARY, CacheConfig.CACHE_PRODUCT_LIST, CacheConfig.CACHE_SEARCH);
        }
    }

    @Test
    @DisplayName("crear, editar, pausar y borrar avisan a las demás réplicas")
    void avisanALasReplicas() {
        AdminPromotionDtoIn req = AdminPromotionDtoIn.builder().name("N").kind("SEASONAL").scope("ALL")
                .percentOff(BigDecimal.TEN).build();

        admin.create(req);
        admin.update(existente.getId(), req);
        admin.toggle(existente.getId());
        admin.delete(existente.getId());

        verify(invalidacion, times(4)).publicarTrasCommit();
    }
}
