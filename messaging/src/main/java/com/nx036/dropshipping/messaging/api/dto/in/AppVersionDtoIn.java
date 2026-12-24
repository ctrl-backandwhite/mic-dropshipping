package com.nx036.dropshipping.messaging.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Publicar la versión de la app de una plataforma ({@code PUT /api/admin/app/version}). */
public record AppVersionDtoIn(@Schema(example = "android") @NotBlank String platform,
        @Schema(description = "versionCode de la última versión publicada") @NotNull Integer latestVersionCode,
        @Schema(description = "versionCode mínimo admitido; debe ser <= latestVersionCode") @NotNull Integer minVersionCode,
        @Schema(description = "URL https de la ficha en la tienda") @NotBlank String storeUrl) {
}
