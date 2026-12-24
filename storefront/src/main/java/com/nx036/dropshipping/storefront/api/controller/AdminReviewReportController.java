package com.nx036.dropshipping.storefront.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.storefront.api.dto.in.ResolveReviewReportDtoIn;
import com.nx036.dropshipping.storefront.application.service.ReviewReportService;
import com.nx036.dropshipping.storefront.application.service.ReviewReportService.ReportView;
import com.nx036.dropshipping.storefront.domain.enums.ReviewReportStatus;
import com.nx036.dropshipping.storefront.domain.enums.StorefrontErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.UUID;

/** Bandeja de denuncias de reseñas (solo ADMIN: la cadena de seguridad lo exige bajo /api/admin/**). */
@Tag(name = "Admin", description = "Review reports moderation")
@RestController
@RequestMapping("/api/admin/reviews/reports")
@RequiredArgsConstructor
public class AdminReviewReportController {

    private final ReviewReportService service;

    @Operation(summary = "Review reports, paginated on the server; status OPEN (default), DISMISSED or ACTIONED")
    @GetMapping
    public ResponseEntity<PageResponse<ReportView>> list(@RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return ResponseEntity.ok(PageResponse.from(service.page(parseStatus(status), page, size)));
    }

    @Operation(summary = "Resolve a report: HIDE_REVIEW hides the review and closes all its open reports; DISMISS closes only this one")
    @PostMapping("/{id}/resolve")
    public ResponseEntity<ReportView> resolve(Authentication auth, @PathVariable UUID id,
            @Valid @RequestBody ResolveReviewReportDtoIn body) {
        return ResponseEntity.ok(service.resolve(id, body.getAction(), body.getNote(), auth.getName()));
    }

    private static ReviewReportStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return ReviewReportStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ArgumentException(StorefrontErrorCode.REVIEW_REPORT_STATUS_INVALID);
        }
    }
}
