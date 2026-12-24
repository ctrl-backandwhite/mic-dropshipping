package com.nx036.dropshipping.pricing.domain.model;

import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.pricing.domain.enums.MarginType;
import com.nx036.dropshipping.pricing.domain.enums.PriceRuleScope;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Pure domain model for a pricing rule. Use cases operate on this model;
 * mappers translate to/from DtoIn/DtoOut (api) and the JPA entity (infra).
 */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PriceRule {

    private UUID id;
    private PriceRuleScope scope;
    private UUID scopeId;
    private MarginType marginType;
    private BigDecimal marginValue;
    private BigDecimal minCostUsd;
    private BigDecimal maxCostUsd;
    private boolean active;
    private int position;
    private String description;
    /** Canal al que aplica (STOREFRONT por defecto; INTEGRATION para apps API). */
    private PriceRuleChannel channel;
    /** País de destino (ISO-2) al que aplica; null = cualquier país. */
    private String countryCode;
    private Instant createdAt;
    private Instant updatedAt;
    private String createdBy;
    private String updatedBy;
}
