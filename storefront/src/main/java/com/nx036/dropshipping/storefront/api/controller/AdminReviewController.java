package com.nx036.dropshipping.storefront.api.controller;

import com.nx036.dropshipping.storefront.api.AdminReviewApi;
import com.nx036.dropshipping.storefront.api.dto.in.ModerateReviewDtoIn;
import com.nx036.dropshipping.storefront.api.dto.out.ReviewItemDtoOut;
import com.nx036.dropshipping.storefront.api.mapper.ReviewDtoMapper;
import com.nx036.dropshipping.storefront.application.usecase.ProductReviewUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Implementación de {@link AdminReviewApi}: sin lógica, delega en el caso de uso. */
@RestController
@RequestMapping("/api/admin/catalog/reviews")
@RequiredArgsConstructor
public class AdminReviewController implements AdminReviewApi {

    private final ReviewDtoMapper mapper;
    private final ProductReviewUseCase useCase;

    @Override
    public ResponseEntity<ReviewItemDtoOut> moderate(UUID reviewId, ModerateReviewDtoIn body) {
        return ResponseEntity.ok(mapper.toItem(useCase.setApproved(reviewId, body.getApproved())));
    }

    @Override
    public ResponseEntity<Void> hideImage(UUID reviewId, UUID imageId) {
        useCase.hideImage(reviewId, imageId);
        return ResponseEntity.noContent().build();
    }
}
