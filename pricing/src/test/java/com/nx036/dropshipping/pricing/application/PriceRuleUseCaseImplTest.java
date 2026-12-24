package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.pricing.application.mapper.PriceRuleUpdateMapper;
import com.nx036.dropshipping.pricing.application.usecase.impl.PriceRuleUseCaseImpl;
import com.nx036.dropshipping.pricing.domain.enums.MarginType;
import com.nx036.dropshipping.pricing.domain.model.PriceRule;
import com.nx036.dropshipping.pricing.domain.repository.PriceRuleRepository;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PriceRuleUseCaseImplTest {

    @Mock
    PriceRuleRepository priceRuleRepository;
    @Mock
    PriceRuleUpdateMapper priceRuleUpdateMapper;
    /** Una regla de margen cambia el precio en TODAS las réplicas, no solo en la que atendió el PUT. */
    @Mock
    CrossReplicaPriceInvalidation invalidation;
    @InjectMocks
    PriceRuleUseCaseImpl useCase;

    @Test
    void save_persistsAndFlushesMarginCache() {
        PriceRule model = PriceRule.builder().marginType(MarginType.PERCENTAGE).build();
        when(priceRuleRepository.save(model)).thenReturn(model.withId(UUID.randomUUID()));

        PriceRule saved = useCase.save(model);

        assertThat(saved.getId()).isNotNull();
        verify(priceRuleRepository).save(model);
        verify(invalidation).invalidateEverywhereAfterCommit();
    }

    @Test
    void getById_throwsWhenMissing() {
        UUID id = UUID.randomUUID();
        when(priceRuleRepository.getById(id)).thenReturn(null);

        assertThatThrownBy(() -> useCase.getById(id)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void update_appliesPartialUpdatePersistsAndFlushes() {
        UUID id = UUID.randomUUID();
        PriceRule existing = PriceRule.builder().id(id).position(1).build();
        PriceRule incoming = PriceRule.builder().position(2).build();
        when(priceRuleRepository.getById(id)).thenReturn(existing);
        when(priceRuleRepository.update(existing)).thenReturn(existing);

        useCase.update(incoming, id);

        verify(priceRuleUpdateMapper).updateFromModel(incoming, existing);
        verify(priceRuleRepository).update(existing);
        verify(invalidation).invalidateEverywhereAfterCommit();
    }

    @Test
    void toggle_setActive_delete_notifyAllReplicas() {
        UUID id = UUID.randomUUID();
        PriceRule existing = PriceRule.builder().id(id).active(true).build();
        when(priceRuleRepository.getById(id)).thenReturn(existing);
        when(priceRuleRepository.update(existing)).thenReturn(existing);

        useCase.toggle(id);
        useCase.setActive(id, true);
        useCase.delete(id);

        verify(priceRuleRepository).delete(id);
        verify(invalidation, org.mockito.Mockito.times(3)).invalidateEverywhereAfterCommit();
    }
}
