package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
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
 * <p>El arancel es la excepción (29-dic-2026, decisión del titular): se enseña a su importe oficial, 5 EUR, y su IVA va en
 * el precio de los productos que no lo llevan cubierto. Como va en CADA unidad y el arancel se cobra por partida y bulto,
 * el IVA de los que al final no se cobran vuelve dentro del «descuento por tu compra». El total no cambia.
 *
 * <p>Y ese descuento paga primero el arancel, entero o en parte (29-dic-2026, decisión del titular): no se enseña a la vez un
 * descuento y un arancel por pagar. Es solo cómo se ve; lo guardado y lo declarado no cambian.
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

    /**
     * Una línea que se cobra: su precio unitario en céntimos de dólar, sin IVA, y las unidades.
     *
     * @param uncoveredDutyCents el arancel de cada unidad que su precio no cubre, sin IVA: la línea lleva el IVA de él
     */
    public record ChargedLine(long unitPriceCents, int quantity, int uncoveredDutyCents) {

        /** Con el arancel cubierto, o sin arancel. */
        public ChargedLine(long unitPriceCents, int quantity) {
            this(unitPriceCents, quantity, 0);
        }

        private int units() {
            return Math.max(1, quantity);
        }

        private long netCents() {
            return Math.multiplyExact(unitPriceCents, units());
        }

        private long dutyTaxCents(SaleTax saleTax) {
            return saleTax.taxCents((long) uncoveredDutyCents * units());
        }

        /** Lo que se enseña y se cobra por la línea. */
        private long shownCents(SaleTax saleTax) {
            return saleTax.grossCents(netCents()) + dutyTaxCents(saleTax);
        }
    }

    /** Lo que ve el comprador como subtotal, en céntimos de dólar. Contra eso se mide el mínimo de un cupón. */
    public static int shownGoodsCents(List<ChargedLine> lines, SaleTax saleTax) {
        return Math.toIntExact(lines.stream().mapToLong(l -> l.shownCents(saleTax)).sum());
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
                    items.stream().flatMap(i -> i.quantityParts().stream().map(
                            quantity -> new ChargedLine(i.getUnitPriceCents(), quantity, i.getUncoveredDutyCents())))
                            .toList(),
                    order.getSubtotalCents(), order.getDiscountCents(), Math.min(purchase, order.getDiscountCents()),
                    order.getShippingCents(), OrderAmounts.chargedDutyCents(order), order.getTaxCents(),
                    order.saleTax());
        }

        /** Lo que se cobra en total, en céntimos de dólar. Es la suma de lo que se enseña, IVA incluido. */
        public int totalCents() {
            long goods = lines.isEmpty() ? saleTax.grossCents(subtotalCents) : shownGoodsCents(lines, saleTax);
            return Math.toIntExact(
                    goods - shownDiscountCents() + shownShippingCents() + shownDutyCents() + separateTaxCents());
        }

        /** El «descuento por tu compra» que se enseña: con el IVA de los aranceles que no se han cobrado y ya pagado el arancel. */
        public int shownPurchaseDiscountCents() {
            long discount = purchaseDiscountWithTaxCents();
            return Math.toIntExact(saleTax.included() ? Math.max(0, discount - shownDutyCents()) : discount);
        }

        private long purchaseDiscountWithTaxCents() {
            return saleTax.grossCents(purchaseDiscountCents) + Math.max(0, dutyTaxLeftCents());
        }

        private long shownDiscountCents() {
            return saleTax.grossCents(discountCents) + Math.max(0, dutyTaxLeftCents());
        }

        /** Solo el porte. */
        private long shownShippingCents() {
            return saleTax.grossCents(shippingCents) - saleTax.grossCents(dutyCents);
        }

        /** El arancel sin su IVA, que va en las líneas. Si no lo llevan (pedidos anteriores), se queda aquí. */
        private long shownDutyCents() {
            return dutyCents + Math.max(0, -dutyTaxLeftCents());
        }

        /**
         * El IVA de arancel que llevan las líneas menos el del arancel que se cobra. Un céntimo por línea es redondeo, no una
         * diferencia: sin eso saldría un descuento de 0,01.
         */
        private long dutyTaxLeftCents() {
            long inLines = lines.stream().mapToLong(l -> l.dutyTaxCents(saleTax)).sum();
            long left = inLines - saleTax.taxCents(dutyCents);
            return inLines > 0 && Math.abs(left) <= lines.size() ? 0 : left;
        }

        /** Cuánto de lo cobrado es IVA: lo que va dentro de los precios o, en los pedidos antiguos, lo sumado aparte. */
        public int chargedTaxCents() {
            return saleTax.included() ? totalCents() - baseCents() : separateTaxCents();
        }

        private int separateTaxCents() {
            return saleTax.included() ? 0 : taxCents;
        }

        private int baseCents() {
            long goods = lines.isEmpty() ? subtotalCents : lines.stream().mapToLong(ChargedLine::netCents).sum();
            return Math.toIntExact(goods - discountCents + shippingCents);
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
        BigDecimal discount = convert(charge.shownDiscountCents(), currency);
        BigDecimal purchaseDiscount = convert(charge.purchaseDiscountWithTaxCents(), currency);
        BigDecimal shippingWithDuty = convert(charge.shownShippingCents() + charge.shownDutyCents(), currency);
        BigDecimal customsDuty = convert(charge.shownDutyCents(), currency);
        BigDecimal shipping = shippingWithDuty.subtract(customsDuty);
        BigDecimal tax = convert(charge.separateTaxCents(), currency);
        BigDecimal total = subtotal.subtract(discount).add(shippingWithDuty).add(tax);
        // Se resta ya convertido y a las dos líneas a la vez: el total no se mueve ni un céntimo.
        BigDecimal dutyPaid = saleTax.included() ? purchaseDiscount.min(customsDuty) : BigDecimal.ZERO;
        return new Breakdown(subtotal, discount.subtract(dutyPaid), shipping, customsDuty.subtract(dutyPaid), tax,
                total, currency, purchaseDiscount.subtract(dutyPaid), saleTax,
                convert(saleTax.estimatedCents(charge.baseCents()), currency));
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
            sum = sum.add(lineSubtotal(line, charge.saleTax(), currency));
        }
        return round(sum, currency);
    }

    /** El importe de una línea de pedido. Si junta varias, la suma de lo que se cobró por cada una. */
    public BigDecimal lineSubtotal(OrderItem item, SaleTax saleTax, String currency) {
        BigDecimal sum = BigDecimal.ZERO;
        for (int quantity : item.quantityParts()) {
            sum = sum
                    .add(lineSubtotal(new ChargedLine(item.getUnitPriceCents(), quantity, item.getUncoveredDutyCents()),
                            saleTax, currency));
        }
        return round(sum, currency);
    }

    /** El precio de UNA unidad del pedido tal como lo ve el comprador: el mismo que en la ficha. */
    public BigDecimal unitPrice(OrderItem item, SaleTax saleTax, String currency) {
        return unitPrice(item.getUnitPriceCents(), item.getUncoveredDutyCents(), saleTax, currency);
    }

    public BigDecimal unitPrice(long unitPriceUsdCents, int uncoveredDutyCents, SaleTax saleTax, String currency) {
        return lineSubtotal(new ChargedLine(unitPriceUsdCents, 1, uncoveredDutyCents), saleTax, currency);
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
    public BigDecimal lineSubtotal(ChargedLine line, SaleTax saleTax, String currency) {
        return convert(line.shownCents(saleTax), currency);
    }

    /**
     * Misma cuenta, para quien tiene el precio unitario en dólares y no en céntimos (el catálogo lo
     * tarifica como {@code BigDecimal}). Se pasa a céntimos con el MISMO redondeo que usa el pedido al
     * congelar la línea, de modo que cotizar y cobrar parten del mismo número.
     */
    public BigDecimal lineSubtotal(PricedAmount priced, int quantity, String currency) {
        if (priced.retailUsd() == null) {
            return null;
        }
        long unitCents = priced.retailUsd().setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
        return lineSubtotal(new ChargedLine(unitCents, quantity, priced.uncoveredDutyCents()), priced.saleTax(),
                currency);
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
