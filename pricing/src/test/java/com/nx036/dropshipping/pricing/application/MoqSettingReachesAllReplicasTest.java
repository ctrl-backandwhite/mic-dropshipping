package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupMemberRepository;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PriceRuleRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Cambiar el ajuste MOQ en el panel cambia el precio de todos los productos con pedido mínimo, y tiene que
 * verse en TODAS las réplicas. Hasta el 17-dic-2026 solo se olvidaba la caché de reglas de la réplica que
 * atendía el PUT: las fichas y listados ya calculados seguían con el precio viejo en todas, sin ningún error.
 */
class MoqSettingReachesAllReplicasTest {

    @Test
    @DisplayName("guardar el ajuste MOQ avisa a todas las réplicas tras el commit")
    void notifiesAllReplicas() {
        MoqMarginSettingRepository moq = mock(MoqMarginSettingRepository.class);
        when(moq.findById((short) 1)).thenReturn(Optional.empty());
        CrossReplicaPriceInvalidation invalidation = mock(CrossReplicaPriceInvalidation.class);
        MarginService service = new MarginService(mock(PriceRuleRepository.class),
                mock(ProductGroupMemberRepository.class), mock(CategoryGroupMemberRepository.class), moq, invalidation,
                mock(CategoryRepository.class));

        service.updateMoqMargin(true, new BigDecimal("25"));

        verify(invalidation).invalidateEverywhereAfterCommit();
    }
}
