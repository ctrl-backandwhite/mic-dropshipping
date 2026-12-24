package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A quién se le pide la guía de un pedido.
 *
 * <p>Desde que conviven dos transportistas, el pedido guarda cuál de ellos cobró el porte. Elegir mal
 * aquí no da error: se cobra un porte y se paga otro, y el cliente recibe el paquete de quien no eligió
 * —o no lo recibe—. Por eso el caso «no sé quién es» no cae en ninguno, en vez de caer en el primero.
 *
 * <p>Los pedidos que no lo anotan no caen en ningún transportista: ni en el primario ni en otro.
 */
class FulfillmentProviderSelectorTest {

    private final FulfillmentProvider yunExpress = new TestCarrier("YUNEXPRESS");
    private final FulfillmentProvider segundo = new TestCarrier("SEGUNDO");

    private final FulfillmentProviderSelector selector = new FulfillmentProviderSelector(List.of(yunExpress, segundo));

    @Test
    void picksTheCarrierThatChargedTheFreight() {
        assertThat(selector.forTarget(orderOf("SEGUNDO"))).contains(segundo);
        assertThat(selector.forTarget(orderOf("YUNEXPRESS"))).contains(yunExpress);
    }

    @Test
    void anOrderWithoutRecordedCarrierGoesToNoneNotEvenThePrimary() {
        // Lo que se rompía: los pedidos anteriores a la columna caían en el primario y se emitían con el
        // canal de configuración, sin mirar qué llevaban. Sin transportista anotado no se elige a nadie.
        assertThat(selector.forTarget(orderOf(null))).isEmpty();
        assertThat(selector.forTarget(orderOf("   "))).isEmpty();
        assertThat(selector.forTarget(null)).isEmpty();
    }

    @Test
    void picksNobodyIfTheRecordedCarrierIsUnavailable() {
        // SEGUNDO apagado, o un valor que ya no existe. Despachar por el otro sería pagar un porte distinto
        // del que se cobró, así que aquí no se sustituye: se devuelve vacío y quien llame decide.
        assertThat(selector.forTarget(orderOf("DHL"))).isEmpty();
        assertThat(selector.forTarget(orderOf("DESCONOCIDO"))).isEmpty();
    }

    @Test
    void findsACarrierByNameWhenThereIsNoOrderAtHand() {
        // El webhook de un transportista llega sin pedido: trae su propio identificador y hay que
        // localizar a quien sabe descifrarlo.
        assertThat(selector.named("YUNEXPRESS")).contains(yunExpress);
        assertThat(selector.named("SEGUNDO")).contains(segundo);
        assertThat(selector.named("DHL")).isEmpty();
        assertThat(selector.named(null)).isEmpty();
    }

    @Test
    void findsACarrierByTypeWhenItsConcreteImplementationIsNeeded() {
        // El webhook de un transportista llega con su formato y su cifrado, y eso lo sabe su clase, no
        // el contrato común. Se busca por tipo y no por nombre porque lo que se necesita es justo esa
        // implementación: el nombre es un dato suyo, el tipo es lo que garantiza que sabe descifrarlo.
        assertThat(selector.ofType(TestCarrier.class)).isNotEmpty();
        assertThat(selector.ofType(FulfillmentProvider.class)).isNotEmpty();
    }

    @Test
    void recognisesTheNameWithSpacesOrInLowercase() {
        // El valor viene de una columna de texto, no de un enum.
        assertThat(selector.forTarget(orderOf("  segundo  "))).contains(segundo);
        assertThat(selector.forTarget(orderOf("YunExpress"))).contains(yunExpress);
    }

    private static Order orderOf(String carrier) {
        Order order = new Order();
        order.setShippingCarrier(carrier);
        return order;
    }

    /** Un transportista que solo sabe decir cómo se llama: es lo único que mira el selector. */
    private record TestCarrier(String name) implements FulfillmentProvider {

        @Override
        public String name() {
            return name;
        }

        @Override
        public boolean isSupported(String countryCode) {
            return true;
        }

        @Override
        public List<SupportedCountry> supportedCountries() {
            return List.of();
        }

        @Override
        public ShippingQuote quote(String countryCode, ParcelSpec parcel) {
            return null;
        }

        @Override
        public List<FulfillmentResult> createShipments(Order order) {
            return List.of();
        }

        @Override
        public TrackingSnapshot track(String trackingNumber, Instant forwardedAt, String countryCode) {
            return null;
        }

        @Override
        public TaxMode taxModeFor(String countryCode) {
            return TaxMode.DDP;
        }
    }
}
