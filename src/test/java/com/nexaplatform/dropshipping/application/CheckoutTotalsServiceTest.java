package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CarrierContractService;
import com.nexaplatform.dropshipping.application.service.CheckoutTotalsService;
import com.nexaplatform.dropshipping.application.service.CheckoutTotalsService.CheckoutTotals;
import com.nexaplatform.dropshipping.application.service.CountryTaxService;
import com.nexaplatform.dropshipping.application.service.CustomsDutyLinesService.DutyParcel;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.CustomsValuation;
import com.nexaplatform.dropshipping.application.service.FulfillmentProviderSelector;
import com.nexaplatform.dropshipping.domain.enums.OverThresholdPolicy;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Desglose del checkout: orden del cálculo (impuesto antes del recargo) y composición del total.
 */
@ExtendWith(MockitoExtension.class)
class CheckoutTotalsServiceTest {

    @Mock
    CountryTaxService taxService;
    @Mock
    CustomsValuationService customsValuationService;
    @Mock
    FulfillmentProviderSelector transportistas;
    @Mock
    FulfillmentProvider cuatroPx;
    @Mock
    CarrierContractService contrato;
    @InjectMocks
    CheckoutTotalsService service;

    private void givenTax(int rateBps, int taxCents) {
        // El modo fiscal se consulta ANTES de calcular nada: en DDU no se cobra impuesto aqui. Todas
        // estas pruebas describen el caso normal, DDP, asi que se declara explicitamente.
        when(customsValuationService.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(taxService.rateBpsFor(any(), any())).thenReturn(rateBps);
        when(taxService.taxCentsFor(any(), any(), anyInt())).thenReturn(taxCents);
    }

    /** El destino donde el impuesto lo paga el destinatario: no se le puede cobrar tambien aqui. */
    private void givenDdu(int rateBps) {
        when(customsValuationService.taxModeFor(any())).thenReturn(TaxMode.DDU);
        // El tipo del pais EXISTE y es correcto; lo que cambia es quien lo liquida. Por eso se declara:
        // la prueba tiene que demostrar que no se cobra AUNQUE haya tipo, no que no haya tipo.
        lenient().when(taxService.rateBpsFor(any(), any())).thenReturn(rateBps);
        lenient().when(taxService.taxCentsFor(any(), any(), anyInt())).thenReturn(rateBps * 100);
    }

    private void givenCustoms(int handlingCents, boolean exceeded, boolean blocked) {
        when(customsValuationService.valuate(any(), anyInt(), anyInt(), anyList(), any(), any()))
                .thenReturn(new CustomsValuation("ES", TaxMode.DDP, 0, exceeded, OverThresholdPolicy.SURCHARGE,
                        handlingCents, blocked, "", false));
    }

    @Test
    void el_impuesto_se_calcula_sobre_subtotal_descontado_mas_envio_base() {
        givenTax(2100, 25_20);
        givenCustoms(0, false, false);

        service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(Math.max(0, 100_00), 1)));

