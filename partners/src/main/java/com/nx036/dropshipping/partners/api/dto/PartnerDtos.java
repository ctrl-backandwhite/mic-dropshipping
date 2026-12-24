package com.nx036.dropshipping.partners.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

public final class PartnerDtos {
    private PartnerDtos() {
    }

    /* ============ Shop sync ============ */

    public record ConnectShopRequest(@NotBlank String platform, @NotBlank String shopHandle,
            @NotBlank String accessToken) {
    }

    public record ShopConnectionView(UUID id, String platform, String shopHandle, boolean active, Instant connectedAt) {
    }

    public record SyncProductRequest(@NotNull UUID productId) {
    }

    public record SyncResultView(UUID productId, String remoteProductId, String status, String message) {
    }
}
