package com.nx036.dropshipping.catalog.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.util.UUID;

/**
 * Storefront product image projection. Field names preserve the exact JSON
 * keys previously emitted by the controller's ad-hoc {@code Map<String,Object>}.
 */
@Value
@Builder
public class CatalogImageDtoOut {

    UUID id;
    String sourceUrl;
    String cdnUrl;
    int position;
    String role;
}
