package com.nx036.dropshipping.pricing.api.controller;

import com.nx036.dropshipping.customs.api.controller.AdminCountryCustomsController;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CountryCustomsRuleEntity;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cambiar la aduana de un país cambia precios: decide si se cobra la bolsa de arancel. La regla vive en la memoria de
 * cada réplica, así que sin el aviso las demás cobrarían con la anterior hasta media hora.
 */
class CustomsRuleReachesAllReplicasTest {

    @Test
    void editingTheRuleNotifiesAllReplicasAfterSavingIt() {
        CustomsValuationService customs = mock(CustomsValuationService.class);
        CrossReplicaPriceInvalidation invalidation = mock(CrossReplicaPriceInvalidation.class);
        when(customs.upsert(any(), any(), any(), any(), any()))
                .thenReturn(CountryCustomsRuleEntity.builder().countryCode("ES").build());

        new AdminCountryCustomsController(customs, invalidation).upsert("ES",
                new AdminCountryCustomsController.UpsertCustomsRuleDtoIn("DDP", BigDecimal.ZERO, "EUR", "ALLOW", 0, 0,
                        0, 0, null, new BigDecimal("5"), "EUR", null, true));

        InOrder order = inOrder(customs, invalidation);
        order.verify(customs).upsert(any(), any(), any(), any(), any());
        order.verify(invalidation).invalidateEverywhere();
    }
}
