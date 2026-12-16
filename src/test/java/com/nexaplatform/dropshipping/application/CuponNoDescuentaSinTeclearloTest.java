package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.in.AdminPromotionDtoIn;
import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.application.service.PromotionAdminService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.domain.enums.PromotionAudience;
import com.nexaplatform.dropshipping.domain.enums.PromotionKind;
import com.nexaplatform.dropshipping.domain.enums.PromotionScope;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PromotionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRedemptionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionTargetRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Un cupón no rebaja el catálogo sin que se teclee su código.
 *
 * <p>Qué se rompía en producción: una fila con código pero {@code kind=SEASONAL} se trataba como rebaja automática
 * y bajaba el precio de toda la tienda a todo el mundo, sin canjear nada.
 */
class CuponNoDescuentaSinTeclearloTest {

    private final PromotionRepository promotionRepository = mock(PromotionRepository.class);
    private final PromotionTargetRepository targetRepository = mock(PromotionTargetRepository.class);
    private PromotionAdminService admin;

    @BeforeEach
    void preparar() {
        admin = new PromotionAdminService(promotionRepository, targetRepository, mock(CategoryRepository.class),
                mock(NotificationUseCase.class), mock(InvalidacionDePreciosEntreReplicas.class));
        when(promotionRepository.save(any(PromotionEntity.class))).thenAnswer(i -> {
            PromotionEntity p = i.getArgument(0);
            if (p.getId() == null) {
                p.setId(UUID.randomUUID());
            }
            return p;
        });
    }

    private static AdminPromotionDtoIn peticion(String codigo, String kind) {
        return AdminPromotionDtoIn.builder().name("Promo").code(codigo).kind(kind).scope("ALL")
                .percentOff(new BigDecimal("20")).build();
    }

    @Test
    @DisplayName("una promoción SEASONAL con código no rebaja el catálogo")
    void seasonalConCodigoNoRebajaElCatalogo() {
        PromotionEntity conCodigo = PromotionEntity.builder().id(UUID.randomUUID()).name("Con código").code("VERANO")
                .kind(PromotionKind.SEASONAL).scope(PromotionScope.ALL).percentOff(new BigDecimal("30")).active(true)
                .createdAt(Instant.now()).build();
        when(promotionRepository.findLive(any())).thenReturn(List.of(conCodigo));
        PromotionService servicio = new PromotionService(promotionRepository, targetRepository,
                mock(CategoryRepository.class), mock(PromotionRedemptionRepository.class), null);

        PromotionService.Discounted d = servicio.applyAutomatic(new ProductEntity(), new BigDecimal("100.00"), null);

        assertThat(d.applies()).isFalse();
    }

    @Test
    @DisplayName("al guardar, un código fuerza kind COUPON aunque llegue SEASONAL")
    void validateNormalizaAUnCupon() {
        assertThat(admin.create(peticion("verano", "SEASONAL")).getKind()).isEqualTo(PromotionKind.COUPON);
        assertThat(admin.create(peticion("verano2", null)).getKind()).isEqualTo(PromotionKind.COUPON);
    }

    @Test
    @DisplayName("al guardar, un código respeta REFERRAL")
    void conservaReferral() {
        assertThat(admin.create(peticion("amigo", "REFERRAL")).getKind()).isEqualTo(PromotionKind.REFERRAL);
    }

    @Test
    @DisplayName("sin código, un kind no automático se rechaza con BR001")
    void sinCodigoNoValeCoupon() {
        assertThatThrownBy(() -> admin.create(peticion(null, "COUPON"))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> admin.create(peticion("  ", "REFERRAL"))).isInstanceOf(BusinessException.class);
        assertThat(admin.create(peticion(null, "FLASH")).getKind()).isEqualTo(PromotionKind.FLASH);
    }

    @Test
    @DisplayName("la audiencia en blanco es BOTH, una conocida se guarda y una desconocida se rechaza")
    void audiencia() {
        AdminPromotionDtoIn sin = peticion(null, "SEASONAL");
        assertThat(admin.create(sin).getAudience()).isEqualTo(PromotionAudience.BOTH);

        AdminPromotionDtoIn app = peticion(null, "SEASONAL");
        app.setAudience(" app ");
        assertThat(admin.create(app).getAudience()).isEqualTo(PromotionAudience.APP);

        AdminPromotionDtoIn rara = peticion(null, "SEASONAL");
        rara.setAudience("TV");
        assertThatThrownBy(() -> admin.create(rara)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("al editar, la audiencia cambia y en blanco vuelve a BOTH")
    void editarAudiencia() {
        PromotionEntity existente = PromotionEntity.builder().id(UUID.randomUUID()).name("X")
                .kind(PromotionKind.SEASONAL).scope(PromotionScope.ALL).percentOff(BigDecimal.TEN)
                .audience(PromotionAudience.WEB).active(true).createdAt(Instant.now()).build();
        when(promotionRepository.findById(existente.getId())).thenReturn(java.util.Optional.of(existente));
        AdminPromotionDtoIn req = peticion(null, "SEASONAL");

        req.setAudience("APP");
        assertThat(admin.update(existente.getId(), req).getAudience()).isEqualTo(PromotionAudience.APP);
        req.setAudience("");
        assertThat(admin.update(existente.getId(), req).getAudience()).isEqualTo(PromotionAudience.BOTH);
    }
}
