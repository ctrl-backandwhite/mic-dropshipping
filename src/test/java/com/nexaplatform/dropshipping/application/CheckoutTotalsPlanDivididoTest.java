package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.application.service.CarrierContractService;
import com.nexaplatform.dropshipping.application.service.CheckoutTotalsService;
import com.nexaplatform.dropshipping.application.service.CountryTaxService;
import com.nexaplatform.dropshipping.application.service.CustomsDutyLinesService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.CustomsValuation;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.ReglaDeDeclarado;
import com.nexaplatform.dropshipping.application.service.FulfillmentProviderSelector;
import com.nexaplatform.dropshipping.application.service.PlanDeEnvio;
import com.nexaplatform.dropshipping.domain.enums.OverThresholdPolicy;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El cobro de un pedido DIVIDIDO por clase: los bolsos por una línea general y los relojes con pila por la de
 * batería, cada bulto con su guía (19-dic-2026).
 *
 * <p>Lo que se protege: el checkout cuenta los MISMOS bultos que reparte la emisión (por clase, cada una con los
 * límites de su canal) y comprueba el tope de valor del contrato con la línea de CADA grupo. Si contara un bulto
 * donde la emisión saca dos, los derechos por partida y bulto y el porte del segundo los pondría el comercio.
 */
class CheckoutTotalsPlanDivididoTest {

    private static final int DERECHO_POR_PARTIDA = 500;
    private static final PlanDeEnvio PLAN = new PlanDeEnvio("YUNEXPRESS", "THPHR", "THZXR");

    private final CountryTaxService impuestos = mock(CountryTaxService.class);
    private final CustomsValuationService aduana = mock(CustomsValuationService.class);
    private final FulfillmentProviderSelector transportistas = mock(FulfillmentProviderSelector.class);
    private final CarrierContractService contrato = mock(CarrierContractService.class);
    private final CarrierChannelLimitService limites = mock(CarrierChannelLimitService.class);
    private CheckoutTotalsService servicio;