        // Base imponible = 100,00 + 20,00 = 120,00 (el recargo de despacho NO entra en la base)
        verify(taxService).taxCentsFor("ES", null, 120_00);
    }

    @Test
    void el_recargo_de_despacho_se_suma_al_envio_y_tambien_a_la_base_imponible() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(Math.max(0, 100_00), 1)));

        assertThat(t.shippingBaseCents()).isEqualTo(20_00);
        assertThat(t.customsHandlingCents()).isEqualTo(3_00);
        assertThat(t.shippingCents()).isEqualTo(23_00);
        // El arancel y la tasa que se le cobran al comprador forman parte de la contraprestación: el
        // impuesto final se calcula sobre 100,00 + 20,00 + 3,00 (ver la prueba del envío del reloj).
        verify(taxService).taxCentsFor("ES", null, 123_00);
    }

    /** El IVA real de España: 21 % con redondeo HALF_UP, como {@code CountryTaxService}. */
    private void givenIvaEspaniol() {
        when(customsValuationService.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(taxService.rateBpsFor(any(), any())).thenReturn(2100);
        when(taxService.taxCentsFor(any(), any(), anyInt())).thenAnswer(inv -> java.math.BigDecimal
                .valueOf(inv.getArgument(2, Integer.class)).multiply(java.math.BigDecimal.valueOf(21))
                .divide(java.math.BigDecimal.valueOf(100), 0, java.math.RoundingMode.HALF_UP).intValue());
    }

    /**
     * El primer envío real (pedido PRE NX-1796511884-7570, 9-dic-2026): mercancía 4,64 $, porte 4,75 $
     * y 5,42 $ de arancel (3 €) más tasa de gestión de la UE (2 €), todo cobrado a la compradora.
     *
     * <p>Anexo de la Comisión a las notas explicativas del IVA (revisión del 6-oct-2026): si el arancel y
     * la tasa se le cobran al consumidor en el momento de la venta, forman parte de la base imponible.
     * Antes se cobraban 1,97 $ (21 % de 9,39); lo correcto son 3,11 $ (21 % de 14,81). Ver
     * {@code docs/aduana/BASE-IVA-UE-2026-12-09.md}.
     */
    @Test
    void elArancelYLaTasaQueSeCobranAlCompradorGravanIva() {
        givenIvaEspaniol();
        givenCustoms(5_42, false, false);

        CheckoutTotals t = service.compute("ES", null, 4_64, 4_75, List.of(new DutyParcel(4_64, 1)));

        assertThat(t.taxCents()).isEqualTo(3_11);
        assertThat(t.shippingCents()).as("el envío sigue llevando dentro el arancel").isEqualTo(10_17);
        assertThat(t.totalCents(4_64)).isEqualTo(4_64 + 10_17 + 3_11);
    }

    /** Lo que cubre la bolsa del arancel no lo paga el comprador: no es contraprestación y no grava. */
    @Test
    void laParteDelArancelQueCubreLaBolsaNoGravaIva() {
        givenIvaEspaniol();
        givenCustoms(5_42, false, false);

        CheckoutTotals t = service.compute("ES", null, 4_64, 4_75, List.of(new DutyParcel(4_64, 1)),
                new CheckoutTotalsService.Subsidy(0, 2_00));

        // 21 % de (4,64 + 4,75 + 3,42) = 2,69
        assertThat(t.taxCents()).isEqualTo(2_69);
        assertThat(t.customsHandlingCents()).as("lo declarado no baja").isEqualTo(5_42);
    }

    /** Con el arancel regalado entero, la base vuelve a ser mercancía más porte. */
    @Test
    void conElArancelCubiertoEnteroLaBaseEsMercanciaMasPorte() {
        givenIvaEspaniol();
        givenCustoms(5_42, false, false);

        CheckoutTotals t = service.compute("ES", null, 4_64, 4_75, List.of(new DutyParcel(4_64, 1)),
                new CheckoutTotalsService.Subsidy(0, 5_42));

        assertThat(t.taxCents()).isEqualTo(1_97);
    }

    /** Sin arancel (destinos fuera de la UE) el impuesto es el de siempre. */
    @Test
    void sinArancelElImpuestoNoCambia() {
        givenIvaEspaniol();
        givenCustoms(0, false, false);

        CheckoutTotals t = service.compute("ES", null, 4_64, 4_75, List.of(new DutyParcel(4_64, 1)));

        assertThat(t.taxCents()).isEqualTo(1_97);
    }

    /** Arancel, porte y bolsa a la vez: cada concepto aporta a la base solo lo que de verdad se cobra. */
    @Test
    void conPorteYArancelSubvencionadosLaBaseEsSoloLoCobrado() {
        givenIvaEspaniol();
        givenCustoms(10_84, false, false);

        CheckoutTotals t = service.compute("ES", null, 20_00, 10_00, List.of(new DutyParcel(20_00, 2)),
                new CheckoutTotalsService.Subsidy(4_00, 84));

        // 21 % de (20,00 + 6,00 + 10,00) = 7,56
        assertThat(t.taxCents()).isEqualTo(7_56);
    }

    @Test
    void el_total_suma_subtotal_descontado_envio_con_recargo_e_impuesto() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(Math.max(0, 100_00), 1)));

        // 100,00 + (20,00 + 3,00) + 25,20 = 148,20
        assertThat(t.totalCents(100_00)).isEqualTo(148_20);
    }

    @Test
    void propaga_el_umbral_superado_y_el_bloqueo_del_pais() {
        givenTax(0, 0);
        givenCustoms(15_00, true, true);

        CheckoutTotals t = service.compute("BR", null, 300_00, 10_00, List.of(new DutyParcel(Math.max(0, 300_00), 1)));

        assertThat(t.customs().deMinimisExceeded()).isTrue();
        assertThat(t.blocked()).isTrue();
        assertThat(t.shippingCents()).isEqualTo(25_00);
    }

    @Test
    void un_envio_negativo_o_un_subtotal_negativo_se_normalizan_a_cero() {
        givenTax(0, 0);
        givenCustoms(0, false, false);

        CheckoutTotals t = service.compute("ES", null, -10_00, -5_00, List.of(new DutyParcel(Math.max(0, -10_00), 1)));

        assertThat(t.shippingBaseCents()).isZero();
        assertThat(t.shippingCents()).isZero();
        verify(taxService).taxCentsFor("ES", null, 0);
    }

    @Test
    void el_impuesto_por_region_se_resuelve_con_el_estado_recibido() {
        givenTax(875, 8_75);
        givenCustoms(0, false, false);

        CheckoutTotals t = service.compute("US", "CA", 100_00, 0, List.of(new DutyParcel(Math.max(0, 100_00), 1)));

        verify(taxService).taxCentsFor("US", "CA", 100_00);
        assertThat(t.taxRateBps()).isEqualTo(875);
    }

    @Test
    void laSubvencionBajaLoQueSECOBRASinTocarLoQueCUESTA() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);
        // La bolsa se descuenta del envío y el arancel que paga el cliente. Lo que NO se mueve es el porte
        // base —es lo que nos cuesta el transportista— ni el derecho declarado, que se liquida íntegro.
        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(10_00, 0));

        assertThat(t.shippingBaseCents()).as("el porte base NO se toca: es lo que cuesta de verdad").isEqualTo(20_00);
        assertThat(t.customsHandlingCents()).as("el derecho declarado tampoco").isEqualTo(3_00);
        assertThat(t.shippingSubsidyCents()).isEqualTo(10_00);
        assertThat(t.shippingCents()).isEqualTo(20_00 + 3_00 - 10_00);
        assertThat(t.freeShipping()).isFalse();
    }

    @Test
    void elARANCELQueSEDECLARANoBajaConLaSubvencion() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);
        // La invariante que no se puede romper: la bolsa abarata lo que PAGA el cliente, nunca lo que se
        // declara ni lo que se liquida. Declarar menos sería infradeclarar ante 27 aduanas, y de eso
        // responde el declarante.
        CheckoutTotals conBolsa = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(50_00, 50_00));
        CheckoutTotals sinBolsa = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE);

        assertThat(conBolsa.customsHandlingCents()).isEqualTo(sinBolsa.customsHandlingCents());
    }

    @Test
    void laSubvencionNoDejaImportesNEGATIVOS() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);
        // Si la bolsa da para más que el envío y el arancel, el envío no baja de cero. Lo que sobra de la
        // bolsa del ARANCEL vuelve al comprador como descuento por la compra (19-dic-2026), y nunca pasa de
        // la mercancía: el pedido no puede quedar en negativo.
        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(999_00, 999_00));

        assertThat(t.shippingCents()).isZero();
        assertThat(t.descuentoCompraCents()).as("topado en la mercancía").isEqualTo(100_00);
        assertThat(t.totalCents(100_00) - t.taxCents()).isZero();
        assertThat(t.subsidyCents())
                .as("solo se apunta lo que de verdad se ha gastado de la bolsa, repartido en sus dos conceptos")
                .isEqualTo(20_00 + t.customsHandlingCents());
        assertThat(t.shippingSubsidyCents()).isEqualTo(20_00);
        assertThat(t.customsSubsidyCents()).isEqualTo(t.customsHandlingCents());
    }

    @Test
    void elPorteRegaladoNoGravaIva() {
        givenIvaEspaniol();
        givenCustoms(3_00, false, false);
        // La base es lo que el comprador paga. Con el porte regalado entero solo gravan la mercancía y el
        // arancel cobrado: cobrar el IVA de un porte que nadie paga sería repercutir un impuesto sin base.
        CheckoutTotals conBolsa = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(20_00, 0));
        CheckoutTotals sinBolsa = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE);

        assertThat(conBolsa.taxCents()).isEqualTo(21_63); // 21 % de 103,00
        assertThat(sinBolsa.taxCents()).isEqualTo(25_83); // 21 % de 123,00
    }

    @Test
    void sinSubvencionElResultadoEsElDeSIEMPRE() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);
        CheckoutTotals conCero = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE);
        CheckoutTotals sinParametro = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)));

        assertThat(conCero.shippingCents()).isEqualTo(sinParametro.shippingCents());
        assertThat(conCero.shippingSubsidyCents()).isZero();
    }

    /**
     * Lo que el cliente PAGA de porte, ya descontada la bolsa.
     *
     * <p>Qué se rompería sin esto: el resumen del checkout enseñaba el porte bruto (13,30 €) y el
     * subsidio (−12,37 €) y dejaba que el comprador restara para saber que pagaba 0,93 €. El número que
     * busca es justo el que no aparecía.
     */
    @Test
    void elNetoDelPorteEsLaTarifaMenosLoQueCubrimos() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(15_00, 0));

        assertThat(t.shippingSubsidyCents()).isEqualTo(15_00);
        assertThat(t.shippingNetCents()).isEqualTo(5_00);
    }

    /** Cubierto del todo, el neto es cero y nunca negativo por mucho que la bolsa sobrepase la tarifa. */
    @Test
    void conElPorteCubiertoEnteroElNetoEsCeroNoNegativo() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(100_00, 0));

        assertThat(t.shippingNetCents()).isZero();
        assertThat(t.freeShipping()).isTrue();
    }

    /**
     * El arancel tiene su propio neto, y su propia bolsa.
     *
     * <p>Antes del 1-sep-2026 la bolsa era una sola y cubría primero el porte; lo que sobraba caía aquí.
     * Ahora cada concepto tiene la suya y el arancel solo lo cubre la del arancel.
     */
    @Test
    void elNetoDelArancelEsElDerechoMenosSuPropiaBolsa() {
        givenTax(2100, 25_20);
        givenCustoms(10_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(20_00, 5_00));

        assertThat(t.customsSubsidyCents()).isEqualTo(5_00);
        assertThat(t.customsNetCents()).isEqualTo(5_00);
    }

    /** Sin bolsa, cada neto es su importe íntegro: es el caso corriente y el que más se pinta. */
    @Test
    void sinBolsaCadaNetoEsSuImporteIntegro() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE);

        assertThat(t.shippingNetCents()).isEqualTo(20_00);
        assertThat(t.customsNetCents()).isEqualTo(3_00);
    }

    /**
     * La regla de fondo del 1-sep-2026: <b>cada bolsa subvenciona una sola cosa</b>.
     *
     * <p>Lo que sobra de la bolsa del porte NO cubre arancel, ni al revés. Con la bolsa única anterior
     * el sobrante caía en cascada, pero aquella cantidad la calculaba el sistema desde el margen y no
     * estaba asignada a ningún concepto. Ahora los dos importes los teclea el admin producto a
     * producto: si uno se colara en el otro, lo que ve el cliente dejaría de deducirse de lo asignado.
     */
    @Test
    void loQueSobraDeLaBolsaDelPorteNoCubreElArancel() {
        givenTax(2100, 25_20);
        givenCustoms(6_00, false, false);

        // 50,00 de bolsa de porte para una tarifa de 10,00: sobran 40,00 que NO pueden ir al arancel.
        CheckoutTotals t = service.compute("ES", null, 100_00, 10_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(50_00, 0));

        assertThat(t.shippingSubsidyCents()).isEqualTo(10_00);
        assertThat(t.customsSubsidyCents()).as("el sobrante del porte no se traspasa").isZero();
        assertThat(t.customsNetCents()).isEqualTo(6_00);
    }

    @Test
    void loQueSobraDeLaBolsaDelArancelNoCubreElPorte() {
        givenTax(2100, 25_20);
        givenCustoms(6_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 10_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(0, 500_00));

        assertThat(t.customsSubsidyCents()).isEqualTo(6_00);
        assertThat(t.shippingSubsidyCents()).as("el sobrante del arancel no se traspasa").isZero();
        assertThat(t.shippingNetCents()).isEqualTo(10_00);
        assertThat(t.freeShipping()).as("una bolsa de arancel enorme no regala el envío").isFalse();
    }

    @Test
    void cadaBolsaQueNoLlegaCubreSoloSuParte() {
        givenTax(2100, 25_20);
        givenCustoms(6_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 10_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(4_00, 2_00));

        assertThat(t.shippingNetCents()).isEqualTo(6_00);
        assertThat(t.customsNetCents()).isEqualTo(4_00);
    }

    /**
     * Con el porte cubierto no hay porte que gravar: la base imponible baja a solo la mercancía.
     *
     * <p>Un descuento concedido en el momento de la operación no forma parte de la base imponible.
     * Seguir cobrando el IVA del envío regalado sería repercutirle al cliente el impuesto de un importe
     * que no ha pagado.
     */
    @Test
    void elImpuestoSeRecalculaSobreElPorteQueDeVerdadSeCobra() {
        givenTax(2100, 25_20);
        givenCustoms(0, false, false);

        service.compute("ES", null, 100_00, 10_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(10_00, 0));

        verify(taxService).taxCentsFor("ES", null, 110_00);
        verify(taxService).taxCentsFor("ES", null, 100_00);
    }

    /** Una bolsa nula es como no tener bolsa: no puede reventar el checkout. */
    @Test
    void unaBolsaNulaSeTrataComoSinSubvencion() {
        givenTax(2100, 25_20);
        givenCustoms(3_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)), null);

        assertThat(t.shippingSubsidyCents()).isZero();
        assertThat(t.customsSubsidyCents()).isZero();
        assertThat(t.shippingNetCents()).isEqualTo(20_00);
    }

    // ── Lo que sobra de la bolsa del arancel vuelve al comprador (19-dic-2026) ──────────────────────
    //
    // El subsidio de arancel va dentro del precio de CADA unidad, pero la aduana cobra 5 € por partida y
    // bulto. Con tres unidades iguales el comprador pagaba 15 € para un arancel de 5 € y los 10 € se
    // quedaban como ganancia. Decisión del titular: lo que sobra se descuenta del total ANTES de calcular
    // el IVA, como «descuento por tu compra». Así paga exactamente el arancel real.

    /** El ejemplo del titular: 3 camisetas de 15 € con 5 € de arancel dentro, 4 € de porte, España. */
    @Test
    void loQueSobraDeLaBolsaDelArancelSeDescuentaAntesDelIva() {
        givenIvaEspaniol();
        givenCustoms(5_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 45_00, 4_00, List.of(new DutyParcel(45_00, 1)),
                new CheckoutTotalsService.Subsidy(0, 15_00));

        assertThat(t.customsSubsidyCents()).as("el arancel real lo cubre la bolsa").isEqualTo(5_00);
        assertThat(t.customsNetCents()).isZero();
        assertThat(t.descuentoCompraCents()).as("sobran 10 € de los 15 pagados").isEqualTo(10_00);
        assertThat(t.taxCents()).as("21 % de 45 − 10 + 4 = 39").isEqualTo(8_19);
        assertThat(t.totalCents(45_00)).isEqualTo(47_19);
        assertThat(t.customsHandlingCents()).as("lo que cobra la aduana no cambia").isEqualTo(5_00);
    }

    /** Una unidad: la bolsa cubre justo el arancel y no hay nada que devolver. El total es el de siempre. */
    @Test
    void conLaBolsaJustaNoHayDescuento() {
        givenIvaEspaniol();
        givenCustoms(5_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 15_00, 4_00, List.of(new DutyParcel(15_00, 1)),
                new CheckoutTotalsService.Subsidy(0, 5_00));

        assertThat(t.descuentoCompraCents()).isZero();
        assertThat(t.taxCents()).isEqualTo(3_99);
        assertThat(t.totalCents(15_00)).isEqualTo(15_00 + 4_00 + 3_99);
    }

    /** Una bolsa menor que el arancel no deja sobrante: el comprador paga la diferencia en el envío. */
    @Test
    void unaBolsaQueNoLlegaNoDejaDescuento() {
        givenIvaEspaniol();
        givenCustoms(10_00, false, false);

        CheckoutTotals t = service.compute("ES", null, 30_00, 4_00, List.of(new DutyParcel(30_00, 2)),
                new CheckoutTotalsService.Subsidy(0, 6_66));

        assertThat(t.descuentoCompraCents()).isZero();
        assertThat(t.customsNetCents()).isEqualTo(3_34);
    }

    /**
     * Comprador de la UE que envía fuera: pagó el subsidio en el precio y allí no hay arancel. Se le
     * devuelve entero.
     */
    @Test
    void sinArancelEnElDestinoSeDevuelveTodaLaBolsa() {
        givenIvaEspaniol();
        givenCustoms(0, false, false);

        CheckoutTotals t = service.compute("MX", null, 30_00, 4_00, List.of(new DutyParcel(30_00, 1)),
                new CheckoutTotalsService.Subsidy(0, 10_00));

        assertThat(t.descuentoCompraCents()).isEqualTo(10_00);
        assertThat(t.taxCents()).as("21 % de 30 − 10 + 4 = 24").isEqualTo(5_04);
    }

    /** En DDU no se cobra arancel aquí: la bolsa entera vuelve, y el impuesto sigue sin cobrarse. */
    @Test
    void enDduLaBolsaDelArancelVuelveEnteraSinResucitarElImpuesto() {
        givenDdu(1000);
        givenCustoms(0, false, false);

        CheckoutTotals t = service.compute("JP", null, 30_00, 4_00, List.of(new DutyParcel(30_00, 1)),
                new CheckoutTotalsService.Subsidy(0, 10_00));

        assertThat(t.descuentoCompraCents()).isEqualTo(10_00);
        assertThat(t.taxCents()).isZero();
        assertThat(t.totalCents(30_00)).isEqualTo(30_00 - 10_00 + 4_00);
    }

    /**
     * Revisión de seguridad (19-dic-2026): el umbral de 150 EUR se mide sobre la mercancía que de verdad se paga y se
     * declara, con el descuento por la compra ya restado. 10 unidades de 15,50 € con 5 € de arancel dentro de cada
     * una: 155 € de subtotal, pero la aduana cobra 5 € y sobran 45 €; se declaran 110 €. Medido sin el descuento, el
     * pedido quedaba bloqueado por encima del umbral.
     */
    @Test
    void elUmbralSeMideConElDescuentoPorLaCompraYaRestado() {
        givenIvaEspaniol();
        when(customsValuationService.valuate(any(), anyInt(), anyInt(), anyList(), any(), any())).thenAnswer(inv -> {
            boolean porEncima = inv.getArgument(1, Integer.class) >= 150_00;
            return new CustomsValuation("ES", TaxMode.DDP, 0, porEncima, OverThresholdPolicy.BLOCK, 5_00, porEncima,
                    "150 EUR", false);
        });

        CheckoutTotals t = service.compute("ES", null, 155_00, 4_00, List.of(new DutyParcel(155_00, 1)),
                new CheckoutTotalsService.Subsidy(0, 50_00));

        assertThat(t.blocked()).as("se declaran 110 €: por debajo del umbral").isFalse();
        assertThat(t.descuentoCompraCents()).isEqualTo(45_00);
        verify(customsValuationService).valuate(any(), org.mockito.ArgumentMatchers.eq(110_00), anyInt(), anyList(),
                any(), any());
    }

    /** Lo que sobra de la bolsa del PORTE no se toca en este cambio: no genera descuento. */
    @Test
    void elSobranteDelPorteNoEsDescuento() {
        givenIvaEspaniol();
        givenCustoms(0, false, false);

        CheckoutTotals t = service.compute("ES", null, 30_00, 4_00, List.of(new DutyParcel(30_00, 1)),
                new CheckoutTotalsService.Subsidy(20_00, 0));

        assertThat(t.descuentoCompraCents()).isZero();
    }

    @Test
    void enDduNoSeCobraImpuestoAqui() {
        // Lo que se rompia en produccion: JP, KR, PH, SG, TH, VN y ZA no tienen IOSS ni prepago del
        // transportista, asi que el IVA que cobraba el checkout no lo liquidaba NADIE en destino. El
        // comprador podia pagarlo otra vez en su puerta. Si esta prueba falla, ha vuelto ese cobro.
        givenDdu(1000);
        givenCustoms(0, false, false);

        CheckoutTotals totales = service.compute("JP", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)));

        assertThat(totales.taxCents()).isZero();
    }

    @Test
    void enDduTampocoSeEnseniaElTipo() {
        // Con importe a cero y tipo a 10 %, el resumen pintaria «IVA (10 %) 0,00»: el comprador leeria
        // que se le cobra un impuesto que no se le cobra, justo donde hay que decirle lo contrario.
        givenDdu(1000);
        givenCustoms(0, false, false);

        CheckoutTotals totales = service.compute("JP", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)));

        assertThat(totales.taxRateBps()).isZero();
    }

    @Test
    void enDduNiSiquieraSePreguntaElImporteDelImpuesto() {
        // No es cosmetica: preguntarlo y descartarlo deja la puerta abierta a que alguien «arregle» el
        // cero devolviendo el valor preguntado. En DDU ese importe no se calcula.
        givenDdu(1000);
        givenCustoms(0, false, false);

        service.compute("JP", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)));

        verify(taxService, never()).taxCentsFor(any(), any(), anyInt());
    }

    @Test
    void enDduElPorteSubvencionadoNoResucitaElImpuesto() {
        // El recalculo del impuesto sobre el porte realmente cobrado tiene su propio camino. Sin la
        // guarda, una subvencion de envio lo volvia a calcular y el cero se perdia por la puerta de atras.
        givenDdu(1000);
        givenCustoms(0, false, false);

        CheckoutTotals totales = service.compute("JP", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                new CheckoutTotalsService.Subsidy(20_00, 0));

        assertThat(totales.taxCents()).isZero();
        assertThat(totales.shippingCents()).isZero();
    }

    // ── El régimen lo decide QUIEN LLEVA el paquete, no el país ──────────────────────────────────

    /** El país dice DDP —otro transportista lo lleva con el impuesto incluido—, pero este no recauda. */
    private void elPaisEsDdpPeroEsteTransportistaNoRecauda() {
        when(customsValuationService.taxModeFor(any())).thenReturn(TaxMode.DDP);
        when(transportistas.llamado("FOURPX")).thenReturn(Optional.of(cuatroPx));
        when(cuatroPx.taxModeFor("RS")).thenReturn(TaxMode.DDU);
        lenient().when(taxService.rateBpsFor(any(), any())).thenReturn(2000);
        lenient().when(taxService.taxCentsFor(any(), any(), anyInt())).thenReturn(24_00);
        givenCustoms(0, false, false);
    }

    @Test
    void conUnTransportistaQueNoRecaudaNoSeCobraElImpuestoAunqueElPaisSeaDdp() {
        // Serbia, 11-nov-2026: la regla del país dice DDP, 4PX declara DDU. El checkout cobraba el 20 %
        // y el paquete salía con el impuesto a cargo del destinatario. Si esto falla, ha vuelto.
        elPaisEsDdpPeroEsteTransportistaNoRecauda();

        CheckoutTotals totales = service.compute("RS", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("FOURPX", "QC", 100_00));

        assertThat(totales.taxCents()).isZero();
        assertThat(totales.taxRateBps()).isZero();
    }

    @Test
    void laValoracionRecibeElRegimenDelTransportistaYNoElDelPais() {
        // El recargo de despacho y el modo que se le enseña al comprador salen de la valoración. Si
        // siguiera leyendo el país, el resumen diría DDP con el impuesto a cero.
        elPaisEsDdpPeroEsteTransportistaNoRecauda();

        service.compute("RS", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("FOURPX", "QC", 100_00));

        verify(customsValuationService).valuate(any(), anyInt(), anyInt(), anyList(),
                org.mockito.ArgumentMatchers.eq(TaxMode.DDU), any());
    }

    @Test
    void elMismoPaisPorElOtroTransportistaSigueCobrandoElImpuesto() {
        // La otra mitad de la convivencia: que 4PX no recaude no puede quitarle el impuesto a quien sí
        // lo liquida. Por eso el régimen no se cambió en la regla del país.
        givenTax(2000, 24_00);
        givenCustoms(0, false, false);
        FulfillmentProvider yunExpress = org.mockito.Mockito.mock(FulfillmentProvider.class);
        when(transportistas.llamado("YUNEXPRESS")).thenReturn(Optional.of(yunExpress));
        when(yunExpress.taxModeFor("RS")).thenReturn(TaxMode.DDP);

        CheckoutTotals totales = service.compute("RS", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("YUNEXPRESS", "THPHR", 100_00));

        assertThat(totales.taxCents()).isEqualTo(24_00);
        assertThat(totales.taxRateBps()).isEqualTo(2000);
    }

    @Test
    void unTransportistaDesconocidoNoDejaElCalculoSinRegimen() {
        // Un nombre que nadie reconoce —un pedido antiguo, un proveedor apagado— cae en la regla del
        // país. Lo contrario sería dejar de cobrar el impuesto por una errata en una columna de texto.
        givenTax(2100, 25_20);
        givenCustoms(0, false, false);
        when(transportistas.llamado("NADIE")).thenReturn(Optional.empty());

        CheckoutTotals totales = service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("NADIE", "X", 100_00));

        assertThat(totales.taxCents()).isEqualTo(25_20);
    }

    // ── El tope de valor es del contrato del transportista ───────────────────────────────────────

    @Test
    void elTopeDelTransportistaLlegaALaValoracionParaQueElPedidoSeRechace() {
        // Serbia por 4PX admite 50 EUR. Si el límite no llegara a la valoración, el pedido se cobraría y
        // el transportista lo rechazaría al recibirlo. El tope es POR BULTO y en neto: se pregunta con el valor del bulto
        // (100,00), no con el del pedido que traía el envío (116,00).
        givenTax(2000, 24_00);
        givenCustoms(0, false, false);
        when(contrato.rechazoPorValor("FOURPX", "QC", "RS", 100_00)).thenReturn(Optional.of("50 EUR"));

        service.compute("RS", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)),
                CheckoutTotalsService.Subsidy.NONE, new CheckoutTotalsService.Envio("FOURPX", "QC", 116_00));

        verify(customsValuationService).valuate(any(), anyInt(), anyInt(), anyList(), any(),
                org.mockito.ArgumentMatchers.eq("50 EUR"));
    }

    @Test
    void sinOpcionCotizadaNoSePreguntaNingunTope() {
        // La tarifa de la tabla de zonas no tiene canal: no hay contrato que consultar.
        givenTax(2100, 25_20);
        givenCustoms(0, false, false);

        service.compute("ES", null, 100_00, 20_00, List.of(new DutyParcel(100_00, 1)));

        verify(contrato, never()).rechazoPorValor(any(), any(), any(), anyInt());
    }
}
