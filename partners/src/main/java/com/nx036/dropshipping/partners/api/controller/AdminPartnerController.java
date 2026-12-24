package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.identity.api.dto.in.AdminOAuthClientCreateDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.AdminOAuthClientCreatedDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.AdminOAuthClientDtoOut;
import com.nx036.dropshipping.identity.domain.model.AdminOAuthClientCreated;
import com.nx036.dropshipping.partners.api.AdminPartnerApi;
import com.nx036.dropshipping.partners.api.dto.out.AdminPartnerAppDtoOut;
import com.nx036.dropshipping.partners.api.dto.out.AdminPartnerWebhookDtoOut;
import com.nx036.dropshipping.partners.api.dto.out.AdminShopConnectionDtoOut;
import com.nx036.dropshipping.partners.api.mapper.AdminPartnerMapper;
import com.nx036.dropshipping.partners.application.service.PartnerWebhookDispatcherService;
import com.nx036.dropshipping.partners.application.usecase.AdminPartnerUseCase;
import com.nx036.dropshipping.partners.domain.enums.PartnerMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Admin Partners controller. Pure implementation of {@link AdminPartnerApi}:
 * no routing/documentation annotations here (they live on the interface), no
 * business logic and no manual mapping — maps domain -> DtoOut via the injected
 * mapper and delegates the aggregation to the use case.
 */
@RestController
@RequestMapping("/api/admin/partners")
@RequiredArgsConstructor
public class AdminPartnerController implements AdminPartnerApi {

    private final AdminPartnerMapper mapper;
    private final AdminPartnerUseCase useCase;
    private final PartnerWebhookDispatcherService partnerWebhooks;

    @Override
    public ResponseEntity<List<AdminOAuthClientDtoOut>> oauthClients() {
        return new ResponseEntity<>(mapper.toOAuthClientDtoOutList(useCase.listOAuthClients()), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<AdminPartnerWebhookDtoOut>> webhooks() {
        return new ResponseEntity<>(mapper.toWebhookDtoOutList(useCase.listWebhooks()), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<AdminPartnerAppDtoOut>> partnerApps() {
        return new ResponseEntity<>(mapper.toPartnerAppDtoOutList(useCase.listPartnerApps()), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<List<AdminShopConnectionDtoOut>> shopConnections() {
        return new ResponseEntity<>(mapper.toShopConnectionDtoOutList(useCase.listShopConnections()), HttpStatus.OK);
    }

    @Override
    public ResponseEntity<AdminOAuthClientCreatedDtoOut> createOAuthClient(AdminOAuthClientCreateDtoIn req,
            Authentication authentication) {
        UUID ownerUserId = UUID.fromString(authentication.getName());
        return new ResponseEntity<>(
                toCreatedDtoOut(useCase.createOAuthClient(req.getName(), req.getScopes(), ownerUserId)),
                HttpStatus.CREATED);
    }

    @Override
    public ResponseEntity<AdminOAuthClientCreatedDtoOut> rotateSecret(String clientId) {
        return ResponseEntity.ok(toCreatedDtoOut(useCase.rotateSecret(clientId)));
    }

    @Override
    public ResponseEntity<Void> deleteOAuthClient(String id) {
        useCase.deleteOAuthClient(id);
        return ResponseEntity.noContent().build();
    }

    /** DROP-663: fire a test webhook to every active partner app so the deliveries panel populates. */
    @PostMapping("/webhooks/test")
    public ResponseEntity<Map<String, Object>> testWebhooks() {
        int queued = partnerWebhooks.dispatchTestToAll();
        return ResponseEntity.ok(Map.of("queued", queued));
    }

    private static AdminOAuthClientCreatedDtoOut toCreatedDtoOut(AdminOAuthClientCreated c) {
        return new AdminOAuthClientCreatedDtoOut(c.getId(), c.getClientId(), c.getClientSecret(), c.getName(),
                PartnerMessage.CLIENT_SECRET_SHOWN_ONCE.of(LocaleHolder.get()));
    }
}
