package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.orders.application.port.OrderCarriers;
import com.nx036.dropshipping.orders.domain.model.Order;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * A quién se le pide la guía —y a quién se le pregunta por el seguimiento— de un pedido concreto.
 *
 * <p>Existe porque desde que hay dos transportistas ya no vale con inyectar «el» transportista: el que
 * cobró el porte lo decidió el cliente al elegir su forma de envío, y quedó anotado en el pedido. Pedirle
 * la guía a otro no da ningún error visible —los dos responden—, simplemente se cobra un porte y se paga
 * otro, y el paquete sale por quien nadie eligió.
 *
 * <p>Dos casos, y los dos justifican que esto devuelva un {@link Optional} en vez de un transportista
 * siempre:
 *
 * <ul>
 *   <li><b>El pedido dice quién es y está disponible</b> → ese, sin más.</li>
 *   <li><b>El pedido no lo dice, o lo dice pero no está disponible</b> —el transportista apagado, un valor
 *       que ya no existe, o un pedido anterior a la columna— → <b>ninguno</b>. Antes un pedido sin
 *       transportista caía en el primario y se emitía con el canal de configuración, sin mirar qué
 *       llevaba; sustituir a quien cobró el porte es justo el fallo que esta clase evita. Se devuelve
 *       vacío y quien llama decide qué hacer: al despachar, un fallo permanente con el motivo
 *       {@code CANAL_NO_ADMISIBLE} que alguien tiene que mirar; al seguir, no inventar hitos.</li>
 * </ul>
 *
 * <p>El nombre se compara sin distinguir mayúsculas y quitando espacios porque viaja en una columna de
 * texto, no en un enum.
 */
@Service
public class FulfillmentProviderSelector implements OrderCarriers {

    private final List<FulfillmentProvider> carriers;

    public FulfillmentProviderSelector(List<FulfillmentProvider> carriers) {
        this.carriers = List.copyOf(carriers);
    }

    /**
     * El transportista que lleva este pedido, o vacío si el pedido no lo anota o el que lo lleva no está
     * disponible.
     */
    public Optional<FulfillmentProvider> forTarget(Order order) {
        return named(order == null ? null : order.getShippingCarrier());
    }

    /** ¿El comprador de este pedido paga los impuestos al recibirlo, en vez de haberlos pagado ya en la tienda? */
    @Override
    public boolean paysTaxesOnDelivery(Order order) {
        return forTarget(order).map(t -> t.taxModeFor(order.getShippingCountry()) == TaxMode.DDU).orElse(false);
    }

    @Override
    public Optional<TaxMode> taxModeOf(String carrier, String country) {
        return named(carrier).map(quotedCarrier -> quotedCarrier.taxModeFor(country));
    }

    /**
     * El transportista de este tipo concreto.
     *
     * <p>Lo pide lo que solo sabe hacer una implementación y no el contrato común: descifrar el webhook
     * de su propio transportista, por ejemplo. Se busca por tipo y no por nombre a propósito —el nombre
     * es un dato suyo, el tipo es lo que garantiza que tiene ese método—.
     */
    public <T extends FulfillmentProvider> Optional<T> ofType(Class<T> kind) {
        return carriers.stream().filter(kind::isInstance).map(kind::cast).findFirst();
    }

    /**
     * El transportista que se llama así, sin pedido de por medio.
     *
     * <p>Lo necesita lo que llega del propio transportista y no de un pedido —un webhook, por ejemplo—,
     * donde hay que localizar a quien sabe interpretar ese mensaje. A diferencia de {@link #forTarget(Order)},
     * aquí un nombre vacío no cae en el primario: si nadie ha dicho de quién es, no se elige por él.
     */
    public Optional<FulfillmentProvider> named(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String buscado = name.trim();
        return carriers.stream().filter(carrier -> buscado.equalsIgnoreCase(carrier.name())).findFirst();
    }
}
