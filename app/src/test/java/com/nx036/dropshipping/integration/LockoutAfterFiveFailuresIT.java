package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La cuenta se bloquea al QUINTO acceso fallido, no antes (17-dic-2026).
 *
 * <p>Lo que se rompía en producción: cada contraseña mala se contaba DOS veces —el {@code catch} del acceso y
 * {@code LoginAuditListener}, que recibe el evento de fallo que publica Spring— y la cuenta quedaba bloqueada 15 minutos
 * al tercer intento. Solo se ve contra el contexto real: el unitario no publica eventos.
 */
@DisplayName("Acceso · la cuenta se bloquea al quinto fallo, no al tercero")
@Tag("identity")
class LockoutAfterFiveFailuresIT extends BaseIntegration {

    private static final String LOGIN = "/api/auth/login";
    private static final String GOOD_PASSWORD = "Str0ngP@ssword!";

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String email;
    /** Una IP por prueba: el límite por IP del acceso (10 por minuto) no es lo que se mide aquí. */
    private String ip;

    @BeforeEach
    void activeAccount() {
        email = "bloqueo-" + UUID.randomUUID() + "@nx036.test";
        ip = "10.9." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(1, 255);
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, language, country, display_name,"
                        + " created_at, updated_at, google_linked, marketing_opt_out, free_trial_used) VALUES (?, ?, ?, 'USER',"
                        + " true, 'es', 'ES', 'Bloqueo', now(), now(), false, false, false)",
                UUID.randomUUID(), email, passwordEncoder.encode(GOOD_PASSWORD));
    }

    private int signIn(String password) {
        return client.post().uri(LOGIN).contentType(MediaType.APPLICATION_JSON).header("CF-Connecting-IP", ip)
                .bodyValue(Map.of("email", email, "password", password)).exchange().returnResult(String.class)
                .getStatus().value();
    }

    private int recordedFailures() {
        return jdbcTemplate.queryForObject("SELECT failed_login_count FROM users WHERE email = ?", Integer.class,
                email);
    }

    @Test
    @DisplayName("cada contraseña mala cuenta UNA vez")
    void eachFailureCountsOnce() {
        assertThat(signIn("Mala-0001!")).isEqualTo(401);

        assertThat(recordedFailures()).isEqualTo(1);
    }

    @Test
    @DisplayName("con 4 fallos aún se entra con la contraseña buena")
    void withFourFailuresLoginStillWorks() {
        for (int i = 0; i < 4; i++) {
            assertThat(signIn("Mala-000" + i + "!")).isEqualTo(401);
        }

        assertThat(signIn(GOOD_PASSWORD)).isEqualTo(200);
    }

    @Test
    @DisplayName("al quinto fallo la cuenta se bloquea: ni la contraseña buena entra")
    void onFifthFailureItLocks() {
        for (int i = 0; i < 5; i++) {
            assertThat(signIn("Mala-000" + i + "!")).isEqualTo(401);
        }

        assertThat(signIn(GOOD_PASSWORD)).isEqualTo(401);
        assertThat(jdbcTemplate.queryForObject("SELECT locked_until > now() FROM users WHERE email = ?", Boolean.class,
                email)).isTrue();
    }
}
