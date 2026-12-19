package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.FulfillmentRouter;
import com.nexaplatform.dropshipping.application.service.ShippingQuoteService;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Cómo se pesa el carrito antes de pedir tarifa.
 *
 * <p>Lo que se comprueba aquí es el peso que sale del carrito y las salvaguardas de las líneas raras
 * —cantidad cero, producto que ya no está, lista vacía—, no la tarifa: esa la ponen los transportistas.
 *
 * <p>Desde el 18-ago-2026 la cotización no va a un transportista fijo sino a {@link FulfillmentRouter},
 * que pregunta a todos los que puedan llevar ese pedido. Por eso el doble que recibe el bulto pesado es
 * el enrutador y no el proveedor: el proveedor se queda solo para la lista de países de la portada.
 */
@ExtendWith(MockitoExtension.class)
class ShippingQuoteServiceTest {

    @Mock
    ProductRepository productRepository;
    @Mock
    FulfillmentProvider cainiao;
    @Mock
    FulfillmentRouter router;
    @InjectMocks
    ShippingQuoteService service;

    @Captor
    ArgumentCaptor<ParcelSpec> parcelCaptor;
    @Captor
    ArgumentCaptor<List<ParcelSpec>> bultosCaptor;

    private static ProductEntity product(Integer packageWeight, Integer weight) {
        return ProductEntity.builder().packageWeightGrams(packageWeight).weightGrams(weight).build();
    }

    private static ShippingQuote okQuote() {
        return new ShippingQuote(true, "ES", 999, "Standard Shipping", "Standard Shipping", 7, 15, "EU");
    }

