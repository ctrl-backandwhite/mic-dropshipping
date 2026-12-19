package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;

import java.util.List;
import java.util.Locale;

/**
 * Qué forma de envío se cobra: la que eligió el cliente, si es una de las que el transportista cotiza
 * ahora mismo, y si no la más barata.
 *
 * <p>El código de canal llega desde el navegador, así que <b>no se puede usar tal cual</b>. Bastaría
 * con mandar el de un canal más barato para pagar de menos, o el de uno postal para colarse fuera del
 * régimen con IVA prepagado y romper el DDP. Se comprueba contra la cotización recién hecha y el
 * importe que se cobra sale de ella, nunca de lo que venga en la petición.
 *
 * <p>Un código que no está entre las opciones no es un error del cliente que merezca rechazar la
 * compra —la cotización cambia entre que se pinta el checkout y se pulsa pagar—, así que se cae a la
 * más barata en vez de tumbar el pedido.
 */
public final class ShippingOptionResolver {

    private ShippingOptionResolver() {
    }

    /**
     * La opción a cobrar, o {@code null} si la cotización no ofrece ninguna.
     *
     * <p>Casa por (transportista, código): dos transportistas pueden usar el mismo código de canal para
     * líneas distintas, y casar solo por código devolvía SIEMPRE la primera —la más barata—, así que el
     * comprador elegía una y se le cobraba y enviaba la del otro. Si la petición no trae transportista
     * (el front y el móvil todavía no lo mandan) se conserva el comportamiento anterior, por código.
     *
     * <p>Con transportista, la coincidencia ha de ser exacta: un código que ese transportista no ofrece
     * NO se toma por el de otro, y se cae a la más barata como con cualquier código desconocido.
     */
    public static ShippingOption resolve(ShippingQuote quote, String requestedCode, String requestedCarrier) {
        if (quote == null || quote.options() == null || quote.options().isEmpty()) {
            return null;
        }
        if (requestedCode != null && !requestedCode.isBlank()) {
            String wanted = requestedCode.trim().toUpperCase(Locale.ROOT);
            boolean porTransportista = requestedCarrier != null && !requestedCarrier.isBlank();
            String wantedCarrier = porTransportista ? requestedCarrier.trim().toUpperCase(Locale.ROOT) : null;
            for (ShippingOption option : quote.options()) {
                boolean mismoCodigo = option.code() != null && option.code().toUpperCase(Locale.ROOT).equals(wanted);
                boolean mismoTransportista = !porTransportista || (option.carrier() != null
                        && option.carrier().toUpperCase(Locale.ROOT).equals(wantedCarrier));
                if (mismoCodigo && mismoTransportista) {
                    return option;
                }
            }
        }
        // Las opciones vienen ordenadas de más barata a más cara.
        return quote.options().getFirst();
    }

    /**
     * La cotización sin las opciones que hay que retirar.
     *
     * <p><b>Si no quedaría ninguna, no se retira nada.</b> No es indulgencia: una cotización sin opciones
     * se lee en el resto del checkout como «tarifa de tabla de zonas, sin canal», y se cobraría un porte
     * sin línea por la que despachar. En ese caso la opción se queda y es el cálculo del total quien
     * rechaza el pedido, con el límite que lo impide escrito para el comprador.
     */
    public static ShippingQuote sin(ShippingQuote quote, List<ShippingOption> retiradas) {
        if (quote == null || quote.options() == null || retiradas == null || retiradas.isEmpty()) {
            return quote;
        }
        List<ShippingOption> quedan = quote.options().stream().filter(o -> !retiradas.contains(o)).toList();
        if (quedan.isEmpty() || quedan.size() == quote.options().size()) {
            return quote;
        }
        // La cabecera pasa a ser la de la más barata que queda: era la de una opción que ya no se ofrece.
        ShippingOption primera = quedan.getFirst();
        return new ShippingQuote(quote.supported(), quote.countryCode(), primera.amountUsdCents(), quote.carrier(),
                quote.serviceName(), primera.etaMinDays(), primera.etaMaxDays(), quote.zone(), quedan);
    }

    /**
     * Si el cliente pide una opción COMBINADA (código compuesto) que la cotización de ahora no ofrece, se rechaza en vez
     * de caer a la más barata: la combinada es un plan distinto (dos guías, dos líneas), no un canal más. Pasa si el
     * carrito dejaría un pedido de almacén mixto (decisión del titular) o si la combinada ya no se cotiza.
     *
     * @throws BusinessException {@code SHIPPING_NOT_AVAILABLE}
     */
    public static void exigeLaCombinadaPedida(ShippingQuote quote, String requestedCode) {
        if (requestedCode == null || !requestedCode.contains(ShippingOption.SEPARADOR_MIXTA)) {
            return;
        }
        String pedida = requestedCode.trim();
        boolean ofrecida = quote != null && quote.options() != null
                && quote.options().stream().anyMatch(o -> o.esMixta() && o.code().equalsIgnoreCase(pedida));
        if (!ofrecida) {
            throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE.name(),
                    "Ningún canal de transporte admite este pedido para el destino indicado.");
        }
    }
}
