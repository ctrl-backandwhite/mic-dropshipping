package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * El envío de un pedido de varios bultos es la SUMA del de cada bulto (13-dic-2026).
 *
 * <p>Lo que se rompería en producción: cada bulto de 2 kg es una guía y paga su registro. Cotizar el carrito
 * como un solo bulto con el peso total cobraba un registro donde YunExpress factura tres, y además por encima
 * de 2 kg no hay tarifa guardada, así que la compra dependía de preguntar en directo y se bloqueaba si fallaba.
 */
class CotizacionPorBultosTest {

    private final FulfillmentProvider yunexpress = mock(FulfillmentProvider.class);
    private final CarrierEligibilityService elegibilidad = new CarrierEligibilityService(
            ContratoDePrueba.conLasLineasContratadasYLibres("YUNEXPRESS"));
    private FulfillmentRouter enrutador;

    @BeforeEach
    void montaje() {
        enrutador = new FulfillmentRouter(List.of(yunexpress), elegibilidad, 5);
        lenient().when(yunexpress.nombre()).thenReturn("YUNEXPRESS");
        lenient().when(yunexpress.isSupported(anyString())).thenReturn(true);
        // Bulto de 2 kg: la línea de ropa 1.000 céntimos y la general 1.200. Bulto de 1 kg: 600 y 700.
        lenient().when(yunexpress.quote(anyString(), argThat(b -> b != null && b.weightGrams() == 2000)))
                .thenReturn(cotizacion(new ShippingOption("FZZXR", "Ropa", 1000, 5, 8),
                        new ShippingOption("THPHR", "General", 1200, 6, 10)));
        lenient().when(yunexpress.quote(anyString(), argThat(b -> b != null && b.weightGrams() == 1000)))
                .thenReturn(cotizacion(new ShippingOption("FZZXR", "Ropa", 600, 5, 9),
                        new ShippingOption("THPHR", "General", 700, 6, 10)));
    }

    @Test
    void cinco_kilos_en_tres_bultos_cuestan_la_suma_de_los_tres() {
        ShippingQuote q = enrutador.cotizarBultos("ES",
                List.of(ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(1000)),
                List.of(camiseta()));

        assertThat(q.supported()).isTrue();
        ShippingOption ropa = q.options().stream().filter(o -> o.code().equals("FZZXR")).findFirst().orElseThrow();
        assertThat(ropa.amountUsdCents()).isEqualTo(2600);
        // El plazo es el del bulto más lento: el pedido llega cuando llega el último.
        assertThat(ropa.etaMaxDays()).isEqualTo(9);
        assertThat(q.amountUsdCents()).isEqualTo(2600);
    }

    @Test
    void un_canal_que_no_cotiza_algun_bulto_no_se_ofrece() {
        // Para el bulto de 1 kg solo hay línea general: la de ropa no puede llevar el pedido entero.
        lenient().when(yunexpress.quote(anyString(), argThat(b -> b != null && b.weightGrams() == 1000)))
                .thenReturn(cotizacion(new ShippingOption("THPHR", "General", 700, 6, 10)));

        ShippingQuote q = enrutador.cotizarBultos("ES", List.of(ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(1000)),
                List.of(camiseta()));

        assertThat(q.options()).extracting(ShippingOption::code).containsExactly("THPHR");
        assertThat(q.options().get(0).amountUsdCents()).isEqualTo(1900);
    }

    @Test
    void los_bultos_iguales_se_cotizan_una_sola_vez_y_se_multiplican() {
        ShippingQuote q = enrutador.cotizarBultos("ES",
                List.of(ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(2000)),
                List.of(camiseta()));

        assertThat(
                q.options().stream().filter(o -> o.code().equals("FZZXR")).findFirst().orElseThrow().amountUsdCents())
                .isEqualTo(3000);
        org.mockito.Mockito.verify(yunexpress, org.mockito.Mockito.times(1)).quote(anyString(),
                argThat(b -> b != null && b.weightGrams() == 2000));
    }

    @Test
    void por_encima_del_tope_de_bultos_no_se_cotiza() {
        List<ParcelSpec> demasiados = java.util.Collections.nCopies(FulfillmentRouter.MAX_BULTOS_POR_PEDIDO + 1,
                ParcelSpec.ofWeight(2000));

        assertThat(enrutador.cotizarBultos("ES", demasiados, List.of(camiseta())).supported()).isFalse();
    }

    @Test
    void los_bultos_suman_siempre_el_peso_del_carrito_aunque_se_pase_el_tope_de_articulos() {
        // Con más artículos de los que se expanden (10.000), el peso que sobra va en bultos llenos: si no,
        // se cotizaría y cobraría menos envío del que se paga.
        ProductEntity p = ProductEntity.builder().weightGrams(1).hsCode("610910").build();
        p.setId(java.util.UUID.randomUUID());
        ParcelAggregator carrito = new ParcelAggregator();
        carrito.add(p, null, 12_000);

        List<ParcelSpec> bultos = carrito.bultos(2000);

        assertThat(bultos.stream().mapToInt(ParcelSpec::weightGrams).sum()).isEqualTo(12_000);
        assertThat(bultos).allMatch(b -> b.weightGrams() <= 2000);
    }

    private static ShippingQuote cotizacion(ShippingOption... opciones) {
        return new ShippingQuote(true, "ES", opciones[0].amountUsdCents(), "YunExpress", "Standard",
                opciones[0].etaMinDays(), opciones[0].etaMaxDays(), "EU", List.of(opciones));
    }

    private static ProductEntity camiseta() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("610910");
        return p;
    }
}
