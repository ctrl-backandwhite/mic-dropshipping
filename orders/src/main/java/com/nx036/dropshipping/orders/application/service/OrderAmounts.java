package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Lo que cuesta un pedido en una moneda concreta. Es LA cuenta: la del resumen del checkout, la de la
 * ficha del cliente, la del importe que se manda a cobrar y la del panel de administración.
 *
 * <p>Existía cuatro veces, escrita por separado, y tres de esas copias se desviaron a la vez. La
 * certificación las cazó una por una: al cliente se le cobraba el descuento de referido que se le había
 * restado en pantalla; el panel enseñaba 76,68 € donde se habían cobrado 76,66 €; y en yenes la unidad
 * y la línea no cuadraban entre sí. Ninguna era un error de aritmética: era la misma cuenta hecha en
 * cuatro sitios, y cada arreglo tapaba un sitio a la vez.
 *
 * <p>El orden importa y es este:
 * <ol>
 *   <li>cada línea multiplica en DÓLARES (precio unitario canónico × cantidad) y convierte DESPUÉS: se
 *       redondea UNA sola vez, al final de la línea;
 *   <li>envío, impuestos y descuento se convierten por separado;
 *   <li>el total suma los componentes YA redondeados: subtotal − descuento + envío + impuestos.
 * </ol>
 *
 * <p>Desde el 28-dic-2026 el IVA va DENTRO de cada componente donde lo liquidamos nosotros: se pone aquí, en dólares y
 * antes de convertir, y no se suma otra vez en ningún sitio. El pedido guarda los importes sin IVA.
 *
 * <p>El punto 1 decía lo contrario hasta el 14-ago-2026: se convertía el unitario, se redondeaba y se
 * multiplicaba después. Parecía lo más honesto —el cliente lee el precio de la unidad y lo multiplica—
 * pero el redondeo se multiplicaba con él. Un artículo de 0,15 $ con el euro a 0,92 sale a 0,138 €, que
 * en pantalla es 0,14 €; por cien unidades eso son 14,00 €, cuando lo que se compra son 15,00 $ = 13,80 €.
 * Veinte céntimos de más, un 1,45 % sistemático que la pasarela liquidaba de verdad. Multiplicando en
 * dólares y convirtiendo al final se cobra el importe exacto.
 *
 * <p>La contrapartida es que el unitario que se muestra ya NO multiplicado da el total de la línea, así
 * que el importe de línea se publica junto al unitario ({@code 0,14 € /ud · 13,80 €}) y el subtotal es
 * la suma de esos importes de línea: lo que el cliente ve sumado sigue dando el total que paga.
 *
 * <p>Cada conversión redondea a la unidad más pequeña que existe en esa moneda (el yen no tiene
 * céntimos), de lo que ya se encarga {@link CurrencyRateService#usdTo}.
 */
@Service
@RequiredArgsConstructor
public class OrderAmounts {

    private final CurrencyRateService currencyRateService;

    /** Una línea que se cobra: su precio unitario en céntimos de dólar, sin IVA, y las unidades. */
    public record ChargedLine(long unitPriceCents, int quantity) {
    }

    /**
     * Lo que se cobra, en céntimos de dólar y SIN IVA: de aquí salen igual la vista previa del checkout y el pedido.
     *
     * @param subtotalCents  solo se usa si no vienen las líneas
     * @param discountCents  todo el descuento, con el de la compra dentro
     * @param shippingCents  porte más arancel cobrados
     * @param dutyCents      la parte de {@code shippingCents} que es arancel
     * @param taxCents       impuesto que se suma aparte; solo cuenta en los pedidos anteriores al IVA incluido
     */
    public record Charge(List<ChargedLine> lines, int subtotalCents, int discountCents, int purchaseDiscountCents,
            int shippingCents, int dutyCents, int taxCents, SaleTax saleTax) {

        public static Charge of(Order order) {
            List<OrderItem> items = order.getItems() == null ? List.of() : order.getItems();
            int purchase = order.getPurchaseDiscountCents() == null ? 0 : order.getPurchaseDiscountCents();
            return new Charge(
                    items.stream()
                            .flatMap(i -> i.quantityParts().stream()
                                    .map(quantity -> new ChargedLine(i.getUnitPriceCents(), quantity)))
                            .toList(),
                    order.getSubtotalCents(), order.getDiscountCents(), Math.min(purchase, order.getDiscountCents()),
                    order.getShippingCents(), OrderAmounts.chargedDutyCents(order), order.getTaxCents(),
                    order.saleTax());
        }

        /** Lo que se cobra en total, en céntimos de dólar. Es la suma de lo que se enseña, IVA incluido. */
        public int totalCents() {
            long goods = lines.isEmpty()
                    ? saleTax.grossCents(subtotalCents)
                    : lines.stream().mapToLong(l -> saleTax.grossCents(netCents(l))).sum();
            return Math.toIntExact(
                    goods - saleTax.grossCents(discountCents) + saleTax.grossCents(shippingCents) + separateTaxCents());
        }

        /** Cuánto de lo cobrado es IVA: lo que va dentro de los precios o, en los pedidos antiguos, lo sumado aparte. */
        public int chargedTaxCents() {
            return saleTax.included() ? totalCents() - baseCents() : separateTaxCents();
        }

        private int separateTaxCents() {
            return saleTax.included() ? 0 : taxCents;
        }

        private int baseCents() {
            long goods = lines.isEmpty() ? subtotalCents : lines.stream().mapToLong(Charge::netCents).sum();
            return Math.toIntExact(goods - discountCents + shippingCents);
        }

        private static long netCents(ChargedLine line) {
            return Math.multiplyExact(line.unitPriceCents(), Math.max(1, line.quantity()));
        }
    }

    /**
     * Desglose en una moneda, con todos los componentes ya redondeados y con el IVA dentro si le toca. Lo que se ve
     * suma el total.
     *
     * <p>{@code shipping} es SOLO el transporte y {@code customsDuty} SOLO el arancel, aunque en la base vivan sumados:
     * enseñarlos juntos en el pedido y separados al pagar hacía dudar de lo cobrado.
     *
     * @param discount         el descuento entero: cupón o referido más el descuento por la compra
     * @param tax              impuesto que se suma aparte; cero si va dentro de los precios
     * @param purchaseDiscount la parte de {@code discount} que es «descuento por tu compra»
     * @param estimatedTax     lo que se calcula que pagará al recibir; FUERA del total
     */
    public record Breakdown(BigDecimal subtotal, BigDecimal discount, BigDecimal shipping, BigDecimal customsDuty,
            BigDecimal tax, BigDecimal total, String currency, BigDecimal purchaseDiscount, SaleTax saleTax,
            BigDecimal estimatedTax) {
    }

    /**
     * Calcula el desglose del pedido en la moneda dada.
     *
     * <p>Cuando el pedido llega sin sus líneas cargadas —pasa en algunas vistas del panel— el subtotal
     * se toma del propio pedido: es lo mejor disponible, aunque pueda desviarse un céntimo de la suma
     * línea a línea.
     */
    public Breakdown of(Order order, String currency) {
        return of(Charge.of(order), currency);
    }

    /** El mismo desglose para lo que todavía no es un pedido: la vista previa del checkout. */
    public Breakdown of(Charge charge, String currency) {
        SaleTax saleTax = charge.saleTax();
        BigDecimal subtotal = subtotalOf(charge, currency);
        BigDecimal discount = shown(charge.discountCents(), saleTax, currency);
        BigDecimal purchaseDiscount = shown(charge.purchaseDiscountCents(), saleTax, currency);
        BigDecimal shippingWithDuty = shown(charge.shippingCents(), saleTax, currency);
        BigDecimal customsDuty = shown(charge.dutyCents(), saleTax, currency);
        BigDecimal tax = convert(charge.separateTaxCents(), currency);
        BigDecimal total = subtotal.subtract(discount).add(shippingWithDuty).add(tax);
        return new Breakdown(subtotal, discount, shippingWithDuty.subtract(customsDuty), customsDuty, tax, total,
                currency, purchaseDiscount, saleTax, convert(saleTax.estimatedCents(charge.baseCents()), currency));
    }

    /** Un importe suelto tal como lo ve el comprador: con el IVA dentro si le toca, y en su moneda. */
    public BigDecimal shown(long netCents, SaleTax saleTax, String currency) {
        return convert(saleTax.grossCents(netCents), currency);
    }

    /** El arancel que de verdad pagó el comprador: el guardado (v210) o, en pedidos anteriores, el deducido. */
    static int chargedDutyCents(Order order) {
        return OrderDeclaredValue.charged(order.getChargedFreightCents(), order.getChargedDutyCents(),
                order.getShippingCents(), order.getCustomsDutyCents()).dutyCents();
    }

    /** Sólo el total, para quien no necesita el desglose (el importe a cobrar, el listado del panel). */
    public BigDecimal totalOf(Order order, String currency) {
        return of(order, currency).total();
    }

    /** Suma de los importes de línea, cada uno redondeado una sola vez. */
    private BigDecimal subtotalOf(Charge charge, String currency) {
        if (charge.lines().isEmpty()) {
            return shown(charge.subtotalCents(), charge.saleTax(), currency);
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (ChargedLine line : charge.lines()) {
            sum = sum.add(lineSubtotal(line.unitPriceCents(), line.quantity(), charge.saleTax(), currency));
        }
        return round(sum, currency);
    }

    /** El importe de una línea de pedido. Si junta varias, la suma de lo que se cobró por cada una. */
    public BigDecimal lineSubtotal(OrderItem item, SaleTax saleTax, String currency) {
        BigDecimal sum = BigDecimal.ZERO;
        for (int quantity : item.quantityParts()) {
            sum = sum.add(lineSubtotal(item.getUnitPriceCents(), quantity, saleTax, currency));
        }
        return round(sum, currency);
    }

    /**
     * Importe de UNA línea en la moneda pedida: el precio unitario canónico se multiplica en dólares —con
     * precisión completa—, se le pone el IVA si va dentro, y sólo entonces se convierte y se redondea.
     *
     * <p>Es EL sitio donde se decide el redondeo de una línea, y por eso lo llaman todos: el carrito, la
     * vista previa del checkout, la ficha del pedido, la factura y el importe que se manda a cobrar.
     * Redondear el unitario y multiplicar después inflaba el cargo hasta un 1,45 % (ver la nota de la
     * clase); tenerlo escrito una sola vez es lo que impide que un camino se vuelva a desviar del otro.
     *
     * <p>La cantidad se toma como mínimo 1: una línea del carrito con cantidad 0 o negativa es un dato
     * corrupto, y devolver un importe negativo la convertiría en dinero a favor del cliente.
     */
    public BigDecimal lineSubtotal(long unitPriceUsdCents, int quantity, SaleTax saleTax, String currency) {
        return shown(Math.multiplyExact(unitPriceUsdCents, Math.max(1, quantity)), saleTax, currency);
    }

    /**
     * Misma cuenta, para quien tiene el precio unitario en dólares y no en céntimos (el catálogo lo
     * tarifica como {@code BigDecimal}). Se pasa a céntimos con el MISMO redondeo que usa el pedido al
     * congelar la línea, de modo que cotizar y cobrar parten del mismo número.
     */
    public BigDecimal lineSubtotal(BigDecimal unitPriceUsd, int quantity, SaleTax saleTax, String currency) {
        if (unitPriceUsd == null) {
            return null;
        }
        return lineSubtotal(unitPriceUsd.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact(), quantity,
                saleTax, currency);
    }

    /**
     * Un importe en céntimos de dólar, convertido a la moneda pedida y redondeado a su unidad más
     * pequeña. El redondeo se aplica aquí y no se da por hecho: así el desglose cuadra sea cual sea el
     * comportamiento de la conversión, y ningún componente arrastra decimales que la moneda no tiene.
     */
    private BigDecimal convert(long cents, String currency) {
        return round(currencyRateService.usdTo(BigDecimal.valueOf(cents).movePointLeft(2), currency), currency);
    }

    private BigDecimal round(BigDecimal amount, String currency) {
        return amount.setScale(currencyRateService.decimalsOf(currency), RoundingMode.HALF_UP);
    }
}
