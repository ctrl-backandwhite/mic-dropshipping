package com.nx036.dropshipping.pricing;

import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.customs.application.service.SaleTaxService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/** El IVA de quien compra, fijado para una prueba. */
public final class SaleTaxes {

    private SaleTaxes() {
    }

    public static SaleTaxService none() {
        return always(SaleTax.NONE);
    }

    public static SaleTaxService always(SaleTax saleTax) {
        SaleTaxService service = mock(SaleTaxService.class);
        lenient().when(service.forBuyer(any())).thenReturn(saleTax);
        return service;
    }
}
