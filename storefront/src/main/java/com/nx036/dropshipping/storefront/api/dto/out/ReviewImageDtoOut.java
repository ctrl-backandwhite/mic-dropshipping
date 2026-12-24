package com.nx036.dropshipping.storefront.api.dto.out;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/** Foto que un comprador adjuntó a su reseña (solo las no ocultas por moderación). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReviewImageDtoOut {

    @Schema(description = "Image id (used by the admin moderation endpoint)")
    private UUID id;

    @Schema(description = "Public absolute URL (WebP, longest side at most 1600 px)")
    private String url;

    @Schema(description = "Width in pixels")
    private int width;

    @Schema(description = "Height in pixels")
    private int height;
}
