package com.nx036.dropshipping.partners.api.mapper;

import com.nx036.dropshipping.identity.api.dto.out.AdminOAuthClientDtoOut;
import com.nx036.dropshipping.identity.domain.model.AdminOAuthClient;
import com.nx036.dropshipping.partners.api.dto.out.AdminPartnerAppDtoOut;
import com.nx036.dropshipping.partners.api.dto.out.AdminPartnerWebhookDtoOut;
import com.nx036.dropshipping.partners.api.dto.out.AdminShopConnectionDtoOut;
import com.nx036.dropshipping.partners.domain.model.AdminPartnerApp;
import com.nx036.dropshipping.partners.domain.model.AdminPartnerWebhook;
import com.nx036.dropshipping.partners.domain.model.AdminShopConnection;
import org.mapstruct.Mapper;

import java.util.List;

/**
 * API-layer mapper for the Admin Partners resource: translates the read-projection
 * domain models into their transport DtoOuts. Injected in the controller. DtoOut
 * field names (via @JsonProperty) preserve the exact JSON keys / column labels the
 * frontend already consumes; these are pure reads, so no toDomain direction exists.
 */
@Mapper(componentModel = "spring")
public interface AdminPartnerMapper {

    AdminOAuthClientDtoOut toDtoOut(AdminOAuthClient model);

    List<AdminOAuthClientDtoOut> toOAuthClientDtoOutList(List<AdminOAuthClient> models);

    AdminPartnerWebhookDtoOut toDtoOut(AdminPartnerWebhook model);

    List<AdminPartnerWebhookDtoOut> toWebhookDtoOutList(List<AdminPartnerWebhook> models);

    AdminPartnerAppDtoOut toDtoOut(AdminPartnerApp model);

    List<AdminPartnerAppDtoOut> toPartnerAppDtoOutList(List<AdminPartnerApp> models);

    AdminShopConnectionDtoOut toDtoOut(AdminShopConnection model);

    List<AdminShopConnectionDtoOut> toShopConnectionDtoOutList(List<AdminShopConnection> models);
}
