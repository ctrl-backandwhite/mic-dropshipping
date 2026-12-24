package com.nx036.dropshipping.catalog.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.math.BigDecimal;

/**
 * Storefront product price-tier projection. Field names preserve the exact JSON
 * keys previously emitted by the controller's ad-hoc {@code Map<String,Object>}.
 */
@Value
@Builder
public class CatalogPriceTierDtoOut {

    int minQty;
    Integer maxQty;
    BigDecimal unitPrice;
    String currency;
}
