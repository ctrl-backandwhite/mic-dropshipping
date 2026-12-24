package com.nx036.dropshipping.orders.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * A line item inside the authenticated user's order detail. Field names mirror
 * the legacy {@code OrderItemDetailView} record the controller exposed.
 */
@Value
@Builder
public class MeOrderItemDetailDtoOut {

    UUID id;
    UUID productId;
    UUID variantId;
    String productTitle;
    String variantName;
    String imageUrl;
    int quantity;
    BigDecimal unitPrice;
    BigDecimal lineTotal;
    // DROP-637: precios de línea ya formateados por el backend en la moneda mostrada.
    String unitPriceFormatted;
    String lineTotalFormatted;
}
