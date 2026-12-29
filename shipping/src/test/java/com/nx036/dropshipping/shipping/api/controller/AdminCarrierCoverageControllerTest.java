package com.nx036.dropshipping.shipping.api.controller;

import com.nx036.dropshipping.catalog.application.port.PriceInvalidation;
import com.nx036.dropshipping.shipping.application.service.CarrierCoverageService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Un destino que se abre o se cierra pone o quita el IVA de sus precios. */
class AdminCarrierCoverageControllerTest {

    private final CarrierCoverageService coverage = mock(CarrierCoverageService.class);
    private final PriceInvalidation invalidation = mock(PriceInvalidation.class);
    private final AdminCarrierCoverageController controller = new AdminCarrierCoverageController(coverage,
            invalidation);

    @Test
    @DisplayName("Al guardar un destino se avisa a todas las réplicas")
    void savingADestinationInvalidatesPrices() {
        when(coverage.upsert(any())).thenReturn(new CarrierShippingZoneEntity());

        controller.upsert("YUNEXPRESS", "ES",
                new AdminCarrierCoverageController.UpsertCarrierCoverageDtoIn("España", "EU", 0, 0, 5, 8, true));

        verify(invalidation).invalidateEverywhere();
    }

    @Test
    @DisplayName("Al borrarlo también, pero no si no había nada que borrar")
    void deletingInvalidatesOnlyIfSomethingWasDeleted() {
        assertThat(controller.delete("YUNEXPRESS", "XX").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(invalidation);

        when(coverage.delete("YUNEXPRESS", "ES")).thenReturn(true);
        assertThat(controller.delete("YUNEXPRESS", "ES").getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(invalidation).invalidateEverywhere();
    }
}
