package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.domain.model.ShippingOption;
import com.nx036.dropshipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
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
class QuoteByParcelsTest {

    private final FulfillmentProvider yunexpress = mock(FulfillmentProvider.class);
    private final CarrierEligibilityService eligibility = new CarrierEligibilityService(
            TestContract.withTheContractedAndUnrestrictedLines("YUNEXPRESS"));
    private FulfillmentRouter router;

    @BeforeEach
    void setUp() {
        router = new FulfillmentRouter(List.of(yunexpress), eligibility, 5);
        lenient().when(yunexpress.name()).thenReturn("YUNEXPRESS");
        lenient().when(yunexpress.isSupported(anyString())).thenReturn(true);
        // Bulto de 2 kg: la línea de ropa 1.000 céntimos y la general 1.200. Bulto de 1 kg: 600 y 700.
        lenient().when(yunexpress.quote(anyString(), argThat(b -> b != null && b.weightGrams() == 2000)))
                .thenReturn(quote(new ShippingOption("FZZXR", "Ropa", 1000, 5, 8),
                        new ShippingOption("THPHR", "General", 1200, 6, 10)));
        lenient().when(yunexpress.quote(anyString(), argThat(b -> b != null && b.weightGrams() == 1000)))
                .thenReturn(quote(new ShippingOption("FZZXR", "Ropa", 600, 5, 9),
                        new ShippingOption("THPHR", "General", 700, 6, 10)));
    }

    @Test
    void five_kilos_in_three_parcels_cost_the_sum_of_the_three() {
        ShippingQuote q = router.quoteAllParcels("ES",
                List.of(ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(1000)),
                List.of(tshirt()));

        assertThat(q.supported()).isTrue();
        ShippingOption clothing = q.options().stream().filter(o -> o.code().equals("FZZXR")).findFirst().orElseThrow();
        assertThat(clothing.amountUsdCents()).isEqualTo(2600);
        // El plazo es el del bulto más lento: el pedido llega cuando llega el último.
        assertThat(clothing.etaMaxDays()).isEqualTo(9);
        assertThat(q.amountUsdCents()).isEqualTo(2600);
    }

    @Test
    void a_channel_that_does_not_quote_some_parcel_is_not_offered() {
        // Para el bulto de 1 kg solo hay línea general: la de ropa no puede llevar el pedido entero.
        lenient().when(yunexpress.quote(anyString(), argThat(b -> b != null && b.weightGrams() == 1000)))
                .thenReturn(quote(new ShippingOption("THPHR", "General", 700, 6, 10)));

        ShippingQuote q = router.quoteAllParcels("ES", List.of(ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(1000)),
                List.of(tshirt()));

        assertThat(q.options()).extracting(ShippingOption::code).containsExactly("THPHR");
        assertThat(q.options().get(0).amountUsdCents()).isEqualTo(1900);
    }

    @Test
    void identical_parcels_are_quoted_once_and_multiplied() {
        ShippingQuote q = router.quoteAllParcels("ES",
                List.of(ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(2000), ParcelSpec.ofWeight(2000)),
                List.of(tshirt()));

        assertThat(
                q.options().stream().filter(o -> o.code().equals("FZZXR")).findFirst().orElseThrow().amountUsdCents())
                .isEqualTo(3000);
        org.mockito.Mockito.verify(yunexpress, org.mockito.Mockito.times(1)).quote(anyString(),
                argThat(b -> b != null && b.weightGrams() == 2000));
    }

    @Test
    void above_the_parcel_cap_nothing_is_quoted() {
        List<ParcelSpec> tooMany = java.util.Collections.nCopies(FulfillmentRouter.MAX_PARCELS_PER_ORDER + 1,
                ParcelSpec.ofWeight(2000));

        assertThat(router.quoteAllParcels("ES", tooMany, List.of(tshirt())).supported()).isFalse();
    }

    @Test
    void parcels_always_add_up_to_cart_weight_even_past_the_item_cap() {
        // Con más artículos de los que se expanden (10.000), el peso que sobra va en bultos llenos: si no,
        // se cotizaría y cobraría menos envío del que se paga.
        ProductEntity p = ProductEntity.builder().weightGrams(1).hsCode("610910").build();
        p.setId(java.util.UUID.randomUUID());
        ParcelAggregator cart = new ParcelAggregator();
        cart.add(p, null, 12_000);

        List<ParcelSpec> parcels = cart.parcels(2000);

        assertThat(parcels.stream().mapToInt(ParcelSpec::weightGrams).sum()).isEqualTo(12_000);
        assertThat(parcels).allMatch(b -> b.weightGrams() <= 2000);
    }

    private static ShippingQuote quote(ShippingOption... opciones) {
        return new ShippingQuote(true, "ES", opciones[0].amountUsdCents(), "YunExpress", "Standard",
                opciones[0].etaMinDays(), opciones[0].etaMaxDays(), "EU", List.of(opciones));
    }

    private static ProductEntity tshirt() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("610910");
        return p;
    }
}
