package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ShopConnectionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WebhookSubscriptionEntity;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.RevocacionesGuardadas;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
class SecretosEIntentosDeAccesoIT extends BaseIntegration {

    @Autowired
    private EntityManager em;
    @Autowired
    private PlatformTransactionManager tx;
    @Autowired
    private UserRepository users;
    @Autowired
    private com.nexaplatform.dropshipping.application.usecase.UserUseCase userUseCase;
    @Autowired
    private RevocacionesGuardadas revocaciones;

    private UUID userId;

    @BeforeEach
    void alta() {
        String email = "secretos-" + UUID.randomUUID() + "@nx036.test";
        userId = userUseCase
                .register(User.builder().email(email).displayName("Ana").language("es").build(), "Str0ngP@ssword!")
                .getId();
    }

    private <T> T enTransaccion(java.util.function.Supplier<T> trabajo) {
        return new TransactionTemplate(tx).execute(estado -> trabajo.get());
    }

    private String columna(String sql, UUID id) {
        return jdbcTemplate.queryForObject(sql, String.class, id);
    }

    @Test
    @DisplayName("el secreto de entrada de una tienda se guarda cifrado en el jsonb y se lee en claro")
    void secretoDeTienda() {
        UUID id = enTransaccion(() -> {
            ShopConnectionEntity tienda = ShopConnectionEntity.builder().platform("SHOPIFY").shopHandle("mi-tienda")
                    .user(em.getReference(UserEntity.class, userId))
                    .metadata(new HashMap<>(Map.of("inboundSecret", "shhh-en-claro", "otro", "visible"))).build();
            em.persist(tienda);
            return tienda.getId();
        });

        String guardado = columna("SELECT metadata::text FROM user_shop_connection WHERE id = ?", id);
        assertThat(guardado).contains("gcm:").contains("visible").doesNotContain("shhh-en-claro");
        assertThat(enTransaccion(() -> em.find(ShopConnectionEntity.class, id).getMetadata()))
                .containsEntry("inboundSecret", "shhh-en-claro");

        // Una fila de antes, con el secreto en claro, se sigue leyendo.
        jdbcTemplate.update("UPDATE user_shop_connection SET metadata = '{\"inboundSecret\":\"antiguo\"}' WHERE id = ?",
                id);
        assertThat(enTransaccion(() -> em.find(ShopConnectionEntity.class, id).getMetadata()))
                .containsEntry("inboundSecret", "antiguo");
    }

    @Test
    @DisplayName("el secreto de una suscripción de webhook se guarda cifrado")
    void secretoDeSuscripcion() {
        UUID id = enTransaccion(() -> {
            WebhookSubscriptionEntity suscripcion = WebhookSubscriptionEntity.builder().name("w")
                    .targetUrl("https://ejemplo.test/w").secret("whsec_en_claro").build();
            em.persist(suscripcion);
            return suscripcion.getId();
        });

        assertThat(columna("SELECT secret FROM webhook_subscription WHERE id = ?", id)).startsWith("gcm:");
        assertThat(enTransaccion(() -> em.find(WebhookSubscriptionEntity.class, id).getSecret()))
                .isEqualTo("whsec_en_claro");
    }

    @Test
    @DisplayName("el código de baja admite cinco intentos por código y diez al día")
    void intentosDeBaja() {
        for (int i = 0; i < 5; i++) {
            assertThat(enTransaccion(() -> users.reservaIntentoDeBorrado(userId, 5, 10))).isTrue();
        }
        assertThat(enTransaccion(() -> users.reservaIntentoDeBorrado(userId, 5, 10))).isFalse();
        for (int i = 0; i < 5; i++) {
            enTransaccion(() -> {
                users.reiniciaIntentosDeBorrado(userId);
                return users.reservaIntentoDeBorrado(userId, 5, 10);
            });
        }
        assertThat(enTransaccion(() -> {
            users.reiniciaIntentosDeBorrado(userId);
            return users.reservaIntentoDeBorrado(userId, 5, 10);
        })).isFalse();
    }

    @Test
    @DisplayName("una revocación queda escrita y la más reciente gana")
    void revocacion() {
        String sujeto = "sujeto-" + UUID.randomUUID();
        revocaciones.guarda(sujeto, 200);
        revocaciones.guarda(sujeto, 100);

        assertThat(revocaciones.busca(sujeto)).hasValue(200);
        assertThat(revocaciones.busca("nadie")).isEmpty();
    }
}