    @BeforeEach
    void preparar() {
        CustomsDutyLinesService lineas = new CustomsDutyLinesService(limites);
        servicio = new CheckoutTotalsService(impuestos, aduana, transportistas, contrato, lineas);
        // Las dos líneas llevan 2 kg por bulto y dividen el volumen entre 8000, como en el contrato real.
        for (String canal : List.of("THPHR", "THZXR", "ZBZXRPH", "OTRA")) {
            when(limites.resolve(any(), eq(canal), any())).thenReturn(new ChannelLimit(canal, "ES", 2000, 8000, 0, 0, 0,
                    0, false, CarrierChannelLimitService.Origen.CANAL));
        }
        when(aduana.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(aduana.reglaDeDeclarado(anyString())).thenReturn(new ReglaDeDeclarado(false, 0));
        when(transportistas.llamado(any())).thenReturn(Optional.empty());
        when(contrato.rechazoPorValor(any(), any(), any(), anyInt())).thenReturn(Optional.empty());
        when(contrato.queNoAdmitenElValor(any(), any(), anyInt())).thenReturn(List.of());
        when(impuestos.rateBpsFor(any(), any())).thenReturn(0);
        when(impuestos.taxCentsFor(any(), any(), anyInt())).thenReturn(0);
        when(aduana.valuate(any(), anyInt(), anyInt(), anyList(), any(), any())).thenAnswer(inv -> {
            List<CustomsDutyLinesService.DutyParcel> bultos = inv.getArgument(3);
            int derechos = bultos.stream().mapToInt(b -> b.tariffLines() * DERECHO_POR_PARTIDA).sum();
            return new CustomsValuation("ES", TaxMode.DDP, 0, false, OverThresholdPolicy.ALLOW, derechos, false, "",
                    true, "V1");
        });
    }

    private static CustomsDutyLinesService.Line bolsos(int cantidad) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), "420222", "Handbag", "CN", cantidad, 3000, 350, 280,
                200, 110, false, null);
    }

    private static CustomsDutyLinesService.Line relojes(int cantidad) {
        return new CustomsDutyLinesService.Line(UUID.randomUUID(), "910211", "Wrist watch", "CN", cantidad, 1500, 60,
                120, 100, 80, true, null);
    }

    private static ShippingOption combinada() {
        return ShippingOption.mixta(new ShippingOption("THPHR", "Global general", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS"));
    }

    @Test
    void conPlanDivididoUnBolsoYUnRelojSalenEnDosBultosAunqueJuntosCabrian() {
        // Qué se rompería: sin el reparto por clase, el checkout contaba UN bulto con dos partidas y la emisión
        // sacaba dos guías (bolso por THPHR, reloj por THZXR): el segundo porte lo ponía el comercio.
        ShippingOption combinada = combinada();

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 4_500, 0, combinada, 1_590,
                List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(60, 120, 100, 80, true)),
                List.of(bolsos(1), relojes(1)), CheckoutTotalsService.Subsidy.NONE,
                CheckoutTotalsService.Envio.de(combinada, 4_500), bultos -> {
                    throw new AssertionError("los bultos cotizados son los del reparto: no hay que recotizar");
                });

        assertThat(r.bultos()).isEqualTo(2);
        // Dos bultos de una partida cada uno: dos derechos, igual que declarará la emisión.
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DERECHO_POR_PARTIDA);
        assertThat(r.totals().shippingBaseCents()).isEqualTo(1_590);
    }

    @Test
    void sinPlanElMismoCarritoViajaEnUnBultoPorqueSuVolumenNoLlegaAlTope() {
        // Contraste: por la línea común (THZXR) un bolso y un reloj apilan 280x200x190 mm = 1.330 g facturables.
        ShippingOption comun = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 4_500, 0, comun, 990,
                List.of(new ParcelSpec(410, 280, 200, 190, true)), List.of(bolsos(1), relojes(1)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("YUNEXPRESS", "THZXR", 4_500),
                bultos -> {
                    throw new AssertionError("no hay que recotizar");
                });

        assertThat(r.bultos()).isEqualTo(1);
        assertThat(r.totals().customsHandlingCents()).isEqualTo(2 * DERECHO_POR_PARTIDA);
    }

    @Test
    void elTopeDeValorDelContratoSeCompruebaConLaLineaDeCadaGrupo() {
        // El tope es POR BULTO y en neto: el mayor bulto es el de bolsos (30,00), no el pedido (45,00).
        when(contrato.rechazoPorValor("YUNEXPRESS", "THZXR", "ES", 3_000)).thenReturn(Optional.of("40 EUR"));
        ShippingOption combinada = combinada();

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 4_500, 0, combinada, 1_590,
                List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(60, 120, 100, 80, true)),
                List.of(bolsos(1), relojes(1)), CheckoutTotalsService.Subsidy.NONE,
                CheckoutTotalsService.Envio.de(combinada, 4_500), bultos -> null);

        verify(contrato).rechazoPorValor("YUNEXPRESS", "THPHR", "ES", 3_000);
        verify(contrato).rechazoPorValor("YUNEXPRESS", "THZXR", "ES", 3_000);
        // El límite de la línea de batería llega al valorador de aduana, que bloquea la venta si lo supera.
        verify(aduana, org.mockito.Mockito.atLeastOnce()).valuate(any(), anyInt(), anyInt(), anyList(), any(),
                eq("40 EUR"));
        assertThat(r.bultos()).isEqualTo(2);
    }

    @Test
    void siElRepartoCambiaSeRecotizaYLaOpcionCombinadaSeCasaPorSuCodigoCompuesto() {
        // Cotizaron un bulto de bolsos y otro de relojes, pero la aduana reparte los dos relojes por su canal en
        // más bultos (tope de 100 g de la línea de batería): hay que recotizar y volver a encontrar «THPHR+THZXR».
        when(limites.resolve(any(), eq("THZXR"), any())).thenReturn(
                new ChannelLimit("THZXR", "ES", 100, 0, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.CANAL));
        ShippingOption combinada = combinada();
        AtomicInteger recotizaciones = new AtomicInteger();

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 6_000, 0, combinada, 1_590,
                List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(120, 120, 100, 160, true)),
                List.of(bolsos(1), relojes(2)), CheckoutTotalsService.Subsidy.NONE,
                CheckoutTotalsService.Envio.de(combinada, 6_000), bultos -> {
                    recotizaciones.incrementAndGet();
                    ShippingOption nueva = ShippingOption.mixta(
                            new ShippingOption("THPHR", "Global general", 600, 6, 10, "YUNEXPRESS"),
                            new ShippingOption("THZXR", "Global battery", 1_980, 5, 8, "YUNEXPRESS"));
                    return new ShippingQuote(true, "ES", nueva.amountUsdCents(), "YUNEXPRESS", "x", 6, 10, "EU",
                            List.of(nueva));
                });

        assertThat(recotizaciones.get()).isEqualTo(1);
        assertThat(r.bultos()).isEqualTo(3);
        assertThat(r.opcion().code()).isEqualTo("THPHR+THZXR");
        assertThat(r.totals().shippingBaseCents()).isEqualTo(600 + 1_980);
    }

    @Test
    void envioDeUnaOpcionNormalNoTienePlan() {
        ShippingOption normal = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        CheckoutTotalsService.Envio envio = CheckoutTotalsService.Envio.de(normal, 4_500);

        assertThat(envio.plan()).isNull();
        assertThat(envio.canal()).isEqualTo("THZXR");
        assertThat(CheckoutTotalsService.Envio.de(combinada(), 4_500).plan()).isEqualTo(PLAN);
        assertThat(CheckoutTotalsService.Envio.de(combinada(), 4_500).canal()).isEqualTo("THPHR");
    }

    // ── Fallar cerrado si la opción elegida desaparece al recotizar (revisión de seguridad, 19-dic-2026) ──

    private static ShippingQuote cotizacionCon(ShippingOption... opciones) {
        return new ShippingQuote(true, "ES", opciones[0].amountUsdCents(), "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(opciones));
    }

    @Test
    void siLaCombinadaElegidaDesapareceAlRecotizarNoSeCobraOtraDistinta() {
        // Qué se rompía: opcionDe caía a «la más barata» vía el resolutor, pero plan, canal y envío ya estaban fijados
        // con la combinada elegida: se cobraba con el plan THPHR+THZXR y el pedido guardaba otro (ZBZXRPH+THZXR).
        when(limites.resolve(any(), eq("THZXR"), any())).thenReturn(
                new ChannelLimit("THZXR", "ES", 100, 0, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.CANAL));
        ShippingOption combinada = combinada();
        ShippingOption otraCombinada = ShippingOption.mixta(
                new ShippingOption("ZBZXRPH", "Economy", 650, 7, 12, "YUNEXPRESS"),
                new ShippingOption("THZXR", "Global battery", 1_980, 5, 8, "YUNEXPRESS"));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> servicio.computeConTope("ES", null, 6_000, 0, combinada, 1_590,
                        List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(120, 120, 100, 160, true)),
                        List.of(bolsos(1), relojes(2)), CheckoutTotalsService.Subsidy.NONE,
                        CheckoutTotalsService.Envio.de(combinada, 6_000), bultos -> cotizacionCon(otraCombinada)))
                .isInstanceOf(com.nexaplatform.dropshipping.api.exception.BusinessException.class)
                .hasMessageContaining("canal");
    }

    @Test
    void siLaMismaCombinadaCambiaDeComponentesTampocoSeAcepta() {
        when(limites.resolve(any(), eq("THZXR"), any())).thenReturn(
                new ChannelLimit("THZXR", "ES", 100, 0, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.CANAL));
        ShippingOption combinada = combinada();
        // Mismo código compuesto «THPHR+THZXR» pero con componentes de otra línea: no es la opción que se eligió.
        ShippingOption disfrazada = new ShippingOption("THPHR+THZXR", "x", 100, 6, 10, "YUNEXPRESS",
                com.nexaplatform.dropshipping.domain.enums.TipoDeLinea.MIXTA,
                List.of(new ShippingOption("OTRA", "o", 50, 6, 10, "YUNEXPRESS"),
                        new ShippingOption("THZXR", "b", 50, 5, 8, "YUNEXPRESS")));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> servicio.computeConTope("ES", null, 6_000, 0, combinada, 1_590,
                        List.of(new ParcelSpec(350, 280, 200, 110, false), new ParcelSpec(120, 120, 100, 160, true)),
                        List.of(bolsos(1), relojes(2)), CheckoutTotalsService.Subsidy.NONE,
                        CheckoutTotalsService.Envio.de(combinada, 6_000), bultos -> cotizacionCon(disfrazada)))
                .isInstanceOf(com.nexaplatform.dropshipping.api.exception.BusinessException.class);
    }

    @Test
    void conEnvioJuntoSiLaLineaElegidaDesapareceAlRecotizarFallaCerrado() {
        // Dos bolsos pesados parten el bulto por el tope de peso; la recotización ya no ofrece THZXR sino otra línea.
        when(limites.resolve(any(), eq("THZXR"), any())).thenReturn(
                new ChannelLimit("THZXR", "ES", 500, 0, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.CANAL));
        ShippingOption comun = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> servicio.computeConTope("ES", null, 6_000, 0, comun,
                990, List.of(new ParcelSpec(700, 280, 200, 220, false)), List.of(bolsos(2)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("YUNEXPRESS", "THZXR", 6_000),
                bultos -> cotizacionCon(new ShippingOption("THPHR", "Global", 600, 6, 10, "YUNEXPRESS"))))
                .isInstanceOf(com.nexaplatform.dropshipping.api.exception.BusinessException.class);
    }

    @Test
    void conEnvioJuntoSiLaLineaSigueOfrecidaSeAcepta() {
        when(limites.resolve(any(), eq("THZXR"), any())).thenReturn(
                new ChannelLimit("THZXR", "ES", 500, 0, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.CANAL));
        ShippingOption comun = new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS");

        CheckoutTotalsService.ConTope r = servicio.computeConTope("ES", null, 6_000, 0, comun, 990,
                List.of(new ParcelSpec(700, 280, 200, 220, false)), List.of(bolsos(2)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("YUNEXPRESS", "THZXR", 6_000),
                bultos -> cotizacionCon(new ShippingOption("THZXR", "Global battery", 1_980, 5, 8, "YUNEXPRESS")));

        assertThat(r.opcion().code()).isEqualTo("THZXR");
        assertThat(r.totals().shippingBaseCents()).isEqualTo(1_980);
    }
}
