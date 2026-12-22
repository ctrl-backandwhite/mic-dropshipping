package com.nexaplatform.dropshipping.api.dto;

import com.nexaplatform.dropshipping.api.validation.SinMarcado;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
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

    /* ============ Orders ============ */

    public record AddressInput(
            @NotBlank @Pattern(regexp = SinMarcado.REGEXP, message = SinMarcado.CODIGO) String fullName, String phone,
            String email, @NotBlank String line1, String line2, @NotBlank String city, String state, String postalCode,
            @NotBlank String country, @Size(max = 50) String houseNumber) {

        /** Sin número de casa (integraciones anteriores). */
        public AddressInput(String fullName, String phone, String email, String line1, String line2, String city,
                String state, String postalCode, String country) {
            this(fullName, phone, email, line1, line2, city, state, postalCode, country, null);
        }
    }

    public record OrderItemInput(@NotNull UUID productId, UUID variantId,
            @Positive @Max(value = 100_000, message = "Cantidad por línea demasiado alta") int quantity) {
    }

    public record CreateOrderRequest(String externalOrderId, @Valid @NotNull AddressInput shippingAddress,
            @Valid AddressInput billingAddress, @NotEmpty List<@Valid OrderItemInput> items, String notes,
            String couponCode, String shippingOptionCode,
            /** Transportista de la forma de envío elegida; opcional, y sin él se casa solo por código. */
            String shippingCarrier) {

        /** Sin cupón. Los pedidos de socio y los manuales no teclean códigos. */
        public CreateOrderRequest(String externalOrderId, AddressInput shippingAddress, AddressInput billingAddress,
                List<OrderItemInput> items, String notes) {
            this(externalOrderId, shippingAddress, billingAddress, items, notes, null, null, null);
        }

        /** Sin forma de envío elegida: solo el checkout del storefront ofrece elegir. */
        public CreateOrderRequest(String externalOrderId, AddressInput shippingAddress, AddressInput billingAddress,
                List<OrderItemInput> items, String notes, String couponCode) {
            this(externalOrderId, shippingAddress, billingAddress, items, notes, couponCode, null, null);
        }
    }

    public record OrderItemView(UUID productId, UUID variantId, int quantity, BigDecimal unitPrice,
            BigDecimal lineTotal) {
    }

    public record OrderView(UUID id, String orderNumber, String status, BigDecimal subtotal, BigDecimal shipping,
            BigDecimal tax, BigDecimal total, String currency, Instant placedAt, Instant shippedAt,
            List<OrderItemView> items) {
    }
}
