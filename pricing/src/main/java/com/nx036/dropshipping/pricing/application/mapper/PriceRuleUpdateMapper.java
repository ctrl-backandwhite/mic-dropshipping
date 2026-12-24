package com.nx036.dropshipping.pricing.application.mapper;

import com.nx036.dropshipping.pricing.domain.model.PriceRule;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;

/** Applies a partial update of one {@link PriceRule} onto an existing one, preserving identity/audit. */
@Mapper(componentModel = "spring")
public interface PriceRuleUpdateMapper {

    @Mapping(target = "id", ignore = true)
    // El canal no se gestiona desde el admin: se preserva el de la regla existente (no lo pisa el update).
    @Mapping(target = "channel", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    void updateFromModel(PriceRule source, @MappingTarget PriceRule target);
}
