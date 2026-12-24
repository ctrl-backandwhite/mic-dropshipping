package com.nx036.dropshipping.partners.application.service;

import com.nx036.dropshipping.partners.application.usecase.CustomerSubscriptionUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("Lo que Stripe cuenta de un plan llega a quien lo necesita")
class StripeSubscriptionEventsTest {

    private final CustomerSubscriptionUseCase subscriptions = mock(CustomerSubscriptionUseCase.class);
    private final PartnerPlanSyncService partnerPlans = mock(PartnerPlanSyncService.class);
    private final SubscriptionNotificationService notices = mock(SubscriptionNotificationService.class);
    private final StripeSubscriptionEvents events = new StripeSubscriptionEvents(subscriptions, partnerPlans, notices);

    @Test
    @DisplayName("un cambio de plan actualiza primero el plan local y después el nivel del socio")
    void aChangeUpdatesThePlanBeforeThePartnerTier() {
        events.changed("sub_1", "active", "customer.subscription.updated", 10L, 20L);

        InOrder order = inOrder(subscriptions, partnerPlans);
        order.verify(subscriptions).syncFromStripe("sub_1", "active", 10L, 20L);
        order.verify(partnerPlans).onSubscriptionEvent("sub_1", "active", "customer.subscription.updated");
    }

    @Test
    @DisplayName("un impago avisa al titular del plan")
    void anUnpaidInstalmentNotifiesTheHolder() {
        events.paymentFailed("sub_1");

        verify(notices).planPaymentFailed("sub_1");
    }
}
