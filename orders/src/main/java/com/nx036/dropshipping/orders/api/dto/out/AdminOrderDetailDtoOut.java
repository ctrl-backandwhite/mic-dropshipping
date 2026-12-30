package com.nx036.dropshipping.orders.api.dto.out;

import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Admin order detail. Extends the row contract with line items, the shipping
 * address block, notes and a tracking number. Field names mirror the keys the
 * controller previously placed into its detail {@code Map<String,Object>}.
 */
@Value
@Builder(toBuilder = true)
public class AdminOrderDetailDtoOut {

    UUID id;
    String orderNumber;
    String status;
    /** ¿Hay factura? Mismo criterio que {@code MeOrderDetailDtoOut.invoiceAvailable}: solo si se llegó a cobrar. */
    boolean invoiceAvailable;
    UUID partnerAppId;
    /** Origen: PLATFORM (tienda propia) o INTEGRATION (tienda conectada). */
    String source;
    int subtotalCents;
    int shippingCents;
    /** El IVA cobrado. Con {@link #pricesIncludeTax} el comprador no lo vio como línea aparte. */
    int taxCents;
    /** Nulo en los pedidos anteriores al IVA incluido. */
    Boolean pricesIncludeTax;
    /** Tipo aplicado, en puntos básicos; nulo en los anteriores. */
    Integer taxRateBps;
    int totalCents;
    /** Total ya formateado por el backend en la divisa activa: el mismo importe que se cobró al cliente. */
    String totalFormatted;
    String currency;
    int itemCount;
    Instant placedAt;
    Instant forwardedAt;
    Instant shippedAt;
    Instant deliveredAt;
    Instant cancelledAt;
    String customerEmail;
    String shopName;
    String shopHandle;
    String supplierName;
    List<AdminOrderLineDtoOut> items;
    AdminOrderAddressDtoOut shippingAddress;
    String notes;
    String trackingNumber;
    /**
     * Transportista por el que se COBRÓ el envío ({@code YUNEXPRESS}, {@code FOURPX}), con su canal.
     *
     * <p>No es el de la guía ya emitida, que es lo único que se veía antes: es el que el cliente eligió
     * y pagó, y el que decide a quién se le pide la guía al despachar. Con un solo transportista no
     * hacía falta enseñarlo; con dos, sin esto <b>no hay forma de saber por qué un pedido salió por
     * donde salió</b> — ni de ver que salió por el que no tocaba.
     */
    String shippingCarrier;
    String shippingChannelCode;
    /** Nombre del canal tal como lo nombra el transportista. Es lo que permite reconocerlo en su panel. */
    String shippingChannelName;
    /** Nombre del transportista tal como se le enseña a una persona ({@code YunExpress}, {@code 4PX}). */
    String shippingCarrierName;
    /** Clase de línea del canal cobrado ({@code ROPA}, {@code GENERAL}, {@code CON_BATERIA}, {@code DESCONOCIDA}). */
    LineType shippingLineType;
    /**
     * Si el pedido saldría HOY por su canal, calculado con la misma función que cotiza y emite. Falso es lo
     * que hay que ver: el pedido no tiene canal, o el contrato ya no admite su mercancía.
     */
    boolean canalAdmisible;
    /** Por qué no es admisible; nulo si lo es. */
    InadmissibleChannelReason canalMotivo;
    /** El motivo escrito para una persona; nulo si es admisible. */
    String canalDetalle;
    /** Los envíos, cada uno con el canal por el que realmente salió; si aún no hay guía, los previstos cuando son varios. */
    List<AdminOrderShipmentDtoOut> shipments;
    /** Por qué sale en varios envíos ({@code BATTERY}, {@code WEIGHT}, {@code VALUE}, {@code UNITS}); nulo si va en uno. */
    String splitReason;
}
