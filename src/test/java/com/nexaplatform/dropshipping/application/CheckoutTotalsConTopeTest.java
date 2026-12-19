package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CarrierContractService;
import com.nexaplatform.dropshipping.application.service.CheckoutTotalsService;
import com.nexaplatform.dropshipping.application.service.CountryTaxService;
import com.nexaplatform.dropshipping.application.service.CustomsDutyLinesService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.CustomsValuation;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.ReglaDeDeclarado;
import com.nexaplatform.dropshipping.application.service.FulfillmentProviderSelector;
import com.nexaplatform.dropshipping.domain.enums.OverThresholdPolicy;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El checkout cuenta los bultos con el MISMO reparto que la emisión, incluido el tope de valor declarado:
 * un bulto que con el porte y los derechos cobrados llegaría al tope del transportista se parte, y el
 * checkout cobra el porte y los 5 EUR de derechos del bulto extra. Si cobrara con un bulto y emitiera dos,
 * el porte y los derechos del segundo los pondría el comercio.
 */
class CheckoutTotalsConTopeTest {

    private static final int TOPE = 15_500;
    private static final int PORTE_POR_BULTO = 1_599;
    private static final int DERECHO_POR_PARTIDA = 500;

    private final CountryTaxService impuestos = mock(CountryTaxService.class);
    private final CustomsValuationService aduana = mock(CustomsValuationService.class);
    private final FulfillmentProviderSelector transportistas = mock(FulfillmentProviderSelector.class);
    private final CarrierContractService contrato = mock(CarrierContractService.class);
    private CheckoutTotalsService servicio;

    @BeforeEach
    void preparar() {
        CustomsDutyLinesService lineas = new CustomsDutyLinesService(null);
        ReflectionTestUtils.setField(lineas, "maxParcelWeightGrams", 2000);
        servicio = new CheckoutTotalsService(impuestos, aduana, transportistas, contrato, lineas);
        when(aduana.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(aduana.reglaDeDeclarado(anyString())).thenReturn(new ReglaDeDeclarado(true, TOPE));
        when(transportistas.llamado(any())).thenReturn(Optional.empty());
        when(contrato.rechazoPorValor(any(), any(), any(), anyInt())).thenReturn(Optional.empty());
        when(contrato.queNoAdmitenElValor(any(), any(), anyInt())).thenReturn(List.of());
        when(impuestos.rateBpsFor(any(), any())).thenReturn(2100);
        when(impuestos.taxCentsFor(any(), any(), anyInt())).thenAnswer(
                inv -> BigDecimal.valueOf(inv.getArgument(2, Integer.class)).multiply(BigDecimal.valueOf(21))
                        .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).intValue());
        // Los derechos de la UE: 5 EUR (aquí 5 $) por partida arancelaria y por bulto.
        when(aduana.valuate(any(), anyInt(), anyInt(), anyList(), any(), any())).thenAnswer(inv -> {
            List<CustomsDutyLinesService.DutyParcel> bultos = inv.getArgument(3);
            int derechos = bultos.stream().mapToInt(b -> b.tariffLines() * DERECHO_POR_PARTIDA).sum();
            return new CustomsValuation("ES", TaxMode.DDP, 0, false, OverThresholdPolicy.ALLOW, derechos, false, "",
                    true, "V1");
        });
    }

