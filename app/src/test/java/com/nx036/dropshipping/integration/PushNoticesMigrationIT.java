package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.PersistenceITBase;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserDeviceEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserDeviceJpaRepositoryAdapter;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.AppReleaseEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.AppReleaseRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Migración v208 contra Postgres real. Qué se rompería: sin el default {@code true} los usuarios existentes
 * quedarían con los push apagados; sin la semilla, {@code GET /api/app/version} respondería 404 en cuanto se
 * despliegue; y una consulta de «desactualizados» mal escrita avisaría a quien ya está al día.
 */
@DisplayName("Migración v208 · avisos push y versión de la app")
@Tag("messaging")
class PushNoticesMigrationIT extends PersistenceITBase {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AppReleaseRepository releases;
    @Autowired
    UserDeviceJpaRepositoryAdapter devices;

    private UUID user(String email) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'x', 'USER', true, 'es', now(), now())", id, email);
        return id;
    }

    @Test
    void theAndroidSeedIsAsTheContractRequires() {
        AppReleaseEntity android = releases.findById("android").orElseThrow();

        assertThat(android.getLatestVersionCode()).isEqualTo(8);
        assertThat(android.getMinVersionCode()).isZero();
        assertThat(android.getStoreUrl()).isEqualTo("https://play.google.com/store/apps/details?id=com.nx036.app");
        assertThat(releases.findById("ios")).isEmpty();
    }

    @Test
    void usersAreCreatedWithBothSwitchesOn() {
        UUID id = user("push-defecto@test");

        assertThat(jdbc.queryForObject("SELECT push_marketing FROM users WHERE id = ?", Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT push_orders FROM users WHERE id = ?", Boolean.class, id)).isTrue();
    }

    /** NOT NULL DEFAULT no protege de un NULL explícito: la entidad usa boolean primitivo por esto. */
    @Test
    void anExplicitNullStillFailsAndTheEntityNeverWritesIt() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (id, email, password_hash, role, active, push_marketing, created_at, updated_at)"
                        + " VALUES (?, 'nulo@test', 'x', 'USER', true, NULL, now(), now())",
                UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
        UserEntity u = UserEntity.builder().email("e@test").build();
        assertThat(u.isPushMarketing()).isTrue();
        assertThat(u.isPushOrders()).isTrue();
    }

    private void dispositivo(UUID owner, String token, String platform, Integer version) {
        jdbc.update(
                "INSERT INTO user_device (id, user_id, push_token, plataforma, creado_el, ultima_senal,"
                        + " app_version_code) VALUES (?, ?, ?, ?, now(), now(), ?)",
                UUID.randomUUID(), owner, token, platform, version);
    }

    @Test
    void outdatedOnesAreThoseWithOlderOrNullVersionOnTHATPlatform() {
        UUID owner = user("dev@test");
        dispositivo(owner, "viejo", "android", 7);
        dispositivo(owner, "sin-version", "android", null);
        dispositivo(owner, "al-dia", "android", 8);
        dispositivo(owner, "mas-nuevo", "android", 9);
        dispositivo(owner, "otra-plataforma", "ios", 1);
        dispositivo(owner, "mayusculas", "Android", 2);

        List<UserDeviceEntity> r = devices.findDesactualizados("android", 8);

        assertThat(r).extracting(UserDeviceEntity::getPushToken).containsExactlyInAnyOrder("viejo", "sin-version",
                "mayusculas");
        assertThat(r.get(0).getUser().getLanguage()).isEqualTo("es");
        assertThat(Instant.now()).isAfter(r.get(0).getCreatedAt());
    }
}
