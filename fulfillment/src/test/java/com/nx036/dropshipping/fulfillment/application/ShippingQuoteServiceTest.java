package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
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
    ArgumentCaptor<List<ParcelSpec>> parcelsCaptor;

    private static ProductEntity product(Integer packageWeight, Integer weight) {
        return ProductEntity.builder().packageWeightGrams(packageWeight).weightGrams(weight).build();
    }

    private static ShippingQuote okQuote() {
        return new ShippingQuote(true, "ES", 999, "Standard Shipping", "Standard Shipping", 7, 15, "EU");
    }

    @Test
    void a_5_kg_cart_is_quoted_as_three_parcels_of_2_kg_at_most() {
        // 13-dic-2026: cada bulto de 2 kg es una guía y paga su tarifa. Cotizar 5 kg como un solo bulto
        // cobraba un registro donde se pagan tres, y por encima de 2 kg no hay tarifa guardada.
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(500, null)));
        when(router.quoteAllParcels(eq("ES"), parcelsCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 10)));

        assertThat(parcelsCaptor.getValue()).hasSize(3);
        assertThat(parcelsCaptor.getValue()).allMatch(b -> b.weightGrams() <= 2000);
        assertThat(parcelsCaptor.getValue().stream().mapToInt(ParcelSpec::weightGrams).sum()).isEqualTo(5000);
    }

    @Test
    void the_quote_split_also_splits_by_value_like_customs() {
        // Medido en PRE (13-dic-2026): la aduana partía por el tope de valor del transportista (155 USD por
        // bulto) y la cotización no, así que se cobraba el envío de 1 bulto y el derecho de 2.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "maxValuePerParcel", 15_500);
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(300, null)));
        when(router.quoteAllParcels(eq("ES"), parcelsCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 3, 6_000)));

        // 3 × 60 USD = 180 USD > 155 USD: dos bultos aunque pesen 900 g.
        assertThat(parcelsCaptor.getValue()).hasSize(2);
    }

    @Test
    void quote_usesPackageWeightTimesQuantity() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(300, 100)));
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        ShippingQuote result = service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 2)));

        // packageWeightGrams (300) tiene prioridad sobre weightGrams; 300 * 2 = 600.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(600);
        assertThat(result.supported()).isTrue();
    }

    @Test
    void quote_fallsBackToWeightGramsWhenPackageWeightMissing() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(null, 250)));
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 1)));

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(250);
    }

    @Test
    void quote_defaultsTo500WhenProductHasNoWeights() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(null, 0)));
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 1)));

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(500);
    }

    @Test
    void quote_defaultsTo500WhenProductNotFound() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.empty());
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 1)));

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(500);
    }

    @Test
    void quote_treatsZeroOrNegativeQuantityAsOne() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(product(200, null)));
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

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
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES",
                List.of(new ShippingQuoteService.Line(a, null, 3), new ShippingQuoteService.Line(b, null, 1)));

        // 100*3 + 400*1 = 700.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(700);
    }

    @Test
    void quote_nullLinesProducesMinimumWeightOfOne() {
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", null);

        // Sin líneas el peso es 0, pero el guard Math.max(1, weight) lo eleva a 1; el repo no se toca.
        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(1);
        verifyNoInteractions(productRepository);
    }

    @Test
    void quote_emptyLinesProducesMinimumWeightOfOne() {
        when(router.quote(eq("ES"), parcelCaptor.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of());

        assertThat(parcelCaptor.getValue().weightGrams()).isEqualTo(1);
    }

    /** Un destino que ningún transportista cubre se devuelve tal cual, sin maquillarlo. */
    @Test
    void quote_returnsNoCoverageAsIs() {
        ShippingQuote noCoverage = ShippingQuote.unsupported("XX");
        when(router.quote(eq("XX"), any(ParcelSpec.class), anyList())).thenReturn(noCoverage);

        ShippingQuote result = service.quote("XX", List.of());

        assertThat(result).isSameAs(noCoverage);
        assertThat(result.supported()).isFalse();
    }

    @Test
    void supportedCountries_isTheUnionOfAllCarriers() {
        // Al ROUTER y no a un transportista: es quien tiene la lista, y la cobertura que se enseña es la
        // UNIÓN. Preguntando a uno, un destino que solo cubre el otro no aparecía en el desplegable.
        ShippingCarrier.SupportedCountry es = new ShippingCarrier.SupportedCountry("ES", "Spain");
        when(router.coveredCountries()).thenReturn(List.of(es));

        List<ShippingCarrier.SupportedCountry> result = service.supportedCountries();

        assertThat(result).containsExactly(es);
    }

    // ── Carritos que mezclan mercancía con batería y sin ella (19-dic-2026) ────────────────────────

    private static ProductEntity bag() {
        return ProductEntity.builder().hsCode("420222").batteryType("NONE").packageWeightGrams(350).lengthMm(280)
                .widthMm(200).heightMm(110).build();
    }

    private static ProductEntity clock() {
        return ProductEntity.builder().hsCode("910211").batteryType("BUTTON_CELL").packageWeightGrams(60).lengthMm(120)
                .widthMm(100).heightMm(80).build();
    }

    @Test
    void a_cart_with_bags_and_battery_watches_is_quoted_via_the_mixed_path() {
        // Qué se rompía en PRE: dos bolsos + dos relojes se cotizaban como un solo reparto apilado (280x200x300 mm =
        // 2.100 g facturables) y no tenían ningún canal. Ahora el carrito mixto pide al enrutador las dos familias
        // de opciones: el envío junto y el dividido por clase.
        UUID bagId = UUID.randomUUID();
        UUID watchId = UUID.randomUUID();
        when(productRepository.findById(bagId)).thenReturn(Optional.of(bag()));
        when(productRepository.findById(watchId)).thenReturn(Optional.of(clock()));
        org.mockito.ArgumentCaptor<com.nx036.dropshipping.shipping.application.service.ParcelAggregator.ByClass> byClass = org.mockito.ArgumentCaptor
                .forClass(com.nx036.dropshipping.shipping.application.service.ParcelAggregator.ByClass.class);
        when(router.quoteMixed(eq("ES"), parcelsCaptor.capture(), byClass.capture(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(bagId, null, 2),
                new ShippingQuoteService.Line(watchId, null, 2)));

        // Junto: con el volumétrico a 8000 los dos bolsos y los dos relojes ya no caben en uno.
        assertThat(parcelsCaptor.getValue()).hasSize(2);
        assertThat(byClass.getValue().generalParcels()).hasSize(1);
        assertThat(byClass.getValue().batteries()).hasSize(1);
        assertThat(byClass.getValue().generalParcels().get(0).withBattery()).isFalse();
        assertThat(byClass.getValue().batteries().get(0).withBattery()).isTrue();
        org.mockito.Mockito.verify(router, org.mockito.Mockito.never()).quoteAllParcels(any(), anyList(), anyList());
    }

    @Test
    void an_unmixed_cart_is_quoted_as_usual_without_the_mixed_path() {
        UUID id = UUID.randomUUID();
        when(productRepository.findById(id)).thenReturn(Optional.of(bag()));
        when(router.quoteAllParcels(eq("ES"), anyList(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(id, null, 8)));

        org.mockito.Mockito.verify(router, org.mockito.Mockito.never()).quoteMixed(any(), any(), any(), anyList());
    }

    @Test
    void split_plan_parcels_go_general_first_then_battery() {
        UUID bagId = UUID.randomUUID();
        UUID watchId = UUID.randomUUID();
        when(productRepository.findById(bagId)).thenReturn(Optional.of(bag()));
        when(productRepository.findById(watchId)).thenReturn(Optional.of(clock()));
        List<ShippingQuoteService.Line> lines = List.of(new ShippingQuoteService.Line(watchId, null, 1),
                new ShippingQuoteService.Line(bagId, null, 1));

        List<ParcelSpec> split = service.parcelsOf(lines, true);
        List<ParcelSpec> jointOnes = service.parcelsOf(lines, false);

        assertThat(split).extracting(ParcelSpec::withBattery).containsExactly(false, true);
        assertThat(jointOnes).hasSize(1);
    }

    @Test
    void a_zero_volumetric_divisor_disables_the_split_by_volume() {
        UUID bagId = UUID.randomUUID();
        UUID watchId = UUID.randomUUID();
        when(productRepository.findById(bagId)).thenReturn(Optional.of(bag()));
        when(productRepository.findById(watchId)).thenReturn(Optional.of(clock()));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "volumetricDivisor", 0);

        List<ParcelSpec> jointOnes = service.parcelsOf(
                List.of(new ShippingQuoteService.Line(bagId, null, 2), new ShippingQuoteService.Line(watchId, null, 2)),
                false);

        assertThat(jointOnes).as("sin volumétrico solo cuenta el peso real (820 g): un solo bulto").hasSize(1);
    }

    @Test
    void if_a_supplier_spans_both_classes_no_split_is_offered_only_joint_shipping() {
        // Decisión del titular (19-dic-2026): el proveedor A lleva bolso y reloj y el B otro bolso; el reparto por clase
        // dejaría un pedido de almacén «varios paquetes → varias guías», que el almacén no prepara.
        com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity a = new com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity();
        a.setId(UUID.randomUUID());
        com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity b = new com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity();
        b.setId(UUID.randomUUID());
        ProductEntity bagA = bag();
        bagA.setSupplier(a);
        ProductEntity watchA = clock();
        watchA.setSupplier(a);
        ProductEntity bagB = bag();
        bagB.setSupplier(b);
        UUID i1 = UUID.randomUUID();
        UUID i2 = UUID.randomUUID();
        UUID i3 = UUID.randomUUID();
        when(productRepository.findById(i1)).thenReturn(Optional.of(bagA));
        when(productRepository.findById(i2)).thenReturn(Optional.of(watchA));
        when(productRepository.findById(i3)).thenReturn(Optional.of(bagB));
        when(router.quoteAllParcels(eq("ES"), anyList(), anyList())).thenReturn(okQuote());

        service.quote("ES", List.of(new ShippingQuoteService.Line(i1, null, 1),
                new ShippingQuoteService.Line(i2, null, 1), new ShippingQuoteService.Line(i3, null, 1)));

        org.mockito.Mockito.verify(router, org.mockito.Mockito.never()).quoteMixed(any(), any(), any(), anyList());
    }
}
