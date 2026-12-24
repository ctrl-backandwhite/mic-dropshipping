package com.nx036.dropshipping.partners.api.mapper;

import com.nx036.dropshipping.partners.api.dto.out.AffiliateDtoOut;
import com.nx036.dropshipping.partners.domain.model.Affiliate;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

/**
 * API-layer mapper for affiliate accounts: translates the {@link Affiliate}
 * domain model into the transport DTO. Injected in the controller. DtoOut field
 * names preserve the exact JSON keys the frontend already consumes (mirroring the
 * legacy {@code AffiliateView} record).
 */
@Mapper(componentModel = "spring")
public interface AffiliateDtoMapper {

    @Mapping(target = "id", source = "id")
    @Mapping(target = "code", source = "code")
    @Mapping(target = "earningsUsdCents", source = "earningsUsdCents")
    @Mapping(target = "payoutUsdCents", source = "payoutUsdCents")
    @Mapping(target = "referralsCount", source = "referralsCount")
    @Mapping(target = "active", source = "active")
    AffiliateDtoOut toDtoOut(Affiliate model);

    List<AffiliateDtoOut> toDtoOutList(List<Affiliate> models);
}
