package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CarrierContractService;
import com.nexaplatform.dropshipping.application.service.CheckoutTotalsService;
import com.nexaplatform.dropshipping.application.service.CountryTaxService;
import com.nexaplatform.dropshipping.application.service.CustomsDutyLinesService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.FulfillmentProviderSelector;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CountryCustomsRuleEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CountryCustomsRuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Los 150 EUR se cuentan sobre lo que el comprador PAGA por la mercancía, descuento por la compra incluido (19-dic-2026,
 * petición del titular), y con la aduana REAL (no un doble): el derecho fijo por partida depende del valor del bulto.
 *
 * <p>Qué se rompía: {@code DutyParcel.valueCents} era el precio de lista. Diez relojes de 15,50 con 5 de subvención cada
 * uno sumaban 155 brutos (por encima de 150), la partida NO se contaba, el arancel salía 0 y el descuento por la compra
 * 50. Lo correcto: neto 110, arancel 5 y descuento 45. La aduana sí cobra esos 5. Con cupones pasaba igual.
 */
class TopesConElDescuentoPorLaCompraTest {

    private static final int PARTIDA = 500;

    private final CountryTaxService impuestos = mock(CountryTaxService.class);
    private final CountryCustomsRuleRepository reglas = mock(CountryCustomsRuleRepository.class);
    private final FulfillmentProviderSelector transportistas = mock(FulfillmentProviderSelector.class);
    private final CarrierContractService contrato = mock(CarrierContractService.class);
    private CheckoutTotalsService servicio;

    @BeforeEach
    void preparar() {
        CustomsValuationService aduana = new CustomsValuationService(reglas, mock(CurrencyRateService.class));
        // España: DDP, franquicia de 150 (en USD para no depender de un cambio), 5 por partida y bulto.
        CountryCustomsRuleEntity es = CountryCustomsRuleEntity.builder().countryCode("ES").taxMode("DDP")
                .deMinimisAmount(new BigDecimal("150")).deMinimisCurrency("USD").overThresholdPolicy("SURCHARGE")
                .perArticleFeeAmount(new BigDecimal("5")).perArticleFeeCurrency("USD").handlingFeeCents(0)
                .handlingPercentBps(0).overThresholdSurchargeCents(0).dutyRateBps(0).active(true).build();
        when(reglas.findByCountryCodeIgnoreCase(anyString())).thenReturn(Optional.of(es));
        servicio = new CheckoutTotalsService(impuestos, aduana, transportistas, contrato,
                new CustomsDutyLinesService(null));
        when(transportistas.llamado(any())).thenReturn(Optional.empty());
        when(contrato.rechazoPorValor(any(), any(), any(), anyInt())).thenReturn(Optional.empty());
        when(contrato.queNoAdmitenElValor(any(), any(), anyInt())).thenReturn(List.of());
        when(impuestos.rateBpsFor(any(), any())).thenReturn(0);
        when(impuestos.taxCentsFor(any(), any(), anyInt())).thenReturn(0);
    }

    private static CustomsDutyLinesService.Line reloj(int cantidad, int precioCents) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), "910211", "Wrist watch", "CN", cantidad, precioCents,
                60, 0, 0, 0, false, null);
    }

    private CheckoutTotalsService.ConTope calcula(int cantidad, int precioCents, int cuponCents, int bolsaDelArancel) {
        int subtotal = cantidad * precioCents;
        ShippingOption opcion = new ShippingOption("THPHR", "Global", 600, 6, 10, "YUNEXPRESS");
        return servicio.computeConTope("ES", null, subtotal - cuponCents, cuponCents, opcion, 600,
                List.of(new ParcelSpec(60 * cantidad, 0, 0, 0, false)), List.of(reloj(cantidad, precioCents)),
                new CheckoutTotalsService.Subsidy(0, bolsaDelArancel),
                new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", subtotal), bultos -> null);
    }

    @Test
    void diezRelojesDe1550ConLaBolsaDeCincoPorUnidadPagan5DeArancelYSeDevuelven45() {
        // Bruto 155,00 (> 150) pero neto 110,00: la partida SÍ se cuenta.
        CheckoutTotalsService.ConTope r = calcula(10, 1_550, 0, 10 * PARTIDA);

        assertThat(r.bultos()).isEqualTo(1);
        assertThat(r.totals().customsHandlingCents()).as("la aduana cobra los 5").isEqualTo(PARTIDA);
        assertThat(r.totals().descuentoCompraCents()).as("sobran 45 de la bolsa de 50").isEqualTo(4_500);
        assertThat(r.totals().customs().deMinimisExceeded()).isFalse();
    }

    @Test
    void unCuponQueDejaElBultoPorDebajoDe150CuentaLaPartida() {
        // 180,00 de lista y un cupón de 40: el comprador paga 140. Sin la bolsa del arancel, para aislar el cupón.
        CheckoutTotalsService.ConTope r = calcula(1, 18_000, 4_000, 0);

        assertThat(r.totals().customsHandlingCents()).isEqualTo(PARTIDA);
    }

    @Test
    void sinCuponNiBolsaUnBultoPorEncimaDe150NoPagaElDerechoFijo() {
        // Control: lo que ya funcionaba. 180,00 netos > 150: por encima de la franquicia no hay importe fijo.
        CheckoutTotalsService.ConTope r = calcula(1, 18_000, 0, 0);

        assertThat(r.totals().customsHandlingCents()).isZero();
    }

    @Test
    void siContarLaPartidaSubeElNetoPorEncimaDe150SeQuedaConLaPartidaContada() {
        // 197,00 de lista y 50,00 de bolsa. Si se supone todo el descuento: neto 147 → la partida cuenta → arancel 5 →
        // el descuento real es 45 → neto 152 → la partida ya no cuenta → descuento 50 → neto 147... oscila. Se queda el
        // estado en que la partida SÍ se cuenta (el de menos descuento): nunca se regala arancel.
        CheckoutTotalsService.ConTope r = calcula(1, 19_700, 0, 5_000);

        assertThat(r.totals().customsHandlingCents()).isEqualTo(PARTIDA);
        assertThat(r.totals().descuentoCompraCents()).isEqualTo(4_500);
    }

    @Test
    void elTopeDelContratoDelTransportistaSeCompruebaConElMayorBultoNetoNoConElSubtotalBruto() {
        // 155,00 brutos, 110,00 netos: el contrato se pregunta con 110,00 (el bulto), no con 155,00 (el pedido).
        calcula(10, 1_550, 0, 10 * PARTIDA);

        verify(contrato, org.mockito.Mockito.atLeastOnce()).rechazoPorValor(eq("YUNEXPRESS"), eq("THPHR"), eq("ES"),
                eq(11_000));
    }
}
