package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.api.AdminReviewApi;
import com.nexaplatform.dropshipping.api.dto.in.ModerateReviewDtoIn;
import com.nexaplatform.dropshipping.api.dto.out.ReviewItemDtoOut;
import com.nexaplatform.dropshipping.api.mapper.ReviewDtoMapper;
import com.nexaplatform.dropshipping.application.usecase.ProductReviewUseCase;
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
