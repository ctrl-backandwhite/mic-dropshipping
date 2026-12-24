package com.nx036.dropshipping.storefront.api.controller;

import com.nx036.dropshipping.storefront.api.dto.in.ReportReviewDtoIn;
import com.nx036.dropshipping.storefront.application.service.ReviewReportService;
import com.nx036.dropshipping.storefront.infrastructure.security.ReviewReportRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Denuncia de una reseña por un usuario con sesión (contenido generado por usuarios, política de Google Play). */
@Tag(name = "Storefront", description = "Report a product review")
@RestController
@RequestMapping("/api/catalog/reviews")
@RequiredArgsConstructor
public class ReviewReportController {

    private final ReviewReportService service;
    private final ReviewReportRateLimiter limiter;

    @Operation(summary = "Report a review. Idempotent per user: repeating it is a 204 without duplicating")
    @PostMapping("/{id}/report")
    public ResponseEntity<Void> report(@PathVariable UUID id, @Valid @RequestBody ReportReviewDtoIn body,
            Authentication auth, HttpServletRequest request) {
        limiter.check(request, auth.getName());
        service.report(id, UUID.fromString(auth.getName()), body.getReason(), body.getComment());
        return ResponseEntity.noContent().build();
    }
}
