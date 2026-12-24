package com.nx036.dropshipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.config.PersistenceITBase;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionStatus;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.CustomerSubscriptionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.SubscriptionPlanEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.CustomerSubscriptionJpaRepositoryAdapter;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.CustomerSubscriptionRepository;
import com.nx036.dropshipping.partners.infrastructure.persistence.repository.SubscriptionPlanJpaRepositoryAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Persistence IT for {@link CustomerSubscriptionRepository}: drives the custom finders against a real
 * Postgres. Builds the NOT NULL FK graph (UserEntity + SubscriptionPlanEntity) before each test, as
 * {@code customer_subscription.user_id} / {@code plan_id} are {@code optional = false}.
 */
@Tag("partners")
class CustomerSubscriptionRepositoryIT extends PersistenceITBase {

    @Autowired
    CustomerSubscriptionRepository subscriptions;

    @Autowired
    UserRepository users;

    @Autowired
    SubscriptionPlanJpaRepositoryAdapter plans;

    @Autowired
    CustomerSubscriptionJpaRepositoryAdapter adminPage;

    private UserEntity userA;
    private UserEntity userB;
    private SubscriptionPlanEntity plan;

    @BeforeEach
    void setUp() {
        userA = users.save(UserEntity.builder().email("a-" + UUID.randomUUID() + "@nx.local").role(UserRole.USER)
                .active(true).googleLinked(false).build());
        userB = users.save(UserEntity.builder().email("b-" + UUID.randomUUID() + "@nx.local").role(UserRole.USER)
                .active(true).googleLinked(false).build());
        plan = plans.save(SubscriptionPlanEntity.builder().code("pro-" + UUID.randomUUID()).name("Pro")
                .priceMonthlyCents(2900).priceYearlyCents(29000).currency("USD").active(true).position(1).build());
    }

    private CustomerSubscriptionEntity sub(UserEntity user, SubscriptionStatus status, String stripeId,
            Instant periodEnd) {
        return CustomerSubscriptionEntity.builder().user(user).plan(plan).status(status).stripeSubscriptionId(stripeId)
                .currentPeriodEnd(periodEnd).build();
    }

    /** Variante que elige plan (para el caso del plan gratuito en la paginación de admin). */
    private CustomerSubscriptionEntity sub(UserEntity user, SubscriptionPlanEntity withPlan, SubscriptionStatus status,
            String stripeId) {
        return CustomerSubscriptionEntity.builder().user(user).plan(withPlan).status(status)
                .stripeSubscriptionId(stripeId).build();
    }

    private SubscriptionPlanEntity freePlan() {
        // code es varchar(40): el sufijo va recortado para no desbordar (gratis por PRECIO 0, no por código FREE).
        return plans.save(SubscriptionPlanEntity.builder()
                .code("starter-" + UUID.randomUUID().toString().substring(0, 8)).name("Starter").priceMonthlyCents(0)
                .priceYearlyCents(0).currency("USD").active(true).position(2).build());
    }

    @Test
    void findByUserId_returnsOnlyOwnerRows() {
        subscriptions.save(sub(userA, SubscriptionStatus.ACTIVE, "sub_a1", Instant.parse("2026-02-01T00:00:00Z")));
        subscriptions.save(sub(userA, SubscriptionStatus.CANCELED, "sub_a2", Instant.parse("2026-01-01T00:00:00Z")));
        subscriptions.save(sub(userB, SubscriptionStatus.ACTIVE, "sub_b1", Instant.parse("2026-03-01T00:00:00Z")));

        List<CustomerSubscriptionEntity> ofA = subscriptions.findByUserId(userA.getId());

        assertThat(ofA).hasSize(2).allMatch(s -> s.getUser().getId().equals(userA.getId()));
    }

