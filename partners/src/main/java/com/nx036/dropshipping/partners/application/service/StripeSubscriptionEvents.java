package com.nx036.dropshipping.partners.application.service;

import com.nx036.dropshipping.orders.application.port.SubscriptionEvents;
import com.nx036.dropshipping.partners.application.usecase.CustomerSubscriptionUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Reparte lo que Stripe cuenta de un plan: el plan local, el nivel del socio y el aviso de impago. */
@Component
@RequiredArgsConstructor
public class StripeSubscriptionEvents implements SubscriptionEvents {

    private final CustomerSubscriptionUseCase subscriptions;
    private final PartnerPlanSyncService partnerPlans;
    private final SubscriptionNotificationService notices;

    /** Primero el plan local y después el nivel del socio, que se calcula a partir de él. */
    @Override
    public void changed(String stripeSubscriptionId, String stripeStatus, String eventType, Long currentPeriodEnd,
            Long cancelAt) {
        subscriptions.syncFromStripe(stripeSubscriptionId, stripeStatus, currentPeriodEnd, cancelAt);
        partnerPlans.onSubscriptionEvent(stripeSubscriptionId, stripeStatus, eventType);
    }

    @Override
    public void paymentFailed(String stripeSubscriptionId) {
        notices.planPaymentFailed(stripeSubscriptionId);
    }
}
