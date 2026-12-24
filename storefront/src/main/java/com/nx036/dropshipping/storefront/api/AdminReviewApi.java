package com.nx036.dropshipping.storefront.api;

import com.nx036.dropshipping.storefront.api.dto.in.ModerateReviewDtoIn;
import com.nx036.dropshipping.storefront.api.dto.out.ReviewItemDtoOut;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.UUID;

/** Moderación de reseñas de producto. Solo ADMIN (la cadena de seguridad exige ese rol bajo /api/admin/**). */
@Tag(name = "Admin", description = "Product review moderation")
public interface AdminReviewApi {

    @Operation(summary = "Approve or hide a review; recomputes the product rating and review count")
    @PatchMapping("/{reviewId}")
    ResponseEntity<ReviewItemDtoOut> moderate(@PathVariable UUID reviewId,
            @Valid @RequestBody ModerateReviewDtoIn body);

    @Operation(summary = "Hide one photo of a review (the stored object is NOT deleted)")
    @DeleteMapping("/{reviewId}/images/{imageId}")
    ResponseEntity<Void> hideImage(@PathVariable UUID reviewId, @PathVariable UUID imageId);
}
