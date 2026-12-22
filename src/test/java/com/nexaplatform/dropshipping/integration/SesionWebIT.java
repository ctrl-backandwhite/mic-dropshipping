package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.SesionWebService;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.JwtRevocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
class SesionWebIT extends BaseIntegration {

    private static final String SESION = "__Host-nx_sesion";
    private static final String CSRF = "__Host-nx_csrf";
    private static final String CORREO = "sesion@test.local";
    private static final String CLAVE = "Str0ngP@ssword!";

    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private SesionWebService sesiones;
    @Autowired
    private JwtRevocationService revocaciones;

    private UUID usuario;

    @BeforeEach
    void creaLaCuenta() {
        usuario = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, language, country, display_name,"
                        + " created_at, updated_at, google_linked, marketing_opt_out, free_trial_used) VALUES (?, ?, ?, 'USER',"
                        + " true, 'es', 'ES', 'Sesion', now(), now(), false, false, false)",
                usuario, CORREO, passwordEncoder.encode(CLAVE));
    }

    private EntityExchangeResult<String> entra(String cliente) {
        WebTestClient.RequestBodySpec req = client.post().uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON);
        if (cliente != null) {
            req.header("X-Client", cliente);
        }
        return req.bodyValue(Map.of("email", CORREO, "password", CLAVE)).exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult();
    }

    private static String galleta(EntityExchangeResult<?> r, String nombre) {
        ResponseCookie c = r.getResponseCookies().getFirst(nombre);
        assertThat(c).as(nombre).isNotNull();
        return c.getValue();
    }

    private int pedidos(String id) {
        return client.get().uri("/api/me/orders").cookie(SESION, id).exchange().returnResult(String.class).getStatus()
                .value();
    }

    private void caducaElAcceso() {
        jdbcTemplate.update("update web_session set access_expires_at = now() - interval '1 minute'");
    }

    @Test
    @DisplayName("la web entra sin recibir testigos, navega con la cookie y en la base no queda nada legible")
    void entraSinTestigos() {
        EntityExchangeResult<String> acceso = entra("web");
        String id = galleta(acceso, SESION);

        assertThat(acceso.getResponseBody()).contains(CORREO).doesNotContain("eyJ");
        assertThat(pedidos(id)).isEqualTo(200);
        Map<String, Object> fila = jdbcTemplate.queryForMap("select * from web_session");
        assertThat(fila.values()).noneMatch(v -> String.valueOf(v).contains(id))
                .noneMatch(v -> String.valueOf(v).contains("eyJ"));
        assertThat(String.valueOf(fila.get("access_token"))).startsWith("gcm:");
    }

    @Test
    @DisplayName("la app y los scripts siguen recibiendo su par de testigos, sin cookies de sesión")
    void laAppNoCambia() {
        for (String cliente : new String[]{null, "mobile"}) {
            EntityExchangeResult<String> acceso = entra(cliente);
            assertThat(acceso.getResponseBody()).contains("\"token\":\"eyJ").contains("\"refreshToken\":\"eyJ");
            assertThat(acceso.getResponseCookies()).doesNotContainKey(SESION);
        }
        assertThat(jdbcTemplate.queryForObject("select count(*) from web_session", Integer.class)).isZero();
    }

    @Test
    @DisplayName("una escritura con cookie exige el testigo CSRF y salir de nuestra web")
    void csrf() {
        EntityExchangeResult<String> acceso = entra("web");
        String id = galleta(acceso, SESION);
        String csrf = galleta(acceso, CSRF);

        client.post().uri("/api/auth/logout").cookie(SESION, id).header("Sec-Fetch-Site", "same-origin").exchange()
                .expectStatus().isForbidden();
        client.post().uri("/api/auth/logout").cookie(SESION, id).header("X-XSRF-TOKEN", csrf)
                .header("Sec-Fetch-Site", "cross-site").exchange().expectStatus().isForbidden();
        assertThat(pedidos(id)).isEqualTo(200);
    }

    @Test
    @DisplayName("salir cierra este navegador: la cookie copiada ya no vale, y el móvil sigue dentro")
    void salir() {
        String cuerpoDelMovil = entra("mobile").getResponseBody();
        String movil = cuerpoDelMovil.split("\"token\":\"")[1].split("\"")[0];
        EntityExchangeResult<String> acceso = entra("web");
        String id = galleta(acceso, SESION);

        client.post().uri("/api/auth/logout").cookie(SESION, id).header("X-XSRF-TOKEN", galleta(acceso, CSRF))
                .header("Sec-Fetch-Site", "same-origin").exchange().expectStatus().isNoContent();

        assertThat(pedidos(id)).isEqualTo(401);
        client.get().uri("/api/me/orders").header("Authorization", bearer(movil)).exchange().expectStatus().isOk();
    }

    /**
     * Lo normal al volver a una pestaña que llevaba horas abierta: todo caduca a la vez. Si cada petición renovara por su
     * cuenta, o la segunda encontrara el refresco gastado, se cerraría la sesión de quien no ha hecho nada.
     */
    @Test
    @DisplayName("veinte peticiones con el acceso caducado renuevan una sola vez y ninguna falla")
    void renovacionSimultanea() throws Exception {
        String id = galleta(entra("web"), SESION);
        caducaElAcceso();
        CountDownLatch salida = new CountDownLatch(1);
        Set<String> testigos = new HashSet<>();
        try (ExecutorService hilos = Executors.newFixedThreadPool(20)) {
            List<Future<Optional<String>>> vueltas = IntStream.range(0, 20).mapToObj(i -> hilos.submit(() -> {
                salida.await();
                return sesiones.accesoDe(id);
            })).toList();
            salida.countDown();
            for (Future<Optional<String>> vuelta : vueltas) {
                testigos.add(vuelta.get().orElseThrow());
            }
        }

        assertThat(testigos).hasSize(1);
        assertThat(pedidos(id)).isEqualTo(200);
    }

    @Test
    @DisplayName("24 horas sin uso o 7 días en total cierran la sesión, y una de 23 horas sigue viva")
    void caducidades() {
        String id = galleta(entra("web"), SESION);
        jdbcTemplate.update("update web_session set last_used_at = now() - interval '23 hours'");
        assertThat(pedidos(id)).isEqualTo(200);
        jdbcTemplate.update("update web_session set last_used_at = now() - interval '25 hours'");
        assertThat(pedidos(id)).isEqualTo(401);
        jdbcTemplate.update("update web_session set last_used_at = now(), expires_at = now() - interval '1 second'");
        assertThat(pedidos(id)).isEqualTo(401);
    }

    @Test
    @DisplayName("el uso se anota, así que quien entra a diario no pierde la sesión por inactividad")
    void elUsoCuenta() {
        String id = galleta(entra("web"), SESION);
        jdbcTemplate.update("update web_session set last_used_at = now() - interval '20 hours'");

        pedidos(id);

        assertThat(jdbcTemplate.queryForObject("select last_used_at > now() - interval '1 minute' from web_session",
                Boolean.class)).isTrue();
    }

    @Test
    @DisplayName("al renovar, el rol sale de la ficha; y una cuenta desactivada no renueva")
    void alRenovarSeVuelveAPreguntar() {
        String id = galleta(entra("web"), SESION);
        jdbcTemplate.update("update users set role = 'ADMIN' where id = ?", usuario);
        caducaElAcceso();
        client.get().uri("/api/me").cookie(SESION, id).exchange().expectBody().jsonPath("$.role").isEqualTo("ADMIN");

        jdbcTemplate.update("update users set active = false where id = ?", usuario);
        caducaElAcceso();
        assertThat(pedidos(id)).isEqualTo(401);
    }

    /** Con la marca de revocación puesta, un testigo viejo haría fallar con 401 hasta las rutas públicas. */
    @Test
    @DisplayName("una revocación general cierra la sesión web, y el catálogo público sigue abierto")
    void revocacionGeneral() {
        String id = galleta(entra("web"), SESION);
        revocaciones.revokeAllForClient(usuario.toString());

        client.get().uri("/api/catalog/home/sections").cookie(SESION, id).exchange().expectStatus().isOk();
        assertThat(pedidos(id)).isEqualTo(401);
        assertThat(jdbcTemplate.queryForObject("select closed_at is not null from web_session", Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("cerrar el dispositivo desde el perfil cierra su sesión web")
    void cerrarDesdeElPerfil() {
        String id = galleta(entra("web"), SESION);
        UUID dispositivo = jdbcTemplate.queryForObject("select device_session_id from web_session", UUID.class);
        String movil = entra("mobile").getResponseBody().split("\"token\":\"")[1].split("\"")[0];

        client.post().uri("/api/me/sessions/" + dispositivo + "/revoke").header("Authorization", bearer(movil))
                .exchange().expectStatus().isNoContent();

        assertThat(pedidos(id)).isEqualTo(401);
    }

    @Test
    @DisplayName("cada entrada estrena identificador: uno plantado de antemano no se adopta")
    void noSeFijaLaSesion() {
        String plantado = "Z".repeat(43);
        EntityExchangeResult<String> acceso = client.post().uri("/api/auth/login").cookie(SESION, plantado)
                .header("X-Client", "web").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", CORREO, "password", CLAVE)).exchange().expectBody(String.class)
                .returnResult();

        assertThat(galleta(acceso, SESION)).isNotEqualTo(plantado);
        assertThat(pedidos(plantado)).isEqualTo(401);
    }

    @Test
    @DisplayName("la limpieza borra las muertas y deja las vivas")
    void limpieza() {
        entra("web");
        String viva = galleta(entra("web"), SESION);
        jdbcTemplate.update("update web_session set closed_at = now() where id_hash = "
                + "(select id_hash from web_session where closed_at is null order by created_at limit 1)");

        sesiones.limpia();

        assertThat(jdbcTemplate.queryForObject("select count(*) from web_session where closed_at is not null",
                Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("select count(*) from web_session", Integer.class)).isOne();
        assertThat(viva).isNotBlank();
    }
}
