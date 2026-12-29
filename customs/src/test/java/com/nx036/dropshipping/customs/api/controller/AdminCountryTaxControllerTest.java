package com.nx036.dropshipping.customs.api.controller;

import com.nx036.dropshipping.catalog.application.port.PriceInvalidation;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CountryTaxRateEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** El IVA va dentro de los precios: tocar un tipo los cambia en todas las réplicas, y después de guardarlo. */
class AdminCountryTaxControllerTest {

    private final CountryTaxService taxes = mock(CountryTaxService.class);
    private final PriceInvalidation invalidation = mock(PriceInvalidation.class);
    private final AdminCountryTaxController controller = new AdminCountryTaxController(taxes, invalidation);

    @Test
    @DisplayName("Al guardar un tipo se avisa a todas las réplicas, con el dato ya guardado")
    void savingARateInvalidatesPricesEverywhere() {
        when(taxes.upsert("ES", "IVA", 1000, true)).thenReturn(new CountryTaxRateEntity());

        controller.upsert("ES", new AdminCountryTaxController.UpsertTaxDtoIn("IVA", 1000, true));

        InOrder order = inOrder(taxes, invalidation);
        order.verify(taxes).upsert("ES", "IVA", 1000, true);
        order.verify(invalidation).invalidateEverywhere();
    }

    @Test
    @DisplayName("Al borrarlo también")
    void deletingARateInvalidatesPricesEverywhere() {
        controller.delete("ES");

        InOrder order = inOrder(taxes, invalidation);
        order.verify(taxes).delete("ES");
        order.verify(invalidation).invalidateEverywhere();
    }
}
