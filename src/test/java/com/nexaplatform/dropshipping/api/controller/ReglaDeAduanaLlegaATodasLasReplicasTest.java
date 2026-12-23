package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CountryCustomsRuleEntity;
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
class ReglaDeAduanaLlegaATodasLasReplicasTest {

    @Test
    void editarLaReglaAvisaATodasLasReplicasDespuesDeGuardarla() {
        CustomsValuationService aduana = mock(CustomsValuationService.class);
        InvalidacionDePreciosEntreReplicas invalidacion = mock(InvalidacionDePreciosEntreReplicas.class);
        when(aduana.upsert(any(), any(), any(), any(), any()))
                .thenReturn(CountryCustomsRuleEntity.builder().countryCode("ES").build());

        new AdminCountryCustomsController(aduana, invalidacion).upsert("ES",
                new AdminCountryCustomsController.UpsertCustomsRuleDtoIn("DDP", BigDecimal.ZERO, "EUR", "ALLOW", 0, 0,
                        0, 0, null, new BigDecimal("5"), "EUR", null, true));

        InOrder orden = inOrder(aduana, invalidacion);
        orden.verify(aduana).upsert(any(), any(), any(), any(), any());
        orden.verify(invalidacion).invalidarEnTodas();
    }
}
