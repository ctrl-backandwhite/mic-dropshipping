package com.nx036.dropshipping.orders.api.dto.out;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.SaleTaxView;
import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Full order detail for the authenticated user. Field names mirror the legacy
 * {@code MeOrderDetailView} record the controller exposed.
 */
@Value
@Builder(toBuilder = true)
public class MeOrderDetailDtoOut {

    UUID id;
    String orderNumber;
    String externalOrderId;
    String status;
    // Método de pago original (CARD/PAYPAL/USDT/WALLET): el front decide a dónde ofrecer el reembolso.
    String paymentMethod;
    /**
     * ¿Se puede cancelar todavía?
     *
     * <p>No se deduce del estado: un pedido en PAGADO deja de poder cancelarse en cuanto se compra el
     * género en 1688, y esa compra vive en su propio tablero sin mover el estado del pedido. El
     * servidor es quien lo sabe, así que lo dice aquí; ofrecer un botón que el backend va a rechazar es
     * peor que no ofrecerlo.
     */
    boolean cancellable;
    /**
     * ¿Existe factura de este pedido? Solo la hay si el pedido se llegó a cobrar: los estados cobrados
     * (PAID, FORWARDED, SHIPPED, DELIVERED) siempre; CANCELLED/REFUNDED únicamente si hubo cobro (la
     * factura sigue existiendo, anulada). Un pedido cancelado sin cobrar no tiene factura. El front NO debe
     * deducirlo del estado.
     */
    boolean invoiceAvailable;
    BigDecimal subtotal;
    BigDecimal shipping;
    // Derecho de aduana, APARTE del porte aunque en la base vivan sumados. El comprador lo ve separado
    // al pagar; enseñarlo dentro del envío en el pedido hacía dudar de lo cobrado, y en régimen DDP es
    // un concepto con nombre propio.
    BigDecimal customsDuty;
    /** Impuesto que se sumó aparte. Cero si va dentro de los precios o se paga al recibir: ver {@link #saleTax}. */
    BigDecimal tax;
    BigDecimal total;
    // Descuento de referido del comprador (0 si no aplica). total ya lo resta.
    /** Descuento de cupón o referido (sin el descuento por la compra). */
    BigDecimal discount;
    /** «Descuento por tu compra»: lo que sobró de la subvención del arancel (v211). Cero si no hay. */
    BigDecimal purchaseDiscount;
    String currency;
    // DROP-637: importes ya FORMATEADOS por el backend en la moneda mostrada (el front solo pinta).
    String subtotalFormatted;
    String shippingFormatted;
    String customsDutyFormatted;
    /** Vacío si no hay impuesto que sumar aparte. */
    String taxFormatted;
    /** Dentro de los precios, al recibir (con su importe estimado, fuera del total) o ninguno. */
    SaleTaxView saleTax;
    String totalFormatted;
    String discountFormatted;
    /** El descuento por la compra formateado; "" si no hay. */
    String purchaseDiscountFormatted;
    MeOrderAddressDtoOut shippingAddress;
    MeOrderAddressDtoOut billingAddress;
    String notes;
    String trackingCarrier;
    String trackingNumber;
    Instant placedAt;
    Instant shippedAt;
    Instant deliveredAt;
    Instant cancelledAt;
    List<MeOrderItemDetailDtoOut> items;
    /**
     * Etapa del tramo proveedor -> almacén, o {@code null} si el pedido no tiene compras vivas (todas
     * canceladas o pedido anterior a las compras). Valores: {@code PENDING}, {@code PURCHASED},
     * {@code TO_WAREHOUSE}, {@code AT_WAREHOUSE}. Es la compra MÁS atrasada del pedido.
     */
    String sourcingStage;
    /** Números de los otros pedidos que viajan en el mismo paquete; vacío si va solo. */
    List<String> travelsWith;
}
