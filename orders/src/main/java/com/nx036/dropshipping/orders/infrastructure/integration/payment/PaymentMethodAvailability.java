package com.nx036.dropshipping.orders.infrastructure.integration.payment;

import com.nx036.dropshipping.common.infrastructure.integration.payment.ProdLikeProfile;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethod;
import com.nx036.dropshipping.orders.infrastructure.integration.stripe.StripeService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Qué métodos de pago puede ofrecer el checkout.
 *
 * <p>Regla: en pro/pre un proveedor deshabilitado (o sin credenciales) es {@code false}, porque su
 * pasarela devolvería una respuesta simulada que el backend rechaza. En local/des, donde lo simulado
 * está permitido, devuelve {@code true} aunque esté deshabilitado para poder seguir probando el flujo
 * simulado. El saldo propio siempre está disponible.
 */
@Component
public class PaymentMethodAvailability {

    public record Methods(boolean card, boolean paypal, boolean wallet) {
    }

    private final StripeService stripeService;
    private final List<PaymentGateway> gateways;

    @Value("${spring.profiles.active:}")
    private String activeProfiles;

    public PaymentMethodAvailability(StripeService stripeService, List<PaymentGateway> gateways) {
        this.stripeService = stripeService;
        this.gateways = gateways;
    }

    public Methods current() {
        boolean prodLike = ProdLikeProfile.isActive(activeProfiles);
        return new Methods(!prodLike || stripeService.isEnabled(), !prodLike || paypalAvailable(), true);
    }

    private boolean paypalAvailable() {
        return gateways.stream().filter(g -> g.supports(PaymentMethod.PAYPAL)).anyMatch(PaymentGateway::isAvailable);
    }
}
