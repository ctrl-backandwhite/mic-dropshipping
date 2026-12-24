package com.nx036.dropshipping.application;

import com.nx036.dropshipping.application.service.MarginService;
import com.nx036.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nx036.dropshipping.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.PriceRuleRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.ProductGroupMemberRepository;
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
class AjusteMoqLlegaATodasLasReplicasTest {

    @Test
    @DisplayName("guardar el ajuste MOQ avisa a todas las réplicas tras el commit")
    void avisaATodasLasReplicas() {
        MoqMarginSettingRepository moq = mock(MoqMarginSettingRepository.class);
        when(moq.findById((short) 1)).thenReturn(Optional.empty());
        InvalidacionDePreciosEntreReplicas invalidacion = mock(InvalidacionDePreciosEntreReplicas.class);
        MarginService servicio = new MarginService(mock(PriceRuleRepository.class),
                mock(ProductGroupMemberRepository.class), mock(CategoryGroupMemberRepository.class), moq, invalidacion,
                mock(CategoryRepository.class));

        servicio.updateMoqMargin(true, new BigDecimal("25"));

        verify(invalidacion).invalidarEnTodasTrasCommit();
    }
}
