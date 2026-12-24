package com.nx036.dropshipping.partners.infrastructure.persistence.repository;

import com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.CustomerSubscriptionEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data JPA adapter backing the {@code CustomerSubscriptionRepository} domain port. */
public interface CustomerSubscriptionJpaRepositoryAdapter extends JpaRepository<CustomerSubscriptionEntity, UUID> {

    List<CustomerSubscriptionEntity> findByUserId(UUID userId);

    Optional<CustomerSubscriptionEntity> findByStripeSubscriptionId(String stripeSubscriptionId);

    /**
     * Página del listado de admin, filtrada por estado EN SERVIDOR. Antes el servicio cargaba la tabla
     * entera con {@code findAll()} y filtraba en memoria; a volumen eso no escala.
     *
     * <p>El filtro replica la normalización que el servicio aplica a la vista de admin: un plan GRATUITO
     * en {@code TRIALING} se presenta y se filtra como {@code ACTIVE} (dato legacy que escapó a la
     * migración DROP-634). Por eso el predicado no es un simple {@code status = :status}:
     * <ul>
     *   <li>pedir {@code ACTIVE} trae los ACTIVE reales <b>y</b> los TRIALING de plan gratuito;</li>
     *   <li>pedir {@code TRIALING} excluye esos gratuitos;</li>
     *   <li>cualquier otro estado filtra directo;</li>
     *   <li>sin estado ({@code null}) no filtra.</li>
     * </ul>
     * «Gratuito» = código de plan {@code FREE} o ambos precios a 0 (igual que {@code normalizeForAdmin}).
     * {@code LEFT JOIN} + {@code COALESCE} para que una suscripción sin plan cuente como gratuita, como
     * hace el mapper (precios a 0). El {@code countQuery} se declara aparte porque el {@code LEFT JOIN}
     * confunde al derivador automático.
     */
    @Query(value = """
            SELECT s FROM CustomerSubscriptionEntity s LEFT JOIN s.plan p
            WHERE :status IS NULL
               OR (:status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.ACTIVE
                    AND (s.status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.ACTIVE
                         OR (s.status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING
                             AND (UPPER(p.code) = 'FREE'
                                  OR (COALESCE(p.priceMonthlyCents, 0) = 0 AND COALESCE(p.priceYearlyCents, 0) = 0)))))
               OR (:status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING
                    AND s.status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING
                    AND NOT (UPPER(p.code) = 'FREE'
                             OR (COALESCE(p.priceMonthlyCents, 0) = 0 AND COALESCE(p.priceYearlyCents, 0) = 0)))
               OR (:status NOT IN (com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.ACTIVE,
                                   com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING)
                    AND s.status = :status)
            """, countQuery = """
            SELECT COUNT(s) FROM CustomerSubscriptionEntity s LEFT JOIN s.plan p
            WHERE :status IS NULL
               OR (:status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.ACTIVE
                    AND (s.status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.ACTIVE
                         OR (s.status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING
                             AND (UPPER(p.code) = 'FREE'
                                  OR (COALESCE(p.priceMonthlyCents, 0) = 0 AND COALESCE(p.priceYearlyCents, 0) = 0)))))
               OR (:status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING
                    AND s.status = com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING
                    AND NOT (UPPER(p.code) = 'FREE'
                             OR (COALESCE(p.priceMonthlyCents, 0) = 0 AND COALESCE(p.priceYearlyCents, 0) = 0)))
               OR (:status NOT IN (com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.ACTIVE,
                                   com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus.TRIALING)
                    AND s.status = :status)
            """)
    Page<CustomerSubscriptionEntity> findAdminPage(@Param("status") SubscriptionStatus status, Pageable pageable);
}
