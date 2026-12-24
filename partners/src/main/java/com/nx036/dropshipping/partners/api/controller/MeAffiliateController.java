package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.partners.api.dto.AffiliateDtos.*;
import com.nx036.dropshipping.partners.api.mapper.AffiliateViewMapper;
import com.nx036.dropshipping.partners.application.service.AffiliateProgramService;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateCommissionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateConversionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliatePayoutEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateProgramConfigEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.AffiliateReferralCodeEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Customer affiliate area (DROP-649): join the program, manage referral codes/links and see
 * clicks, conversions and commissions.
 */
@RestController
@RequestMapping("/api/me/affiliate")
@RequiredArgsConstructor
public class MeAffiliateController {

    private final AffiliateProgramService service;
    private final AffiliateViewMapper mapper;

    @GetMapping
    public ResponseEntity<AffiliateDashboardView> dashboard(Authentication auth) {
        UUID userId = UUID.fromString(auth.getName());
        return ResponseEntity.ok(buildDashboard(userId));
    }

    @PostMapping("/join")
    public ResponseEntity<AffiliateDashboardView> join(Authentication auth) {
        UUID userId = UUID.fromString(auth.getName());
        service.joinProgram(userId); // records explicit terms acceptance + activates
        return ResponseEntity.ok(buildDashboard(userId));
    }

    /** DROP-651: the affiliate requests a payout of their approved commissions via the given method. */
    @PostMapping("/payout-request")
    public ResponseEntity<Map<String, Object>> requestPayout(Authentication auth,
            @RequestBody(required = false) PayoutRequest req) {
        String method = req != null && req.method() != null ? req.method() : "WALLET";
        AffiliatePayoutEntity p = service.requestPayout(UUID.fromString(auth.getName()), method);
        return ResponseEntity.ok(Map.of("payoutId", p.getId(), "status", p.getStatus(), "method", p.getMethod()));
    }

    /** Task 5: the affiliate's payout profile (IBAN masked). */
    @GetMapping("/payout-profile")
    public ResponseEntity<PayoutProfileView> payoutProfile(Authentication auth) {
        return ResponseEntity.ok(service.getPayoutProfile(UUID.fromString(auth.getName())));
    }

    /** Task 5: updates the affiliate's payout profile (requires the account password). */
    @PutMapping("/payout-profile")
    public ResponseEntity<PayoutProfileView> updatePayoutProfile(Authentication auth,
            @RequestBody PayoutProfileUpdateRequest req) {
        UUID userId = UUID.fromString(auth.getName());
        service.updatePayoutProfile(userId, req);
        return ResponseEntity.ok(service.getPayoutProfile(userId));
    }

    @PostMapping("/codes")
    public ResponseEntity<ReferralCodeView> addCode(Authentication auth, @RequestBody AddCodeRequest req) {
        UUID userId = UUID.fromString(auth.getName());
        AffiliateEntity a = service.getOrCreateForUser(userId);
        return ResponseEntity.ok(mapper.toCodeView(service.addCode(a.getId(), req.label())));
    }

    @PostMapping("/codes/{codeId}/toggle")
    public ResponseEntity<ReferralCodeView> toggle(Authentication auth, @PathVariable UUID codeId,
            @RequestParam boolean active) {
        // El sujeto sale del token, como en el resto de /api/me/affiliate: era el único punto de este
        // controlador que no lo hacía, y sin él cualquiera podía apagar el código de otro.
        UUID userId = UUID.fromString(auth.getName());
        return ResponseEntity.ok(mapper.toCodeView(service.setCodeActive(userId, codeId, active)));
    }

    /** Binds an anonymous referral cookie to this authenticated customer (DROP-645). */
    @PostMapping("/bind")
    public ResponseEntity<Void> bind(Authentication auth, @RequestBody BindRequest req) {
        UUID userId = UUID.fromString(auth.getName());
        service.bindVisitorToUser(req.visitorToken(), userId);
        return ResponseEntity.noContent().build();
    }

    private AffiliateDashboardView buildDashboard(UUID userId) {
        AffiliateEntity a = service.getOrCreateForUser(userId);
        List<AffiliateReferralCodeEntity> codes = service.listCodes(a.getId());
        List<AffiliateConversionEntity> convs = service.conversionsForAffiliate(a.getId());
        List<AffiliateCommissionEntity> comms = service.commissionsForAffiliate(a.getId());
        Map<UUID, AffiliateConversionEntity> convById = mapper.indexByConversionId(convs);
        AffiliateProgramConfigEntity config = service.config();
        BigDecimal pct = a.getCommissionPercentOverride() != null
                ? a.getCommissionPercentOverride()
                : config.getDefaultPercent();
        AffiliateStats stats = mapper.stats(codes, convs, comms, config.getCurrency());
        boolean joined = a.getAcceptedTermsAt() != null;
        boolean payoutRequested = service.payoutsForAffiliate(a.getId()).stream()
                .anyMatch(p -> "REQUESTED".equals(p.getStatus()));
        boolean canRequestPayout = !payoutRequested && stats.approvedCents() >= config.getMinPayoutCents();
        return new AffiliateDashboardView(a.getId(), a.getStatus(), pct, joined, canRequestPayout,
                config.getMinPayoutCents(), payoutRequested, codes.stream().map(mapper::toCodeView).toList(), stats,
                comms.stream().limit(20).map(c -> mapper.toCommissionView(c, convById, config.getReturnPeriodDays()))
                        .toList());
    }
}
