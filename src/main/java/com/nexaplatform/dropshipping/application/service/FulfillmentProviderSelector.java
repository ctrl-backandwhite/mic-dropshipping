package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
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
public class FulfillmentProviderSelector {

    private final List<FulfillmentProvider> transportistas;

    public FulfillmentProviderSelector(List<FulfillmentProvider> transportistas) {
        this.transportistas = List.copyOf(transportistas);
    }

    /**
     * El transportista que lleva este pedido, o vacío si el pedido no lo anota o el que lo lleva no está
     * disponible.
     */
    public Optional<FulfillmentProvider> para(Order pedido) {
        return llamado(pedido == null ? null : pedido.getShippingCarrier());
    }

    /** ¿El comprador de este pedido paga los impuestos al recibirlo, en vez de haberlos pagado ya en la tienda? */
    public boolean pagaImpuestosAlRecibir(Order pedido) {
        return para(pedido).map(t -> t.taxModeFor(pedido.getShippingCountry()) == TaxMode.DDU).orElse(false);
    }

    /**
     * El transportista de este tipo concreto.
     *
     * <p>Lo pide lo que solo sabe hacer una implementación y no el contrato común: descifrar el webhook
     * de su propio transportista, por ejemplo. Se busca por tipo y no por nombre a propósito —el nombre
     * es un dato suyo, el tipo es lo que garantiza que tiene ese método—.
     */
    public <T extends FulfillmentProvider> Optional<T> deTipo(Class<T> tipo) {
        return transportistas.stream().filter(tipo::isInstance).map(tipo::cast).findFirst();
    }

    /**
     * El transportista que se llama así, sin pedido de por medio.
     *
     * <p>Lo necesita lo que llega del propio transportista y no de un pedido —un webhook, por ejemplo—,
     * donde hay que localizar a quien sabe interpretar ese mensaje. A diferencia de {@link #para(Order)},
     * aquí un nombre vacío no cae en el primario: si nadie ha dicho de quién es, no se elige por él.
     */
    public Optional<FulfillmentProvider> llamado(String nombre) {
        if (nombre == null || nombre.isBlank()) {
            return Optional.empty();
        }
        String buscado = nombre.trim();
        return transportistas.stream().filter(transportista -> buscado.equalsIgnoreCase(transportista.nombre()))
                .findFirst();
    }
}
