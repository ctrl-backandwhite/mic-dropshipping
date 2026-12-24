package com.nx036.dropshipping.partners.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus;
import com.nx036.dropshipping.partners.domain.model.CustomerSubscription;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain repository port for {@link CustomerSubscription} (the Billing aggregate
 * root). Implemented by an infrastructure adapter bridging to Spring Data JPA.
 * Distinct from the legacy Spring Data interface of the same simple name in
 * {@code infrastructure.persistence.repository} (different package), which other
 * out-of-cluster consumers keep using.
 */
public interface CustomerSubscriptionRepository
        extends
            BaseRepository<CustomerSubscription, CustomerSubscription, UUID> {

    /** All subscriptions owned by the given user (storefront listing). */
    List<CustomerSubscription> findByUserId(UUID userId);

    /** Subscription by its Stripe id (para sincronizar desde webhooks). */
    Optional<CustomerSubscription> findByStripeSubscriptionId(String stripeSubscriptionId);

    /**
     * Página del listado de admin filtrada por estado EN SERVIDOR (no carga la tabla entera). El filtro
     * respeta la normalización de la vista de admin: un plan gratuito en {@code TRIALING} cuenta como
     * {@code ACTIVE}. {@code status} nulo no filtra.
     */
    Page<CustomerSubscription> findAdminPage(SubscriptionStatus status, Pageable pageable);
}
