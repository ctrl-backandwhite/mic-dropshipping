package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.identity.application.service.WebSessionService;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** La sesión web de punta a punta: por HTTP, con la cadena de seguridad real y sobre Postgres. */
@Tag("identity")
class WebSessionIT extends BaseIntegration {

    private static final String SESSION = "__Host-nx_sesion";
    private static final String CSRF = "__Host-nx_csrf";
    private static final String EMAIL = "sesion@test.local";
    private static final String KEY = "Str0ngP@ssword!";

    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private WebSessionService sessions;
    @Autowired
    private JwtRevocationService revocations;

    private UUID user;

    @BeforeEach
    void createsTheAccount() {
        user = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, language, country, display_name,"
                        + " created_at, updated_at, google_linked, marketing_opt_out, free_trial_used) VALUES (?, ?, ?, 'USER',"
                        + " true, 'es', 'ES', 'Sesion', now(), now(), false, false, false)",
                user, EMAIL, passwordEncoder.encode(KEY));
    }

    private EntityExchangeResult<String> logsIn(String httpClient) {
        WebTestClient.RequestBodySpec req = client.post().uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON);
        if (httpClient != null) {
            req.header("X-Client", httpClient);
        }
        return req.bodyValue(Map.of("email", EMAIL, "password", KEY)).exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult();
    }

    private static String cookie(EntityExchangeResult<?> r, String name) {
        ResponseCookie c = r.getResponseCookies().getFirst(name);
        assertThat(c).as(name).isNotNull();
        return c.getValue();
    }

    private int orders(String id) {
        return client.get().uri("/api/me/orders").cookie(SESSION, id).exchange().returnResult(String.class).getStatus()
                .value();
    }

    private void accessExpires() {
        jdbcTemplate.update("update web_session set access_expires_at = now() - interval '1 minute'");
    }

    @Test
    @DisplayName("la web entra sin recibir testigos, navega con la cookie y en la base no queda nada legible")
    void logsInWithoutTokens() {
        EntityExchangeResult<String> access = logsIn("web");
        String id = cookie(access, SESSION);

        assertThat(access.getResponseBody()).contains(EMAIL).doesNotContain("eyJ");
        assertThat(orders(id)).isEqualTo(200);
        Map<String, Object> fila = jdbcTemplate.queryForMap("select * from web_session");
        assertThat(fila.values()).noneMatch(v -> String.valueOf(v).contains(id))
                .noneMatch(v -> String.valueOf(v).contains("eyJ"));
        assertThat(String.valueOf(fila.get("access_token"))).startsWith("gcm:");
    }

    @Test
    @DisplayName("la app y los scripts siguen recibiendo su par de testigos, sin cookies de sesión")
    void theAppDoesNotChange() {
        for (String httpClient : new String[]{null, "mobile"}) {
            EntityExchangeResult<String> access = logsIn(httpClient);
            assertThat(access.getResponseBody()).contains("\"token\":\"eyJ").contains("\"refreshToken\":\"eyJ");
            assertThat(access.getResponseCookies()).doesNotContainKey(SESSION);
        }
        assertThat(jdbcTemplate.queryForObject("select count(*) from web_session", Integer.class)).isZero();
    }

    @Test
    @DisplayName("una escritura con cookie exige el testigo CSRF y salir de nuestra web")
    void csrf() {
        EntityExchangeResult<String> access = logsIn("web");
        String id = cookie(access, SESSION);
        String csrf = cookie(access, CSRF);

        client.post().uri("/api/auth/logout").cookie(SESSION, id).header("Sec-Fetch-Site", "same-origin").exchange()
                .expectStatus().isForbidden();
        client.post().uri("/api/auth/logout").cookie(SESSION, id).header("X-XSRF-TOKEN", csrf)
                .header("Sec-Fetch-Site", "cross-site").exchange().expectStatus().isForbidden();
        assertThat(orders(id)).isEqualTo(200);
    }

    @Test
    @DisplayName("salir cierra este navegador: la cookie copiada ya no vale, y el móvil sigue dentro")
    void logout() {
        String mobileBody = logsIn("mobile").getResponseBody();
        String mobile = mobileBody.split("\"token\":\"")[1].split("\"")[0];
        EntityExchangeResult<String> access = logsIn("web");
        String id = cookie(access, SESSION);

        client.post().uri("/api/auth/logout").cookie(SESSION, id).header("X-XSRF-TOKEN", cookie(access, CSRF))
                .header("Sec-Fetch-Site", "same-origin").exchange().expectStatus().isNoContent();

        assertThat(orders(id)).isEqualTo(401);
        client.get().uri("/api/me/orders").header("Authorization", bearer(mobile)).exchange().expectStatus().isOk();
    }

    /**
     * Lo normal al volver a una pestaña que llevaba horas abierta: todo caduca a la vez. Si cada petición renovara por su
     * cuenta, o la segunda encontrara el refresco gastado, se cerraría la sesión de quien no ha hecho nada.
     */
    @Test
    @DisplayName("veinte peticiones con el acceso caducado renuevan una sola vez y ninguna falla")
    void concurrentRenewal() throws Exception {
        String id = cookie(logsIn("web"), SESSION);
        accessExpires();
        CountDownLatch output = new CountDownLatch(1);
        Set<String> tokens = new HashSet<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(20)) {
            List<Future<Optional<String>>> rounds = IntStream.range(0, 20).mapToObj(i -> threads.submit(() -> {
                output.await();
                return sessions.accessTokenOf(id);
            })).toList();
            output.countDown();
            for (Future<Optional<String>> round : rounds) {
                tokens.add(round.get().orElseThrow());
            }
        }

        assertThat(tokens).hasSize(1);
        assertThat(orders(id)).isEqualTo(200);
    }

    @Test
    @DisplayName("24 horas sin uso o 7 días en total cierran la sesión, y una de 23 horas sigue viva")
    void expirations() {
        String id = cookie(logsIn("web"), SESSION);
        jdbcTemplate.update("update web_session set last_used_at = now() - interval '23 hours'");
        assertThat(orders(id)).isEqualTo(200);
        jdbcTemplate.update("update web_session set last_used_at = now() - interval '25 hours'");
        assertThat(orders(id)).isEqualTo(401);
        jdbcTemplate.update("update web_session set last_used_at = now(), expires_at = now() - interval '1 second'");
        assertThat(orders(id)).isEqualTo(401);
    }

    @Test
    @DisplayName("el uso se anota, así que quien entra a diario no pierde la sesión por inactividad")
    void usageCounts() {
        String id = cookie(logsIn("web"), SESSION);
        jdbcTemplate.update("update web_session set last_used_at = now() - interval '20 hours'");

        orders(id);

        assertThat(jdbcTemplate.queryForObject("select last_used_at > now() - interval '1 minute' from web_session",
                Boolean.class)).isTrue();
    }

    @Test
    @DisplayName("al renovar, el rol sale de la ficha; y una cuenta desactivada no renueva")
    void renewingAsksAgain() {
        String id = cookie(logsIn("web"), SESSION);
        jdbcTemplate.update("update users set role = 'ADMIN' where id = ?", user);
        accessExpires();
        client.get().uri("/api/me").cookie(SESSION, id).exchange().expectBody().jsonPath("$.role").isEqualTo("ADMIN");

        jdbcTemplate.update("update users set active = false where id = ?", user);
        accessExpires();
        assertThat(orders(id)).isEqualTo(401);
    }

    /** Con la marca de revocación puesta, un testigo viejo haría fallar con 401 hasta las rutas públicas. */
    @Test
    @DisplayName("una revocación general cierra la sesión web, y el catálogo público sigue abierto")
    void globalRevocation() {
        String id = cookie(logsIn("web"), SESSION);
        revocations.revokeAllForClient(user.toString());

        client.get().uri("/api/catalog/home/sections").cookie(SESSION, id).exchange().expectStatus().isOk();
        assertThat(orders(id)).isEqualTo(401);
        assertThat(jdbcTemplate.queryForObject("select closed_at is not null from web_session", Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("cerrar el dispositivo desde el perfil cierra su sesión web")
    void closeFromProfile() {
        String id = cookie(logsIn("web"), SESSION);
        UUID device = jdbcTemplate.queryForObject("select device_session_id from web_session", UUID.class);
        String mobile = logsIn("mobile").getResponseBody().split("\"token\":\"")[1].split("\"")[0];

        client.post().uri("/api/me/sessions/" + device + "/revoke").header("Authorization", bearer(mobile)).exchange()
                .expectStatus().isNoContent();

        assertThat(orders(id)).isEqualTo(401);
    }

    @Test
    @DisplayName("cada entrada estrena identificador: uno plantado de antemano no se adopta")
    void sessionIsNotFixated() {
        String planted = "Z".repeat(43);
        EntityExchangeResult<String> access = client.post().uri("/api/auth/login").cookie(SESSION, planted)
                .header("X-Client", "web").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", EMAIL, "password", KEY)).exchange().expectBody(String.class)
                .returnResult();

        assertThat(cookie(access, SESSION)).isNotEqualTo(planted);
        assertThat(orders(planted)).isEqualTo(401);
    }

    @Test
    @DisplayName("la limpieza borra las muertas y deja las vivas")
    void cleanup() {
        logsIn("web");
        String viva = cookie(logsIn("web"), SESSION);
        jdbcTemplate.update("update web_session set closed_at = now() where id_hash = "
                + "(select id_hash from web_session where closed_at is null order by created_at limit 1)");

        sessions.clean();

        assertThat(jdbcTemplate.queryForObject("select count(*) from web_session where closed_at is not null",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("select count(*) from web_session", Integer.class)).isOne();
        assertThat(viva).isNotBlank();
    }
}
