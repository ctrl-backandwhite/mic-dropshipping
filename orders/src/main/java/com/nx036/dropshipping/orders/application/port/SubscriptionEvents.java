package com.nx036.dropshipping.orders.application.port;

/**
 * Lo que la pasarela de pago cuenta de un plan de pago periódico.
 */
public interface SubscriptionEvents {

    /** El plan ha cambiado: alta, renovación, impago o cancelación. Las fechas van en segundos y pueden faltar. */
    void changed(String stripeSubscriptionId, String stripeStatus, String eventType, Long currentPeriodEnd,
            Long cancelAt);

    /** No se ha podido cobrar una cuota. */
    void paymentFailed(String stripeSubscriptionId);
}