    @Test
    void findByStripeSubscriptionId_hitAndMiss() {
        subscriptions
                .save(sub(userA, SubscriptionStatus.ACTIVE, "sub_stripe_xyz", Instant.parse("2026-02-01T00:00:00Z")));

        Optional<CustomerSubscriptionEntity> hit = subscriptions.findByStripeSubscriptionId("sub_stripe_xyz");
        Optional<CustomerSubscriptionEntity> miss = subscriptions.findByStripeSubscriptionId("sub_nope");

        assertThat(hit).isPresent();
        assertThat(hit.get().getUser().getId()).isEqualTo(userA.getId());
        assertThat(miss).isEmpty();
    }

    @Test
    void findActiveByUserId_filtersByStatusAndOrdersByPeriodEndDesc() {
        subscriptions.save(sub(userA, SubscriptionStatus.ACTIVE, "sub_active", Instant.parse("2026-02-01T00:00:00Z")));
        subscriptions.save(sub(userA, SubscriptionStatus.TRIALING, "sub_trial", Instant.parse("2026-05-01T00:00:00Z")));
        subscriptions
                .save(sub(userA, SubscriptionStatus.CANCELED, "sub_canceled", Instant.parse("2026-09-01T00:00:00Z")));
        subscriptions
                .save(sub(userA, SubscriptionStatus.PAST_DUE, "sub_pastdue", Instant.parse("2026-12-01T00:00:00Z")));

        List<CustomerSubscriptionEntity> active = subscriptions.findActiveByUserId(userA.getId());

        // Only ACTIVE + TRIALING, newest currentPeriodEnd first.
        assertThat(active).extracting(CustomerSubscriptionEntity::getStripeSubscriptionId).containsExactly("sub_trial",
                "sub_active");
    }

    @Test
    void findAdminPage_withoutStatus_pagesEverything() {
        subscriptions.save(sub(userA, SubscriptionStatus.ACTIVE, "s1", null));
        subscriptions.save(sub(userA, SubscriptionStatus.CANCELED, "s2", null));
        subscriptions.save(sub(userB, SubscriptionStatus.PAST_DUE, "s3", null));
        subscriptions.flush();

        Page<CustomerSubscriptionEntity> page = adminPage.findAdminPage(null, PageRequest.of(0, 2));

        // La página no carga la tabla entera: pide 2 de 3, y el total refleja las tres.
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getTotalPages()).isEqualTo(2);
        assertThat(page.getContent()).hasSize(2);
    }

    @Test
    void findAdminPage_activeFilter_includesFreeTrialAndExcludesPaidTrial() {
        SubscriptionPlanEntity free = freePlan();
        subscriptions.save(sub(userA, plan, SubscriptionStatus.ACTIVE, "s_active"));
        subscriptions.save(sub(userA, plan, SubscriptionStatus.TRIALING, "s_paid_trial")); // de pago → NO es ACTIVE
        subscriptions.save(sub(userB, free, SubscriptionStatus.TRIALING, "s_free_trial")); // gratis → cuenta ACTIVE
        subscriptions.flush();

        Page<CustomerSubscriptionEntity> page = adminPage.findAdminPage(SubscriptionStatus.ACTIVE,
                PageRequest.of(0, 10));

        assertThat(page.getContent()).extracting(CustomerSubscriptionEntity::getStripeSubscriptionId)
                .containsExactlyInAnyOrder("s_active", "s_free_trial");
    }

    @Test
    void findAdminPage_trialingFilter_excludesTheFreeOne() {
        SubscriptionPlanEntity free = freePlan();
        subscriptions.save(sub(userA, plan, SubscriptionStatus.TRIALING, "s_paid_trial"));
        subscriptions.save(sub(userB, free, SubscriptionStatus.TRIALING, "s_free_trial")); // gratis → ya no es TRIALING
        subscriptions.flush();

        Page<CustomerSubscriptionEntity> page = adminPage.findAdminPage(SubscriptionStatus.TRIALING,
                PageRequest.of(0, 10));

        assertThat(page.getContent()).extracting(CustomerSubscriptionEntity::getStripeSubscriptionId)
                .containsExactly("s_paid_trial");
    }
}
