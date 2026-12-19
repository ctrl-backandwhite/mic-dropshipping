package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto;
import com.nexaplatform.dropshipping.domain.enums.MotivoCanalNoAdmisible;
import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * ¿Puede este pedido —o este bulto— salir por el canal con el que se cobró?
 *
 * <p><b>Por qué existe.</b> La admisibilidad de un canal se comprobaba UNA vez, al cotizar. Entre ese
 * momento y la emisión de la guía pasan horas o días: el contrato puede haber cambiado, un producto puede
 * haber perdido su partida, y hay pedidos antiguos sin canal ni transportista anotados. Todo eso fallaba
 * a favor de dejar pasar —el pedido caía en el transportista por defecto, con el canal de configuración,
 * sin mirar qué llevaba— y el transportista lo rechazaba en su almacén con el pedido ya cobrado.
 *
 * <p>Esta clase comprueba lo mismo que al cotizar, con LA MISMA función
 * ({@link CarrierEligibilityService#admiteCanal} y {@link CarrierContractService#rechazoPorValor}), justo
 * antes de emitir cada guía. Lo que no se puede comprobar no pasa: sin transportista, sin canal o con un
 * producto que ya no se localiza, el bulto NO sale.
 */
@Service
@RequiredArgsConstructor
public class CanalDelEnvio {

    /**
     * Resultado de comprobar un canal. {@code detalle} es el texto que se le enseña a quien mira el
     * pedido; {@code motivo} es nulo cuando es admisible.
     */
    public record Verificacion(boolean admisible, MotivoCanalNoAdmisible motivo, String detalle) {

        static final Verificacion ADMISIBLE = new Verificacion(true, null, null);

        static Verificacion rechazo(MotivoCanalNoAdmisible motivo, String detalle) {
            return new Verificacion(false, motivo, detalle);
        }
    }

    private final CarrierEligibilityService elegibilidad;
    private final CarrierContractService contrato;
    private final ProductRepository productos;

    /**
     * Comprueba el pedido entero, sin repartirlo en bultos: lo que el panel necesita para avisar de un
     * pedido que no podrá salir. No mira el valor por bulto, que depende del reparto.
     */
    public Verificacion verificaPedido(Order pedido) {
        Verificacion delPedido = delPedido(pedido, null);
        if (!delPedido.admisible()) {
            return delPedido;
        }
        List<ProductEntity> deLaCesta = new ArrayList<>();
        for (OrderItem linea : pedido.getItems()) {
            Optional<ProductEntity> producto = productoDe(linea);
            if (producto.isEmpty()) {
                return sinProducto(pedido);
            }
            deLaCesta.add(producto.get());
        }
        PlanDeEnvio plan = PlanDeEnvio.de(pedido.getShippingGroups());
        if (plan != null) {
            // Pedido dividido: cada clase de mercancía se comprueba contra la línea de SU grupo.
            Verificacion general = mercancia(pedido, plan.canalGeneral(),
                    deLaCesta.stream().filter(p -> !ParcelAggregator.hasBattery(p)).toList(), false);
            return general.admisible()
                    ? mercancia(pedido, plan.canalBateria(),
                            deLaCesta.stream().filter(ParcelAggregator::hasBattery).toList(), true)
                    : general;
        }
        boolean conBateria = deLaCesta.stream().anyMatch(ParcelAggregator::hasBattery);
        return mercancia(pedido, deLaCesta, conBateria);
    }

    /**
     * Comprueba UN bulto, con el contrato de hoy: transportista y canal del pedido, mercancía,
     * batería, partida y tope de valor declarado.
     *
     * @param emisor quien va a emitir la guía ({@code YUNEXPRESS}, {@code FOURPX})
     */
    public Verificacion verifica(Order pedido, String emisor, ParcelSplitter.Bin bulto) {
        return verifica(pedido, emisor, bulto, pedido.getShippingChannelCode());
    }

    /**
     * Igual, comprobando el bulto contra {@code canal}: en un pedido dividido cada bulto viaja por el canal de su
     * clase, no por el del pedido.
     */
    public Verificacion verifica(Order pedido, String emisor, ParcelSplitter.Bin bulto, String canal) {
        Verificacion delPedido = delPedido(pedido, emisor);
        if (!delPedido.admisible()) {
            return delPedido;
        }
        List<ProductEntity> delBulto = new ArrayList<>();
        for (ParcelSplitter.Unit unidad : bulto.units()) {
            Optional<ProductEntity> producto = unidad.lineIndex() >= 0 && unidad.lineIndex() < pedido.getItems().size()
                    ? productoDe(pedido.getItems().get(unidad.lineIndex()))
                    : Optional.empty();
            if (producto.isEmpty()) {
                return sinProducto(pedido);
            }
            delBulto.add(producto.get());
        }
        Verificacion mercancia = mercancia(pedido, canal, delBulto, bulto.spec().withBattery());
        if (!mercancia.admisible()) {
            return mercancia;
        }
        Optional<String> limite = contrato.rechazoPorValor(pedido.getShippingCarrier(), canal,
                pedido.getShippingCountry(), bulto.valueCents());
        return limite.map(l -> Verificacion.rechazo(MotivoCanalNoAdmisible.VALOR_FUERA_DEL_TOPE,
                "El valor declarado del bulto (" + bulto.valueCents() + " céntimos de dólar) queda fuera del límite "
                        + "que " + pedido.getShippingCarrier() + " acepta a " + pedido.getShippingCountry() + ": " + l))
                .orElse(Verificacion.ADMISIBLE);
    }

    /**
     * Lo que se exige antes de emitir nada: el pedido lleva transportista y canal, y el transportista que
     * va a emitir es el que cobró el porte. Va antes de repartir en bultos porque el reparto depende del
     * canal, y de un canal que no existe no se puede deducir ningún límite.
     *
     * @throws FulfillmentFailure permanente, con el motivo {@code CANAL_NO_ADMISIBLE}
     */
    public void exigeCanal(Order pedido, String emisor) {
        Verificacion delPedido = delPedido(pedido, emisor);
        if (!delPedido.admisible()) {
            throw FulfillmentFailure.canalNoAdmisible(pedido.getOrderNumber(), delPedido.detalle());
        }
    }

    /**
     * Exige que el bulto sea admisible por el canal del pedido.
     *
     * <p>El fallo es PERMANENTE: reintentar no hace que un canal admita lo que su contrato prohíbe, y
     * esperar solo retrasa que alguien mire el pedido. Corregido el pedido o el contrato, el botón de
     * relanzar del panel lo vuelve a intentar.
     *
     * @throws FulfillmentFailure permanente, con el motivo {@code CANAL_NO_ADMISIBLE}
     */
    public void exige(Order pedido, String emisor, ParcelSplitter.Bin bulto) {
        exige(pedido, emisor, bulto, pedido.getShippingChannelCode());
    }

    /** Igual, contra el canal de la clase del bulto (pedido dividido). */
    public void exige(Order pedido, String emisor, ParcelSplitter.Bin bulto, String canal) {
        Verificacion resultado = verifica(pedido, emisor, bulto, canal);
        if (!resultado.admisible()) {
            throw FulfillmentFailure.canalNoAdmisible(pedido.getOrderNumber(), resultado.detalle());
        }
    }

    /**
     * El tipo de línea del canal del pedido, o {@link TipoDeLinea#DESCONOCIDA} si el pedido no lo anota. Un pedido
     * dividido por clase es {@link TipoDeLinea#MIXTA}.
     */
    public TipoDeLinea tipoDeLinea(Order pedido) {
        if (PlanDeEnvio.de(pedido.getShippingGroups()) != null) {
            return TipoDeLinea.MIXTA;
        }
        if (estaVacio(pedido.getShippingCarrier()) || estaVacio(pedido.getShippingChannelCode())) {
            return TipoDeLinea.DESCONOCIDA;
        }
        return elegibilidad.tipoDeLinea(pedido.getShippingCarrier(), pedido.getShippingChannelCode());
    }

    private Verificacion delPedido(Order pedido, String emisor) {
        if (estaVacio(pedido.getShippingCarrier())) {
            return Verificacion.rechazo(MotivoCanalNoAdmisible.SIN_TRANSPORTISTA,
                    "El pedido no anota qué transportista lo lleva: no se puede saber a quién pedirle la guía");
        }
        if (estaVacio(pedido.getShippingChannelCode())) {
            return Verificacion.rechazo(MotivoCanalNoAdmisible.SIN_CANAL,
                    "El pedido no anota por qué canal se cobró el envío: no se emite por un canal elegido a ciegas");
        }
        if (!estaVacio(emisor) && !emisor.trim().equalsIgnoreCase(pedido.getShippingCarrier().trim())) {
            return Verificacion.rechazo(MotivoCanalNoAdmisible.TRANSPORTISTA_DISTINTO,
                    "El envío se cobró por " + pedido.getShippingCarrier() + " y lo iba a emitir " + emisor);
        }
        return Verificacion.ADMISIBLE;
    }

    private Verificacion mercancia(Order pedido, List<ProductEntity> deLaCesta, boolean conBateria) {
        return mercancia(pedido, pedido.getShippingChannelCode(), deLaCesta, conBateria);
    }

    private Verificacion mercancia(Order pedido, String canal, List<ProductEntity> deLaCesta, boolean conBateria) {
        if (elegibilidad.admiteCanal(pedido.getShippingCarrier(), canal, deLaCesta, conBateria)) {
            return Verificacion.ADMISIBLE;
        }
        return Verificacion.rechazo(MotivoCanalNoAdmisible.MERCANCIA_NO_ADMITIDA,
                "El canal " + canal + " de " + pedido.getShippingCarrier()
                        + " no admite esta mercancía (partida, batería o canal sin regla en el contrato)");
    }

    private static Verificacion sinProducto(Order pedido) {
        return Verificacion.rechazo(MotivoCanalNoAdmisible.PRODUCTO_NO_LOCALIZABLE,
                "El pedido " + pedido.getOrderNumber() + " tiene una línea cuyo producto ya no está en el catálogo:"
                        + " no se puede comprobar qué lleva el bulto");
    }

    private Optional<ProductEntity> productoDe(OrderItem linea) {
        return linea.getProductId() == null ? Optional.empty() : productos.findById(linea.getProductId());
    }

    private static boolean estaVacio(String texto) {
        return texto == null || texto.isBlank();
    }

    /**
     * La clase de un bulto por lo que lleva: con batería si alguna de sus líneas es de un producto con batería. Nulo si
     * no se puede saber (línea o producto que ya no existen).
     */
    public ClaseDeBulto claseDeLineas(Order pedido, java.util.Collection<java.util.UUID> lineas) {
        boolean conBateria = false;
        for (OrderItem linea : pedido.getItems()) {
            if (linea.getId() == null || !lineas.contains(linea.getId())) {
                continue;
            }
            Optional<ProductEntity> producto = productoDe(linea);
            if (producto.isEmpty()) {
                return null;
            }
            conBateria |= ParcelAggregator.hasBattery(producto.get());
        }
        return RepartoPorClase.claseDe(conBateria);
    }
}
