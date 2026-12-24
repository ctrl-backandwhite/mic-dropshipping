package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CarrierContractService;
import com.nx036.dropshipping.shipping.application.service.CarrierEligibilityService;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import com.nx036.dropshipping.shipping.application.service.SplitByClass;
import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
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
 * ({@link CarrierEligibilityService#admiteCanal} y {@link CarrierContractService#rejectionByValue}), justo
 * antes de emitir cada guía. Lo que no se puede comprobar no pasa: sin transportista, sin canal o con un
 * producto que ya no se localiza, el bulto NO sale.
 */
@Service
@RequiredArgsConstructor
public class ShipmentChannel {

    /**
     * Resultado de comprobar un canal. {@code detalle} es el texto que se le enseña a quien mira el
     * pedido; {@code motivo} es nulo cuando es admisible.
     */
    public record Verification(boolean admissible, InadmissibleChannelReason reason, String detail) {

        static final Verification ADMISSIBLE = new Verification(true, null, null);

        static Verification rejection(InadmissibleChannelReason reason, String detail) {
            return new Verification(false, reason, detail);
        }
    }

    private final CarrierEligibilityService eligibility;
    private final CarrierContractService contract;
    private final ProductRepository products;

    /**
     * Comprueba el pedido entero, sin repartirlo en bultos: lo que el panel necesita para avisar de un
     * pedido que no podrá salir. No mira el valor por bulto, que depende del reparto.
     */
    public Verification verifyOrder(Order order) {
        Verification ofOrder = fromOrder(order, null);
        if (!ofOrder.admissible()) {
            return ofOrder;
        }
        List<ProductEntity> deLaCesta = new ArrayList<>();
        for (OrderItem linea : order.getItems()) {
            Optional<ProductEntity> product = productOf(linea);
            if (product.isEmpty()) {
                return withoutProduct(order);
            }
            deLaCesta.add(product.get());
        }
        ShippingPlan plan = ShippingPlan.de(order.getShippingGroups());
        if (plan != null) {
            // Pedido dividido: cada clase de mercancía se comprueba contra la línea de SU grupo.
            Verification general = mercancia(order, plan.canalGeneral(),
                    deLaCesta.stream().filter(p -> !ParcelAggregator.hasBattery(p)).toList(), false);
            return general.admissible()
                    ? mercancia(order, plan.canalBateria(),
                            deLaCesta.stream().filter(ParcelAggregator::hasBattery).toList(), true)
                    : general;
        }
        boolean withBattery = deLaCesta.stream().anyMatch(ParcelAggregator::hasBattery);
        return mercancia(order, deLaCesta, withBattery);
    }

    /**
     * Comprueba UN bulto, con el contrato de hoy: transportista y canal del pedido, mercancía,
     * batería, partida y tope de valor declarado.
     *
     * @param emisor quien va a emitir la guía ({@code YUNEXPRESS}, {@code FOURPX})
     */
    public Verification verifica(Order order, String issuer, ParcelSplitter.Bin parcel) {
        return verifica(order, issuer, parcel, order.getShippingChannelCode());
    }

    /**
     * Igual, comprobando el bulto contra {@code canal}: en un pedido dividido cada bulto viaja por el canal de su
     * clase, no por el del pedido.
     */
    public Verification verifica(Order order, String issuer, ParcelSplitter.Bin parcel, String canal) {
        Verification ofOrder = fromOrder(order, issuer);
        if (!ofOrder.admissible()) {
            return ofOrder;
        }
        List<ProductEntity> ofParcel = new ArrayList<>();
        for (ParcelSplitter.Unit unit : parcel.units()) {
            Optional<ProductEntity> product = unit.lineIndex() >= 0 && unit.lineIndex() < order.getItems().size()
                    ? productOf(order.getItems().get(unit.lineIndex()))
                    : Optional.empty();
            if (product.isEmpty()) {
                return withoutProduct(order);
            }
            ofParcel.add(product.get());
        }
        Verification mercancia = mercancia(order, canal, ofParcel, parcel.spec().withBattery());
        if (!mercancia.admissible()) {
            return mercancia;
        }
        Optional<String> limite = contract.rejectionByValue(order.getShippingCarrier(), canal,
                order.getShippingCountry(), parcel.valueCents());
        return limite.map(l -> Verification.rejection(InadmissibleChannelReason.VALOR_FUERA_DEL_TOPE,
                "El valor declarado del bulto (" + parcel.valueCents() + " céntimos de dólar) queda fuera del límite "
                        + "que " + order.getShippingCarrier() + " acepta a " + order.getShippingCountry() + ": " + l))
                .orElse(Verification.ADMISSIBLE);
    }

    /**
     * Lo que se exige antes de emitir nada: el pedido lleva transportista y canal, y el transportista que
     * va a emitir es el que cobró el porte. Va antes de repartir en bultos porque el reparto depende del
     * canal, y de un canal que no existe no se puede deducir ningún límite.
     *
     * @throws FulfillmentFailure permanente, con el motivo {@code CANAL_NO_ADMISIBLE}
     */
    public void exigeCanal(Order order, String issuer) {
        Verification ofOrder = fromOrder(order, issuer);
        if (!ofOrder.admissible()) {
            throw FulfillmentFailure.inadmissibleChannel(order.getOrderNumber(), ofOrder.detail());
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
    public void exige(Order order, String issuer, ParcelSplitter.Bin parcel) {
        exige(order, issuer, parcel, order.getShippingChannelCode());
    }

    /** Igual, contra el canal de la clase del bulto (pedido dividido). */
    public void exige(Order order, String issuer, ParcelSplitter.Bin parcel, String canal) {
        Verification result = verifica(order, issuer, parcel, canal);
        if (!result.admissible()) {
            throw FulfillmentFailure.inadmissibleChannel(order.getOrderNumber(), result.detail());
        }
    }

    /**
     * El tipo de línea del canal del pedido, o {@link LineType#UNKNOWN} si el pedido no lo anota. Un pedido
     * dividido por clase es {@link LineType#MIXTA}.
     */
    public LineType lineType(Order order) {
        if (ShippingPlan.de(order.getShippingGroups()) != null) {
            return LineType.MIXTA;
        }
        if (isBlankValue(order.getShippingCarrier()) || isBlankValue(order.getShippingChannelCode())) {
            return LineType.DESCONOCIDA;
        }
        return eligibility.lineType(order.getShippingCarrier(), order.getShippingChannelCode());
    }

    private Verification fromOrder(Order order, String issuer) {
        if (isBlankValue(order.getShippingCarrier())) {
            return Verification.rejection(InadmissibleChannelReason.SIN_TRANSPORTISTA,
                    "El pedido no anota qué transportista lo lleva: no se puede saber a quién pedirle la guía");
        }
        if (isBlankValue(order.getShippingChannelCode())) {
            return Verification.rejection(InadmissibleChannelReason.SIN_CANAL,
                    "El pedido no anota por qué canal se cobró el envío: no se emite por un canal elegido a ciegas");
        }
        if (!isBlankValue(issuer) && !issuer.trim().equalsIgnoreCase(order.getShippingCarrier().trim())) {
            return Verification.rejection(InadmissibleChannelReason.TRANSPORTISTA_DISTINTO,
                    "El envío se cobró por " + order.getShippingCarrier() + " y lo iba a emitir " + issuer);
        }
        return Verification.ADMISSIBLE;
    }

    private Verification mercancia(Order order, List<ProductEntity> deLaCesta, boolean withBattery) {
        return mercancia(order, order.getShippingChannelCode(), deLaCesta, withBattery);
    }

    private Verification mercancia(Order order, String canal, List<ProductEntity> deLaCesta, boolean withBattery) {
        if (eligibility.admiteCanal(order.getShippingCarrier(), canal, deLaCesta, withBattery)) {
            return Verification.ADMISSIBLE;
        }
        return Verification.rejection(InadmissibleChannelReason.MERCANCIA_NO_ADMITIDA,
                "El canal " + canal + " de " + order.getShippingCarrier()
                        + " no admite esta mercancía (partida, batería o canal sin regla en el contrato)");
    }

    private static Verification withoutProduct(Order order) {
        return Verification.rejection(InadmissibleChannelReason.PRODUCTO_NO_LOCALIZABLE,
                "El pedido " + order.getOrderNumber() + " tiene una línea cuyo producto ya no está en el catálogo:"
                        + " no se puede comprobar qué lleva el bulto");
    }

    private Optional<ProductEntity> productOf(OrderItem linea) {
        return linea.getProductId() == null ? Optional.empty() : products.findById(linea.getProductId());
    }

    private static boolean isBlankValue(String text) {
        return text == null || text.isBlank();
    }

    /**
     * La clase de un bulto por lo que lleva: con batería si alguna de sus líneas es de un producto con batería. Nulo si
     * no se puede saber (línea o producto que ya no existen).
     */
    public ParcelClass classOfLines(Order order, java.util.Collection<java.util.UUID> lineas) {
        boolean withBattery = false;
        for (OrderItem linea : order.getItems()) {
            if (linea.getId() == null || !lineas.contains(linea.getId())) {
                continue;
            }
            Optional<ProductEntity> product = productOf(linea);
            if (product.isEmpty()) {
                return null;
            }
            withBattery |= ParcelAggregator.hasBattery(product.get());
        }
        return SplitByClass.classOf(withBattery);
    }
}
