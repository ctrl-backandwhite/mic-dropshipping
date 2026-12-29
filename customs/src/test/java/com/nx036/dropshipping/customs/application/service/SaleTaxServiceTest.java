package com.nx036.dropshipping.customs.application.service;

import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.customs.application.port.DestinationCoverage;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SaleTaxServiceTest {

    private final CountryTaxService taxes = mock(CountryTaxService.class);
    private final CustomsValuationService customs = mock(CustomsValuationService.class);
    private final DestinationCoverage coverage = mock(DestinationCoverage.class);
    private final SaleTaxService service = new SaleTaxService(taxes, customs, coverage);

    private void country(String code, TaxMode regime, int rateBps, boolean reached) {
        when(customs.taxModeFor(code)).thenReturn(regime);
        when(taxes.rateBpsFor(code)).thenReturn(rateBps);
        when(coverage.reaches(code)).thenReturn(reached);
    }

    @Test
    @DisplayName("Donde liquidamos nosotros el impuesto, el precio lo lleva dentro")
    void ddpCountryIncludesTheTax() {
        country("ES", TaxMode.DDP, 2100, true);

        assertThat(service.forBuyer("ES")).isEqualTo(SaleTax.includedAt(2100));
    }

    @Test
    @DisplayName("Donde no lo liquidamos, se paga al recibir")
    void dduCountryPaysOnDelivery() {
        country("CO", TaxMode.DDU, 1900, true);

        assertThat(service.forBuyer("CO")).isEqualTo(SaleTax.onDeliveryAt(1900));
    }

    @Test
    @DisplayName("Un país al que no enviamos ve el precio sin IVA aunque tenga tipo configurado")
    void countryWithoutShippingHasNoTax() {
        country("AR", TaxMode.DDP, 2100, false);

        assertThat(service.forBuyer("AR")).isEqualTo(SaleTax.NONE);
        assertThat(service.forBuyer(null)).isEqualTo(SaleTax.NONE);
        assertThat(service.forBuyer(" ")).isEqualTo(SaleTax.NONE);
    }
}
