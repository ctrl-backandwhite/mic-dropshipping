package com.nx036.dropshipping.storefront.api;

import com.nx036.dropshipping.storefront.api.dto.in.CreateReviewDtoIn;
import com.nx036.dropshipping.storefront.api.dto.out.ReviewItemDtoOut;
import com.nx036.dropshipping.storefront.api.dto.out.ReviewListDtoOut;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/**
 * API contract + OpenAPI documentation for the public product reviews resource.
 * The controller only implements these methods; all routing and Swagger
 * documentation live here (springdoc "API interface" pattern).
 */
@Tag(name = "Storefront", description = "Public product reviews")
public interface ReviewApi {

    @Operation(summary = "List reviews for a product")
    @GetMapping
    ResponseEntity<ReviewListDtoOut> list(@PathVariable UUID productId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size, @RequestParam(required = false) Short minRating);

    @Operation(summary = "Create a review for a product (JSON, no photos)")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ReviewItemDtoOut> create(@PathVariable UUID productId, @Valid @RequestBody CreateReviewDtoIn req,
            Authentication auth);

    @Operation(summary = "Create a review for a product with up to 4 photos (multipart/form-data)", description = "Part `review`: the same JSON as the plain endpoint (Content-Type application/json). Part `images`: repeated, 0 to 4 files (jpg/png/webp/gif, 5 MB each). Atomic: if a photo is rejected no review is created.")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ReviewItemDtoOut> createWithImages(@PathVariable UUID productId,
            @Valid @RequestPart("review") CreateReviewDtoIn review,
            @RequestPart(value = "images", required = false) List<MultipartFile> images, Authentication auth);
}
