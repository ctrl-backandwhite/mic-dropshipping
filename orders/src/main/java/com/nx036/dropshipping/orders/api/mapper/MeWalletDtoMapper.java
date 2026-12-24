package com.nx036.dropshipping.orders.api.mapper;

import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.orders.api.dto.out.MeWalletDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.MeWalletRechargeDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.MeWalletTxDtoOut;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethodLabel;
import com.nx036.dropshipping.orders.domain.enums.WalletTxMessage;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.orders.domain.model.Wallet;
import com.nx036.dropshipping.orders.domain.model.WalletTransaction;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

/**
 * API-layer mapper translating the wallet domain models into the transport DtoOut
 * classes for the authenticated user. Injected in the controller. The display
 * conversion fields are read-only enrichment filled by the use case; the recharge
 * provider metadata (clientSecret/approveUrl/crypto*) is projected from the
 * {@link Payment} provider response map.
 */
@Mapper(componentModel = "spring")
public interface MeWalletDtoMapper {

    @Mapping(target = "id", source = "id")
    @Mapping(target = "balanceUsdCents", source = "balanceUsdCents")
    @Mapping(target = "holdUsdCents", source = "holdUsdCents")
    @Mapping(target = "availableUsdCents", source = "availableUsdCents")
    @Mapping(target = "currencyDefault", source = "currencyDefault")
    @Mapping(target = "status", source = "status")
    @Mapping(target = "balanceDisplay", source = "balanceDisplay")
    @Mapping(target = "displayCurrency", source = "displayCurrency")
    @Mapping(target = "displaySymbol", source = "displaySymbol")
    MeWalletDtoOut toWalletDtoOut(Wallet model);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "kind", source = "kind")
    @Mapping(target = "amountUsdCents", source = "amountUsdCents")
    @Mapping(target = "balanceAfterCents", source = "balanceAfterCents")
    @Mapping(target = "status", source = "status")
    @Mapping(target = "description", expression = "java(localizedDescription(model.getDescription()))")
    @Mapping(target = "paymentId", source = "paymentId")
    @Mapping(target = "orderId", source = "orderId")
    @Mapping(target = "createdAt", source = "createdAt")
    MeWalletTxDtoOut toTxDtoOut(WalletTransaction model);

    List<MeWalletTxDtoOut> toTxDtoOutList(List<WalletTransaction> models);

    @Mapping(target = "paymentId", source = "id")
    @Mapping(target = "method", expression = "java(model.getMethod() != null ? model.getMethod().name() : null)")
    @Mapping(target = "status", expression = "java(model.getStatus() != null ? model.getStatus().name() : null)")
    @Mapping(target = "amountUsdCents", source = "amountUsdCents")
    @Mapping(target = "provider", source = "provider")
    @Mapping(target = "providerRef", source = "providerRef")
    @Mapping(target = "clientSecret", expression = "java(meta(model, \"clientSecret\"))")
    @Mapping(target = "approveUrl", expression = "java(meta(model, \"approveUrl\"))")
    @Mapping(target = "cryptoAddress", expression = "java(meta(model, \"cryptoAddress\"))")
    @Mapping(target = "cryptoChain", expression = "java(meta(model, \"cryptoChain\"))")
    @Mapping(target = "qrUrl", expression = "java(meta(model, \"qrUrl\"))")
    @Mapping(target = "expiresAt", source = "cryptoExpiresAt")
    MeWalletRechargeDtoOut toRechargeDtoOut(Payment model);

    /**
     * Localiza la descripción del movimiento del wallet al idioma activo (X-Lang) a partir del texto en
     * inglés guardado. Reconoce los patrones que genera el backend: "Wallet recharge via {METHOD}",
     * "Refund order {ORDER}", "Order {ORDER}" y los cuatro fijos (ingreso manual, comisiones, retención y liberación). Cualquier otro texto se devuelve tal cual (legado).
     */
    default String localizedDescription(String desc) {
        if (desc == null || desc.isBlank()) {
            return desc;
        }
        String lang = LocaleHolder.get();
        if (desc.startsWith("Wallet recharge via ")) {
            String method = desc.substring("Wallet recharge via ".length()).trim();
            return WalletTxMessage.RECHARGE.of(lang).replace("{method}", PaymentMethodLabel.localize(method, lang));
        }
        if (desc.startsWith("Refund order ")) {
            String order = desc.substring("Refund order ".length()).trim();
            return WalletTxMessage.REFUND.of(lang).replace("{order}", order);
        }
        if (desc.startsWith("Order ")) {
            String order = desc.substring("Order ".length()).trim();
            return WalletTxMessage.ORDER_PAYMENT.of(lang).replace("{order}", order);
        }
        return switch (desc) {
            case "Admin manual top-up" -> WalletTxMessage.MANUAL_TOP_UP.of(lang);
            case "Affiliate commission payout" -> WalletTxMessage.AFFILIATE_PAYOUT.of(lang);
            case "Hold for order" -> WalletTxMessage.HOLD.of(lang);
            case "Release hold" -> WalletTxMessage.RELEASE.of(lang);
            default -> desc;
        };
    }

    /** Reads a string value from the payment provider-response metadata map. */
    default String meta(Payment model, String key) {
        if (model == null || model.getProviderResponse() == null) {
            return null;
        }
        Object v = model.getProviderResponse().get(key);
        return v != null ? v.toString() : null;
    }
}
