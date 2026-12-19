package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.Origen;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Bin;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Limits;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Los hallazgos de la revisión de seguridad del envío mixto (19-dic-2026): reparto y tarifa con el mismo divisor,
 * el proveedor que cruza las dos clases no ofrece la opción dividida, y la lista del checkout no pierde una familia.
 */
class SeguridadEnvioMixtoTest {

    private static final Limits LIMITES = new Limits(2000, 0, 0).conDivisor(8000);
    private static final String A = "proveedor-A";
    private static final String B = "proveedor-B";

    private static Unit bolso(String proveedor) {
        return new Unit(0, 350, 3000, 280, 200, 110, false, proveedor, "42|bolso");
    }

    private static Unit reloj(String proveedor) {
        return new Unit(1, 60, 1500, 120, 100, 80, true, proveedor, "91|reloj");
    }

    // ---------------------------------------------------------------- IMPORTANTE 3: un solo divisor

    @Test
    void unCanalSinFilaRepartePorElMismoDivisorConElQueSeTarifa() {
        // Qué se rompía: sin fila en carrier_channel_limit (THZXR, ZBZXRPH, DHZXRPH) el reparto no aplicaba volumétrico
        // (divisor 0) y la tarifa sí (el global, 6000): se repartía un bulto que luego no tenía tarifa.
        ChannelLimit global = new ChannelLimit("THZXR", "ES", 2000, 6000, 0, 0, 0, 0, false, Origen.GLOBAL);

        assertThat(global.divisorDeReparto()).isEqualTo(6000);
        assertThat(global.divisorDeReparto()).isEqualTo(global.volumetricDivisor());
    }

    @Test
    void siElEscalarGlobalNoAplicaVolumetricoElRepartoTampoco() {
        ChannelLimit global = new ChannelLimit("THZXR", "ES", 2000, 0, 0, 0, 0, 0, false, Origen.GLOBAL);

        assertThat(global.divisorDeReparto()).isZero();
    }

    @Test
    void bolsosYRelojesPorUnCanalSinFilaQuedanEnBultosQueSiTienenTarifa() {
        // 2 bolsos + 2 relojes por THZXR sin fila (global, 6000): dos bolsos solos ya facturan 2.053 g, así que se
        // reparten y NINGÚN bulto pasa de 2.000 g facturables: el que se cotiza es el que tiene tarifa.
        ChannelLimit global = new ChannelLimit("THZXR", "ES", 2000, 6000, 0, 0, 0, 0, false, Origen.GLOBAL);
        CarrierChannelLimitService limites = mock(CarrierChannelLimitService.class);
        when(limites.resolve(anyString(), anyString(), anyString())).thenReturn(global);
        CustomsDutyLinesService servicio = new CustomsDutyLinesService(limites);
        List<Bin> capturados = new ArrayList<>();
        List<CustomsDutyLinesService.Line> lineas = List.of(
                new CustomsDutyLinesService.Line(UUID.randomUUID(), "420222", "Handbag", "CN", 2, 3000, 350, 280, 200,
                        110, false, null),
                new CustomsDutyLinesService.Line(UUID.randomUUID(), "910211", "Watch", "CN", 2, 1500, 60, 120, 100, 80,
                        true, null));

        servicio.parcelsOf(lineas, "YUNEXPRESS", "THZXR", "ES", bins -> {
            capturados.addAll(bins);
            return bins;
        });

        assertThat(capturados).hasSizeGreaterThanOrEqualTo(2);
        assertThat(capturados).allSatisfy(
                b -> assertThat(ParcelSplitter.pesoFacturable(b.units(), List.of(), 6000)).isLessThanOrEqualTo(2000));
    }

    // ---------------------------------------------------------------- Decisión del titular: proveedor que cruza clases

    @Test
    void unProveedorQueCruzaLasDosClasesConOtroDeGeneralDejaElPedidoMixto() {
        assertThat(RepartoPorClase.dejaPedidoMixto(List.of(bolso(A), reloj(A), bolso(B)), LIMITES, LIMITES)).isTrue();
    }

    @Test
    void conUnSoloProveedorNoDejaElPedidoMixto() {
        assertThat(RepartoPorClase.dejaPedidoMixto(List.of(bolso(A), bolso(A), reloj(A), reloj(A)), LIMITES, LIMITES))
                .isFalse();
    }

    @Test
    void conUnProveedorPorClaseNoDejaElPedidoMixto() {
        assertThat(RepartoPorClase.dejaPedidoMixto(List.of(bolso(A), reloj(B)), LIMITES, LIMITES)).isFalse();
    }

    @Test
    void unidadesSinProveedorNoCuentanParaElCruce() {
        assertThat(RepartoPorClase.dejaPedidoMixto(List.of(bolso(null), reloj(null), bolso(null)), LIMITES, LIMITES))
                .isFalse();
    }

    private static ProductEntity producto(String hs, String bateria, int gramos, int l, int a, int h,
            SupplierEntity proveedor) {
        ProductEntity p = ProductEntity.builder().hsCode(hs).batteryType(bateria).packageWeightGrams(gramos).lengthMm(l)
                .widthMm(a).heightMm(h).build();
        p.setSupplier(proveedor);
        return p;
    }

    private static SupplierEntity proveedor() {
        SupplierEntity s = new SupplierEntity();
        s.setId(UUID.randomUUID());
        return s;
    }

