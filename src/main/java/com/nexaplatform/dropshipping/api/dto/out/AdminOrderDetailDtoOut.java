package com.nexaplatform.dropshipping.api.dto.out;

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
@Builder
public class AdminOrderDetailDtoOut {

    UUID id;
    String orderNumber;
    String status;
    UUID partnerAppId;
    /** Origen: PLATFORM (tienda propia) o INTEGRATION (tienda conectada). */
    String source;
    int subtotalCents;
    int shippingCents;
    int taxCents;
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
}
