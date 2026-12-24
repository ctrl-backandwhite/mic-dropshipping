package com.nx036.dropshipping.orders.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.orders.domain.model.Payment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain repository port for {@link Payment}. Implemented by an infrastructure
 * adapter bridging to Spring Data JPA. Distinct from the legacy Spring Data
 * interface with the same simple name in
 * {@code infrastructure.persistence.repository} (kept for out-of-cluster consumers).
 */
public interface PaymentRepository extends BaseRepository<Payment, Payment, UUID> {

    /** Single payment by id as an {@link Optional} (use-case guards). */
    Optional<Payment> findById(UUID id);

    /**
     * El pago con cerrojo de escritura ({@code SELECT ... FOR UPDATE}) hasta el final de la transacción.
     *
     * <p>Es lo que serializa las confirmaciones concurrentes del mismo pago (webhook de la pasarela y vuelta
     * del comprador): la segunda espera aquí, y al entrar ya ve el estado confirmado por la primera. Debe
     * llamarse dentro de una transacción.
     */
    Optional<Payment> findByIdForUpdate(UUID id);

    /** Idempotent lookup: returns the existing payment for a given idempotency key. */
    Optional<Payment> findByIdempotencyKey(String idempotencyKey);

    /** Resolve a payment from its provider + provider reference (webhook dispatch). */
    Optional<Payment> findByProviderAndProviderRef(String provider, String providerRef);

    /** Payments initiated by a user, newest first. */
    List<Payment> findByUserIdOrderByCreatedAtDesc(UUID userId);

    /** El pago que cobró ese PaymentIntent de Stripe, venga de una sesión de Checkout o de una tarjeta guardada. */
    Optional<Payment> findByStripeIntent(String paymentIntentId);

    /** Payment attempts for an order, newest first. */
    List<Payment> findByOrderIdOrderByCreatedAtDesc(UUID orderId);
}