    @Test
    void elAgregadorNoOfreceLaDivisionSiElProveedorCruzaLasClases() {
        SupplierEntity a = proveedor();
        SupplierEntity b = proveedor();
        ParcelAggregator cruzado = new ParcelAggregator();
        cruzado.add(producto("420222", "NONE", 350, 280, 200, 110, a), null, 1, 3000);
        cruzado.add(producto("910211", "BUTTON_CELL", 60, 120, 100, 80, a), null, 1, 1500);
        cruzado.add(producto("420222", "NONE", 350, 280, 200, 110, b), null, 1, 3000);
        ParcelAggregator limpio = new ParcelAggregator();
        limpio.add(producto("420222", "NONE", 350, 280, 200, 110, a), null, 2, 3000);
        limpio.add(producto("910211", "BUTTON_CELL", 60, 120, 100, 80, a), null, 2, 1500);
        ParcelAggregator.Topes topes = new ParcelAggregator.Topes(2000, 0, 8000);

        assertThat(cruzado.hayMezcla()).isTrue();
        assertThat(cruzado.admiteDivision(topes)).as("A cruza las clases y B aporta solo general: mixto").isFalse();
        assertThat(limpio.admiteDivision(topes)).isTrue();
    }

    @Test
    void unCodigoCompuestoQueLaCotizacionNoOfreceSeRechazaEnVezDeCaerAOtro() {
        ShippingQuote sinCombinadas = new ShippingQuote(true, "ES", 990, "YUNEXPRESS", "x", 5, 8, "EU",
                List.of(new ShippingOption("THZXR", "Global battery", 990, 5, 8, "YUNEXPRESS")));

        assertThatThrownBy(() -> ShippingOptionResolver.exigeLaCombinadaPedida(sinCombinadas, "THPHR+THZXR"))
                .isInstanceOf(BusinessException.class);
        // Un código normal, o ausente, no es asunto de esta comprobación.
        ShippingOptionResolver.exigeLaCombinadaPedida(sinCombinadas, "THZXR");
        ShippingOptionResolver.exigeLaCombinadaPedida(sinCombinadas, null);
    }

    @Test
    void unCodigoCompuestoOfrecidoSeAcepta() {
        ShippingOption mixta = ShippingOption.mixta(new ShippingOption("THPHR", "g", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 990, 5, 8, "YUNEXPRESS"));
        ShippingQuote conCombinada = new ShippingQuote(true, "ES", 1590, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixta));

        ShippingOptionResolver.exigeLaCombinadaPedida(conCombinada, "thphr+thzxr");
    }

    // ---------------------------------------------------------------- MENOR 4: no perder una familia

    @Test
    void laRecotizacionConservaLasOpcionesDeLaOtraFamilia() {
        ShippingOption comun = new ShippingOption("THZXR", "Global battery", 1980, 5, 8, "YUNEXPRESS");
        ShippingOption mixta = ShippingOption.mixta(new ShippingOption("THPHR", "g", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 990, 5, 8, "YUNEXPRESS"));
        ShippingOption mixtaNueva = ShippingOption.mixta(new ShippingOption("THPHR", "g", 1200, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 1980, 5, 8, "YUNEXPRESS"));
        ShippingQuote original = new ShippingQuote(true, "ES", 1590, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixta, comun));
        ShippingQuote recotizada = new ShippingQuote(true, "ES", 3180, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixtaNueva));

        ShippingQuote vista = CheckoutPreviewService.conLaOtraFamilia(recotizada, original, true);

        assertThat(vista.options()).extracting(ShippingOption::code).containsExactly("THZXR", "THPHR+THZXR");
        assertThat(vista.options().get(1).amountUsdCents()).as("la elegida, recotizada").isEqualTo(3180);
    }

    @Test
    void laRecotizacionDeUnEnvioJuntoConservaLasCombinadas() {
        ShippingOption comun = new ShippingOption("THZXR", "Global battery", 1980, 5, 8, "YUNEXPRESS");
        ShippingOption comunNueva = new ShippingOption("THZXR", "Global battery", 2970, 5, 8, "YUNEXPRESS");
        ShippingOption mixta = ShippingOption.mixta(new ShippingOption("THPHR", "g", 600, 6, 10, "YUNEXPRESS"),
                new ShippingOption("THZXR", "b", 990, 5, 8, "YUNEXPRESS"));
        ShippingQuote original = new ShippingQuote(true, "ES", 1590, "YUNEXPRESS", "x", 6, 10, "EU",
                List.of(mixta, comun));
        ShippingQuote recotizada = new ShippingQuote(true, "ES", 2970, "YUNEXPRESS", "x", 5, 8, "EU",
                List.of(comunNueva));

        ShippingQuote vista = CheckoutPreviewService.conLaOtraFamilia(recotizada, original, false);

        assertThat(vista.options()).extracting(ShippingOption::code).containsExactly("THPHR+THZXR", "THZXR");
        assertThat(vista.options().get(1).amountUsdCents()).isEqualTo(2970);
    }

    @Test
    void sinOriginalLaRecotizadaQuedaTalCual() {
        ShippingQuote recotizada = new ShippingQuote(true, "ES", 2970, "YUNEXPRESS", "x", 5, 8, "EU",
                List.of(new ShippingOption("THZXR", "b", 2970, 5, 8, "YUNEXPRESS")));

        assertThat(CheckoutPreviewService.conLaOtraFamilia(recotizada, null, false)).isSameAs(recotizada);
    }
}