    private static CustomsDutyLinesService.Line linea(String hs, String descripcion, int precio) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), hs, descripcion, "CN", 1, precio, 900, 0, 0, 0,
                false, null);
    }

    private static ShippingOption opcion(int centavos) {
        return new ShippingOption("THPHR", "Global line", centavos, 7, 15, "YUNEXPRESS");
    }

    /** Cotizar cada bulto cuesta lo mismo: el porte total es el de uno por el número de bultos. */
    private static ShippingQuote cotizacionDe(List<ParcelSpec> bultos) {
        return new ShippingQuote(true, "ES", PORTE_POR_BULTO * bultos.size(), "YUNEXPRESS", "Global", 7, 15, "EU",
                List.of(opcion(PORTE_POR_BULTO * bultos.size())));
    }

    @Test
    void elBultoQueConLoAnadidoLlegaAlTopeSeParteYElCheckoutCobraSuPorteYSusDerechos() {
        // Dos artículos de 140 $ en un solo bulto de 2 kg declararían 280 $ + porte + derechos: por encima del tope
        // de 155 $. Se parten en dos bultos (uno por artículo) y el checkout tiene que contar DOS portes y DOS
        // derechos, no uno: si cobrara con un bulto y la emisión sacara dos guías, el segundo porte y los 5 EUR
        // del segundo bulto los pondría el comercio.
        List<CustomsDutyLinesService.Line> lineas = List.of(linea("610910", "Cotton shirt", 14_000),
                linea("640520", "EVA slippers", 14_000));
        List<ParcelSpec> cotizados = List.of(new ParcelSpec(1800, 0, 0, 0, false));
        AtomicInteger recotizaciones = new AtomicInteger();

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 28_000, 0, opcion(PORTE_POR_BULTO),
                PORTE_POR_BULTO, cotizados, lineas, CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 28_000), bultos -> {
                    recotizaciones.incrementAndGet();
                    return cotizacionDe(bultos);
                });

        assertThat(r.bultos()).isEqualTo(2);
        assertThat(recotizaciones.get()).isEqualTo(1);
        assertThat(r.totals().shippingBaseCents()).isEqualTo(2 * PORTE_POR_BULTO);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DERECHO_POR_PARTIDA);
        assertThat(r.totals().shippingCents()).isEqualTo(2 * PORTE_POR_BULTO + 2 * DERECHO_POR_PARTIDA);
        // El impuesto se cobra sobre lo que se paga de verdad: mercancía + 2 portes + 2 derechos.
        verify(impuestos).taxCentsFor("ES", null, 28_000 + 2 * PORTE_POR_BULTO + 2 * DERECHO_POR_PARTIDA);
    }

    /**
     * Revisión de seguridad (19-dic-2026): si al partir el bulto la nueva cotización ya no trae la opción elegida, NO
     * se puede seguir cobrando el porte de la opción vieja, que era de MENOS bultos: se cobraría de menos y el segundo
     * porte lo pondría el comercio. Falla cerrado, con el mismo error que «ningún canal admite este pedido».
     */
    @Test
    void siAlPartirElBultoLaOpcionElegidaYaNoSeCotizaNoSeCobraElPorteViejo() {
        List<CustomsDutyLinesService.Line> lineas = List.of(linea("610910", "Cotton shirt", 14_000),
                linea("640520", "EVA slippers", 14_000));
        List<ParcelSpec> cotizados = List.of(new ParcelSpec(1800, 0, 0, 0, false));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> servicio.computeConTope("ES", null, 28_000, 0, opcion(PORTE_POR_BULTO),
                        PORTE_POR_BULTO, cotizados, lineas, CheckoutTotalsService.Subsidy.NONE,
                        new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 28_000),
                        bultos -> new ShippingQuote(false, "ES", 0, null, null, 0, 0, "EU", List.of())))
                .isInstanceOf(com.nexaplatform.dropshipping.api.exception.BusinessException.class)
                .hasMessageContaining("canal");
    }

    @Test
    void sinLlegarAlTopeNoSeParteNiSeRecotiza() {
        List<CustomsDutyLinesService.Line> lineas = List.of(linea("610910", "Cotton shirt", 3_000),
                linea("640520", "EVA slippers", 3_000));
        List<ParcelSpec> cotizados = List.of(new ParcelSpec(1800, 0, 0, 0, false));
        AtomicInteger recotizaciones = new AtomicInteger();

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 6_000, 0, opcion(PORTE_POR_BULTO),
                PORTE_POR_BULTO, cotizados, lineas, CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 6_000), bultos -> {
                    recotizaciones.incrementAndGet();
                    return cotizacionDe(bultos);
                });

        assertThat(r.bultos()).isEqualTo(1);
        assertThat(recotizaciones.get()).isZero();
        // Un bulto con dos partidas: dos derechos.
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DERECHO_POR_PARTIDA);
        assertThat(r.totals().shippingBaseCents()).isEqualTo(PORTE_POR_BULTO);
    }

    /**
     * El descuento por la compra (lo que sobra de la subvención del arancel, 19-dic-2026) también baja lo que se
     * declara: es lo que el comprador paga sin impuestos. Dos camisetas de 71 $ de la misma partida, con 5 $ de
     * arancel dentro de cada una: la aduana cobra 5 $ (una partida) y sobran 5 $. Declarado: 142 − 5 + 15,99 =
     * 152,99 $, por debajo del tope de 155 $: un solo bulto. Si el reparto no restara el descuento, declararía
     * 157,99 $, partiría el bulto y cobraría un porte y 5 $ de derechos que no hacen falta.
     */
    @Test
    void elDescuentoPorLaCompraBajaLoDeclaradoYNoParteUnBultoDeMas() {
        List<CustomsDutyLinesService.Line> lineas = List.of(linea("610910", "Cotton shirt", 7_100),
                linea("610910", "Cotton shirt", 7_100));
        List<ParcelSpec> cotizados = List.of(new ParcelSpec(1800, 0, 0, 0, false));

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 14_200, 0, opcion(PORTE_POR_BULTO),
                PORTE_POR_BULTO, cotizados, lineas, new CheckoutTotalsService.Subsidy(0, 2 * DERECHO_POR_PARTIDA),
                new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 14_200), bultos -> cotizacionDe(bultos));

        assertThat(r.bultos()).isEqualTo(1);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(DERECHO_POR_PARTIDA);
        assertThat(r.totals().descuentoCompraCents()).isEqualTo(DERECHO_POR_PARTIDA);
        // IVA sobre lo que se paga: 142 − 5 (descuento) + 15,99 (porte) + 0 (arancel cubierto).
        // Converge en dos vueltas (supone 10 de descuento, el real es 5): el cálculo final se repite con el mismo IVA.
        verify(impuestos, org.mockito.Mockito.atLeastOnce()).taxCentsFor("ES", null,
                14_200 - DERECHO_POR_PARTIDA + PORTE_POR_BULTO);
    }

    /**
     * Revisión de seguridad (19-dic-2026): la primera vuelta no puede partir un bulto que no hace falta partir. Dos
     * camisetas de 78 $ de la misma partida con 11,50 $ de arancel dentro de cada una: la aduana cobra 5 $ y sobran
     * 18 $. Declarado de verdad: 156 − 18 + 15,99 = 153,99 $, un solo bulto. Si la primera vuelta supusiera el
     * descuento a cero (156 $ ≥ 155 $) partiría, recotizaría y ya no volvería a juntar los bultos.
     */
    @Test
    void laPrimeraVueltaNoParteUnBultoQueConElDescuentoNoLlegaAlTope() {
        List<CustomsDutyLinesService.Line> lineas = List.of(linea("610910", "Cotton shirt", 7_800),
                linea("610910", "Cotton shirt", 7_800));
        AtomicInteger recotizaciones = new AtomicInteger();

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 15_600, 0, opcion(PORTE_POR_BULTO),
                PORTE_POR_BULTO, List.of(new ParcelSpec(1800, 0, 0, 0, false)), lineas,
                new CheckoutTotalsService.Subsidy(0, 2 * 1_150),
                new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 15_600), bultos -> {
                    recotizaciones.incrementAndGet();
                    return cotizacionDe(bultos);
                });

        assertThat(r.bultos()).isEqualTo(1);
        assertThat(recotizaciones.get()).isZero();
        assertThat(r.totals().descuentoCompraCents()).isEqualTo(2 * 1_150 - DERECHO_POR_PARTIDA);
    }

    @Test
    void fueraDeLaUeYMexicoNuncaSeParte() {
        when(aduana.reglaDeDeclarado(anyString())).thenReturn(ReglaDeDeclarado.SOLO_MERCANCIA);
        List<CustomsDutyLinesService.Line> lineas = new ArrayList<>(
                List.of(linea("610910", "Cotton shirt", 14_000), linea("640520", "EVA slippers", 14_000)));

        CheckoutTotalsService.ConTope r = servicio.computeConTope("US", null, 28_000, 0, opcion(PORTE_POR_BULTO),
                PORTE_POR_BULTO, List.of(new ParcelSpec(1800, 0, 0, 0, false)), lineas,
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 28_000),
                bultos -> cotizacionDe(bultos));

        assertThat(r.bultos()).isEqualTo(1);
    }

    /**
     * Regresión (revisión de seguridad, 19-dic-2026): confundir un CAMBIO DE REPARTO con una oscilación. Sin descuento ni
     * subvención, 2 artículos de 70 $ (140 $ < 155 $) caben en un bulto de 1,8 kg, pero con el porte (15,99) y las dos
     * partidas (2 x 5) llegan a 165,99 >= 155: hay que partir en DOS bultos, con DOS portes. La iteración devolvía el estado
     * de la primera vuelta (porte 0, arancel 0) y cobraba UN bulto mientras la emisión sacaba dos guías.
     */
    @Test
    void sinDescuentoElPorteYLosDerechosHacenPartirElBulto() {
        List<CustomsDutyLinesService.Line> lineas = List.of(linea("610910", "Cotton shirt", 7_000),
                linea("640520", "EVA slippers", 7_000));
        List<ParcelSpec> cotizados = List.of(new ParcelSpec(1800, 0, 0, 0, false));

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 14_000, 0, opcion(PORTE_POR_BULTO),
                PORTE_POR_BULTO, cotizados, lineas, CheckoutTotalsService.Subsidy.NONE,
                new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 14_000), bultos -> cotizacionDe(bultos));

        assertThat(r.bultos()).isEqualTo(2);
        assertThat(r.totals().shippingBaseCents()).as("dos portes").isEqualTo(2 * PORTE_POR_BULTO);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DERECHO_POR_PARTIDA);
    }
}