    @Test
    void un_carrito_de_5_kg_se_cotiza_como_tres_bultos_de_2_kg_como_maximo() {
        // 13-dic-2026: cada bulto de 2 kg es una guía y paga su tarifa. Cotizar 5 kg como un solo bulto
        // cobraba un registro donde se pagan tres, y por encima de 2 kg no hay tarifa guardada.
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(500, null)));
        when(router.cotizarBultos(eq("ES"), bultosCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 10)));

        assertThat(bultosCaptor.getValue()).hasSize(3);
        assertThat(bultosCaptor.getValue()).allMatch(b -> b.weightGrams() <= 2000);
        assertThat(bultosCaptor.getValue().stream().mapToInt(ParcelSpec::weightGrams).sum()).isEqualTo(5000);
    }

    @Test
    void el_reparto_de_la_cotizacion_tambien_parte_por_valor_como_la_aduana() {
        // Medido en PRE (13-dic-2026): la aduana partía por el tope de valor del transportista (155 USD por
        // bulto) y la cotización no, así que se cobraba el envío de 1 bulto y el derecho de 2.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "maxValorPorBulto", 15_500);
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(300, null)));
        when(router.cotizarBultos(eq("ES"), bultosCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 3, 6_000)));

        // 3 × 60 USD = 180 USD > 155 USD: dos bultos aunque pesen 900 g.
        assertThat(bultosCaptor.getValue()).hasSize(2);
    }

    @Test
    void quote_usesPackageWeightTimesQuantity() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(300, 100)));
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        ShippingQuote result = service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 2)));

        // packageWeightGrams (300) tiene prioridad sobre weightGrams; 300 * 2 = 600.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(600);
        assertThat(result.supported()).isTrue();
    }

    @Test
    void quote_fallsBackToWeightGramsWhenPackageWeightMissing() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(null, 250)));
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 1)));

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(250);
    }

    @Test
    void quote_defaultsTo500WhenProductHasNoWeights() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(null, 0)));
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 1)));

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(500);
    }

    @Test
    void quote_defaultsTo500WhenProductNotFound() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.empty());
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 1)));

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(500);
    }

    @Test
    void quote_treatsZeroOrNegativeQuantityAsOne() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(200, null)));
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 0)));

        // Math.max(1, quantity) => 200 * 1.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(200);
    }

    @Test
    void quote_sumsAcrossMultipleLines() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        when(productRepository.findById(a)).thenReturn(Optional.of(product(100, null)));
        when(productRepository.findById(b)).thenReturn(Optional.of(product(400, null)));
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES",
                List.of(new ShippingQuoteService.Line(a, null, 3), new ShippingQuoteService.Line(b, null, 1)));

        // 100*3 + 400*1 = 700.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(700);
    }

    @Test
    void quote_nullLinesProducesMinimumWeightOfOne() {
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", null);

        // Sin líneas el peso es 0, pero el guard Math.max(1, weight) lo eleva a 1; el repo no se toca.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(1);
        verifyNoInteractions(productRepository);
    }

    @Test
    void quote_emptyLinesProducesMinimumWeightOfOne() {
        when(router.cotizar(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of());

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(1);
    }

    /** Un destino que ningún transportista cubre se devuelve tal cual, sin maquillarlo. */
    @Test
    void quote_devuelveSinCoberturaTalCual() {
        ShippingQuote sinCobertura = ShippingQuote.unsupported("XX");
        when(router.cotizar(eq("XX"), any(ParcelSpec.class), anyList())).thenReturn(sinCobertura);

        ShippingQuote result = service.quote("XX", List.of());

        assertThat(result).isSameAs(sinCobertura);
        assertThat(result.supported()).isFalse();
    }

    @Test
    void supportedCountries_esLaUnionDeTodosLosTransportistas() {
        // Al ROUTER y no a un transportista: es quien tiene la lista, y la cobertura que se enseña es la
        // UNIÓN. Preguntando a uno, un destino que solo cubre el otro no aparecía en el desplegable.
        FulfillmentProvider.SupportedCountry es = new FulfillmentProvider.SupportedCountry("ES", "Spain");
        when(router.paisesCubiertos()).thenReturn(List.of(es));

        List<FulfillmentProvider.SupportedCountry> result = service.supportedCountries();

        assertThat(result).containsExactly(es);
    }

    // ── Carritos que mezclan mercancía con batería y sin ella (19-dic-2026) ────────────────────────

    private static ProductEntity bolso() {
        return ProductEntity.builder().hsCode("420222").batteryType("NONE").packageWeightGrams(350).lengthMm(280)
                .widthMm(200).heightMm(110).build();
    }

    private static ProductEntity reloj() {
        return ProductEntity.builder().hsCode("910211").batteryType("BUTTON_CELL").packageWeightGrams(60).lengthMm(120)
                .widthMm(100).heightMm(80).build();
    }

    @Test
    void un_carrito_con_bolsos_y_relojes_con_pila_se_cotiza_por_el_camino_mixto() {
        // Qué se rompía en PRE: dos bolsos + dos relojes se cotizaban como un solo reparto apilado (280x200x300 mm =
        // 2.100 g facturables) y no tenían ningún canal. Ahora el carrito mixto pide al enrutador las dos familias
        // de opciones: el envío junto y el dividido por clase.
        UUID idBolso = UUID.randomUUID();
        UUID idReloj = UUID.randomUUID();
        when(productRepository.findById(idBolso)).thenReturn(Optional.of(bolso()));
        when(productRepository.findById(idReloj)).thenReturn(Optional.of(reloj()));
        org.mockito.ArgumentCaptor<com.nexaplatform.dropshipping.application.service.ParcelAggregator.PorClase> porClase = org.mockito.ArgumentCaptor
                .forClass(com.nexaplatform.dropshipping.application.service.ParcelAggregator.PorClase.class);
        when(router.cotizarMixto(eq("ES"), bultosCaptor.capture(), porClase.capture(), anyList()))
                .thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(idBolso, null, 2),
                new ShippingQuoteService.Line(idReloj, null, 2)));

        // Junto: con el volumétrico a 8000 los dos bolsos y los dos relojes ya no caben en uno.
        assertThat(bultosCaptor.getValue()).hasSize(2);
        assertThat(porClase.getValue().generales()).hasSize(1);
        assertThat(porClase.getValue().baterias()).hasSize(1);
        assertThat(porClase.getValue().generales().get(0).withBattery()).isFalse();
        assertThat(porClase.getValue().baterias().get(0).withBattery()).isTrue();
        org.mockito.Mockito.verify(router, org.mockito.Mockito.never()).cotizarBultos(any(), anyList(), anyList());
    }

    @Test
    void un_carrito_sin_mezcla_se_cotiza_como_siempre_sin_tocar_el_camino_mixto() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(bolso()));
        when(router.cotizarBultos(eq("ES"), anyList(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 8)));

        org.mockito.Mockito.verify(router, org.mockito.Mockito.never()).cotizarMixto(any(), any(), any(), anyList());
    }

    @Test
    void los_bultos_del_plan_dividido_van_primero_los_generales_y_luego_los_de_bateria() {
        UUID idBolso = UUID.randomUUID();
        UUID idReloj = UUID.randomUUID();
        when(productRepository.findById(idBolso)).thenReturn(Optional.of(bolso()));
        when(productRepository.findById(idReloj)).thenReturn(Optional.of(reloj()));
        List<ShippingQuoteService.Line> lineas = List.of(new ShippingQuoteService.Line(idReloj, null, 1),
                new ShippingQuoteService.Line(idBolso, null, 1));

        List<ParcelSpec> divididos = service.bultosDe(lineas, true);
        List<ParcelSpec> juntos = service.bultosDe(lineas, false);

        assertThat(divididos).extracting(ParcelSpec::withBattery).containsExactly(false, true);
        assertThat(juntos).hasSize(1);
    }

    @Test
    void el_divisor_volumetrico_cero_desactiva_el_reparto_por_volumen() {
        UUID idBolso = UUID.randomUUID();
        UUID idReloj = UUID.randomUUID();
        when(productRepository.findById(idBolso)).thenReturn(Optional.of(bolso()));
        when(productRepository.findById(idReloj)).thenReturn(Optional.of(reloj()));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "divisorVolumetrico", 0);

        List<ParcelSpec> juntos = service.bultosDe(List.of(new ShippingQuoteService.Line(idBolso, null, 2),
                new ShippingQuoteService.Line(idReloj, null, 2)), false);

        assertThat(juntos).as("sin volumétrico solo cuenta el peso real (820 g): un solo bulto").hasSize(1);
    }

    @Test
    void si_un_proveedor_cruza_las_dos_clases_no_se_ofrece_la_division_solo_el_envio_junto() {
        // Decisión del titular (19-dic-2026): el proveedor A lleva bolso y reloj y el B otro bolso; el reparto por clase
        // dejaría un pedido de almacén «varios paquetes → varias guías», que el almacén no prepara.
        com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity a = new com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity();
        a.setId(UUID.randomUUID());
        com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity b = new com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierEntity();
        b.setId(UUID.randomUUID());
        ProductEntity bolsoA = bolso();
        bolsoA.setSupplier(a);
        ProductEntity relojA = reloj();
        relojA.setSupplier(a);
        ProductEntity bolsoB = bolso();
        bolsoB.setSupplier(b);
        UUID i1 = UUID.randomUUID();
        UUID i2 = UUID.randomUUID();
        UUID i3 = UUID.randomUUID();
        when(productRepository.findById(i1)).thenReturn(Optional.of(bolsoA));
        when(productRepository.findById(i2)).thenReturn(Optional.of(relojA));
        when(productRepository.findById(i3)).thenReturn(Optional.of(bolsoB));
        when(router.cotizarBultos(eq("ES"), anyList(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(i1, null, 1),
                new ShippingQuoteService.Line(i2, null, 1), new ShippingQuoteService.Line(i3, null, 1)));

        org.mockito.Mockito.verify(router, org.mockito.Mockito.never()).cotizarMixto(any(), any(), any(), anyList());
    }
}
