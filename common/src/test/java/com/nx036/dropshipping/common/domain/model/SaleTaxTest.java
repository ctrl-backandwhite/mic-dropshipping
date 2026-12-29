package com.nx036.dropshipping.common.domain.model;

import com.nx036.dropshipping.common.domain.enums.SaleTaxMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SaleTaxTest {

    @ParameterizedTest(name = "{0} céntimos al {1} pb son {2}")
    @DisplayName("Con el IVA dentro, el importe sube y se redondea una sola vez al céntimo más cercano")
    @CsvSource({"1000,2100,1210", "1,2100,1", "3,2100,4", "999,2700,1269", "50,1900,60", "0,2100,0",
            "-1000,2100,-1210"})
    void includedTaxRaisesTheAmount(long net, int rate, long gross) {
        assertThat(SaleTax.includedAt(rate).grossCents(net)).isEqualTo(gross);
    }

    @ParameterizedTest(name = "{0} al {1} pb lleva {2} de IVA")
    @DisplayName("El IVA suelto de un importe es lo que le falta para llevarlo dentro")
    @CsvSource({"500,2100,105", "500,2700,135", "0,2100,0"})
    void taxAloneIsTheDifference(long net, int rate, long tax) {
        assertThat(SaleTax.includedAt(rate).taxCents(net)).isEqualTo(tax);
        assertThat(SaleTax.onDeliveryAt(rate).taxCents(net)).isZero();
    }

    @Test
    @DisplayName("El precio en dólares sale con dos decimales y un precio que falta sigue faltando")
    void grossPriceKeepsTwoDecimals() {
        assertThat(SaleTax.includedAt(2100).gross(new BigDecimal("10.00"))).isEqualByComparingTo("12.10");
        assertThat(SaleTax.includedAt(2100).gross(null)).isNull();
    }

    @Test
    @DisplayName("Cuando el IVA se paga al recibir no toca el precio, y se estima aparte")
    void onDeliveryLeavesThePriceAlone() {
        SaleTax tax = SaleTax.onDeliveryAt(1900);

        assertThat(tax.grossCents(1000)).isEqualTo(1000);
        assertThat(tax.gross(new BigDecimal("10.00"))).isEqualByComparingTo("10.00");
        assertThat(tax.estimatedCents(1000)).isEqualTo(190);
        assertThat(tax.onDelivery()).isTrue();
    }

    @Test
    @DisplayName("Con el IVA dentro no hay nada que estimar para la entrega")
    void includedHasNothingLeftToEstimate() {
        assertThat(SaleTax.includedAt(2100).estimatedCents(1000)).isZero();
        assertThat(SaleTax.NONE.estimatedCents(1000)).isZero();
    }

    @Test
    @DisplayName("Un tipo a cero es no tener IVA, no un IVA incluido del cero por ciento")
    void zeroRateIsNoTax() {
        assertThat(SaleTax.includedAt(0)).isEqualTo(SaleTax.NONE);
        assertThat(SaleTax.onDeliveryAt(-5)).isEqualTo(SaleTax.NONE);
        assertThat(SaleTax.NONE.mode()).isEqualTo(SaleTaxMode.NONE);
    }

    @Test
    @DisplayName("Un importe con IVA dentro vuelve a su base")
    void netUndoesGross() {
        assertThat(SaleTax.includedAt(2100).netCents(1210)).isEqualTo(1000);
        assertThat(SaleTax.onDeliveryAt(1900).netCents(1210)).isEqualTo(1210);
    }
}
