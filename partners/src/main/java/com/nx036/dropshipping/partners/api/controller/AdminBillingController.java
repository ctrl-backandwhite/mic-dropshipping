package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.common.api.dto.OperationResponseDtoOut;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.partners.api.AdminBillingApi;
import com.nx036.dropshipping.partners.api.dto.in.AdminPlanUpdateDtoIn;
import com.nx036.dropshipping.partners.api.dto.out.AdminPlanDtoOut;
import com.nx036.dropshipping.partners.api.dto.out.AdminSubscriptionDtoOut;
import com.nx036.dropshipping.partners.api.mapper.AdminBillingMapper;
import com.nx036.dropshipping.partners.application.usecase.CustomerSubscriptionUseCase;
import com.nx036.dropshipping.partners.domain.enums.PartnerMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Admin billing controller. Pure implementation of {@link AdminBillingApi}:
 * injects the {@link AdminBillingMapper} + {@link CustomerSubscriptionUseCase};
 * maps domain models to DtoOut (and the update DtoIn to a partial plan model);
 * no business logic, no manual mapping.
 */
@RestController
@RequestMapping("/api/admin/billing")
@RequiredArgsConstructor
public class AdminBillingController implements AdminBillingApi {

    private final AdminBillingMapper mapper;
    private final CustomerSubscriptionUseCase useCase;

    @Override
    public ResponseEntity<PageResponse<AdminSubscriptionDtoOut>> subscriptions(String status, int page, int size) {
        return ResponseEntity
                .ok(PageResponse.map(useCase.pageAdminSubscriptions(status, page, size), mapper::toSubscriptionDto));
    }

    @Override
    public ResponseEntity<List<AdminPlanDtoOut>> plans() {
        return ResponseEntity.ok(mapper.toPlanDtos(useCase.listAdminPlans()));
    }

    @Override
    public ResponseEntity<OperationResponseDtoOut> updatePlan(String code, AdminPlanUpdateDtoIn body) {
        useCase.updatePlan(code, mapper.toPlanChanges(body));
        return ResponseEntity.ok(OperationResponseDtoOut.ok(PartnerMessage.PLAN_UPDATED.of(LocaleHolder.get())));
    }
}
