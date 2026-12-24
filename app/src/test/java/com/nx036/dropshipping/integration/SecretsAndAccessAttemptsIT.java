package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.StoredRevocations;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.ShopConnectionEntity;
import com.nx036.dropshipping.partners.infrastructure.persistence.entity.WebhookSubscriptionEntity;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Lo que de la v215 solo se puede probar contra Postgres: columnas cifradas, intentos reservados y revocaciones. */
@DisplayName("Secretos cifrados, intentos del código de baja y revocaciones que no se olvidan (Postgres)")
@Tag("identity")
@Tag("partners")
class SecretsAndAccessAttemptsIT extends BaseIntegration {

    @Autowired
    private EntityManager em;
    @Autowired
    private PlatformTransactionManager tx;
    @Autowired
    private UserRepository users;
    @Autowired
    private com.nx036.dropshipping.identity.application.usecase.UserUseCase userUseCase;
    @Autowired
    private StoredRevocations revocations;

    private UUID userId;

    @BeforeEach
    void signUp() {
        String email = "secretos-" + UUID.randomUUID() + "@nx036.test";
        userId = userUseCase
                .register(User.builder().email(email).displayName("Ana").language("es").build(), "Str0ngP@ssword!")
                .getId();
    }

    private <T> T inTransaction(java.util.function.Supplier<T> job) {
        return new TransactionTemplate(tx).execute(status -> job.get());
    }

    private String column(String sql, UUID id) {
        return jdbcTemplate.queryForObject(sql, String.class, id);
    }

    @Test
    @DisplayName("el secreto de entrada de una tienda se guarda cifrado en el jsonb y se lee en claro")
    void shopSecret() {
        UUID id = inTransaction(() -> {
            ShopConnectionEntity store = ShopConnectionEntity.builder().platform("SHOPIFY").shopHandle("mi-tienda")
                    .user(em.getReference(UserEntity.class, userId))
                    .metadata(new HashMap<>(Map.of("inboundSecret", "shhh-en-claro", "otro", "visible"))).build();
            em.persist(store);
            return store.getId();
        });

        String stored = column("SELECT metadata::text FROM user_shop_connection WHERE id = ?", id);
        assertThat(stored).contains("gcm:").contains("visible").doesNotContain("shhh-en-claro");
        assertThat(inTransaction(() -> em.find(ShopConnectionEntity.class, id).getMetadata()))
                .containsEntry("inboundSecret", "shhh-en-claro");

        // Una fila de antes, con el secreto en claro, se sigue leyendo.
        jdbcTemplate.update("UPDATE user_shop_connection SET metadata = '{\"inboundSecret\":\"antiguo\"}' WHERE id = ?",
                id);
        assertThat(inTransaction(() -> em.find(ShopConnectionEntity.class, id).getMetadata()))
                .containsEntry("inboundSecret", "antiguo");
    }

    @Test
    @DisplayName("el secreto de una suscripción de webhook se guarda cifrado")
    void subscriptionSecret() {
        UUID id = inTransaction(() -> {
            WebhookSubscriptionEntity subscription = WebhookSubscriptionEntity.builder().name("w")
                    .targetUrl("https://ejemplo.test/w").secret("whsec_en_claro").build();
            em.persist(subscription);
            return subscription.getId();
        });

        assertThat(column("SELECT secret FROM webhook_subscription WHERE id = ?", id)).startsWith("gcm:");
        assertThat(inTransaction(() -> em.find(WebhookSubscriptionEntity.class, id).getSecret()))
                .isEqualTo("whsec_en_claro");
    }

    @Test
    @DisplayName("el código de baja admite cinco intentos por código y diez al día")
    void unsubscribeAttempts() {
        for (int i = 0; i < 5; i++) {
            assertThat(inTransaction(() -> users.reserveDeletionAttempt(userId, 5, 10))).isTrue();
        }
        assertThat(inTransaction(() -> users.reserveDeletionAttempt(userId, 5, 10))).isFalse();
        for (int i = 0; i < 5; i++) {
            inTransaction(() -> {
                users.resetDeletionAttempts(userId);
                return users.reserveDeletionAttempt(userId, 5, 10);
            });
        }
        assertThat(inTransaction(() -> {
            users.resetDeletionAttempts(userId);
            return users.reserveDeletionAttempt(userId, 5, 10);
        })).isFalse();
    }

    @Test
    @DisplayName("una revocación queda escrita y la más reciente gana")
    void revocation() {
        String subject = "sujeto-" + UUID.randomUUID();
        revocations.store(subject, 200);
        revocations.store(subject, 100);

        assertThat(revocations.lookUp(subject)).hasValue(200);
        assertThat(revocations.lookUp("nadie")).isEmpty();
    }
}
