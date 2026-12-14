package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.service.OpsAlertService;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.infrastructure.security.ReviewReportRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Denuncia de reseñas de extremo a extremo (política de contenido generado por usuarios de Google Play):
 * la denuncia es idempotente por usuario, una reseña oculta no se puede denunciar, el panel pagina en
 * servidor y «ocultar» usa la moderación de siempre y cierra todas las denuncias abiertas de esa reseña.
 */
@DisplayName("Denunciar reseñas · alta idempotente, bandeja de admin y moderación")
class ReviewReportIT extends BaseIntegration {

    @MockitoSpyBean
    private OpsAlertService opsAlert;
    @Autowired
    private ReviewReportRateLimiter limiter;

    private UUID producto;
    private UUID resena;
    private UUID autor;
    private UUID denunciante;
    private UUID admin;
    private String tokenDenunciante;
    private String tokenAdmin;

    @BeforeEach
    void montar() {
        limiter.reset();
        autor = usuario("autor@nx036.test", "Ana");
        denunciante = usuario("den@nx036.test", "Beto");
        admin = usuario("admin@nx036.test", "Root");
        tokenDenunciante = "Bearer " + jwt.userToken(denunciante, "den@nx036.test", "USER");
        tokenAdmin = "Bearer " + jwt.userToken(admin, "admin@nx036.test", "ADMIN");
        producto = UUID.randomUUID();
        String sufijo = producto.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " weight_grams, review_count, created_at, updated_at) VALUES (?, ?, ?, 'TEST', 'Camiseta',"
                        + " 'ACTIVE', 1, 10.0000, 'CNY', 500, 1, now(), now())",
                producto, "camiseta-" + sufijo, "ext-" + sufijo);
        resena = nuevaResena("es", "Texto ofensivo");
    }

    private UUID usuario(String email, String nombre) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, country, display_name, created_at,"
                + " updated_at) VALUES (?, ?, 'USER', true, 'es', 'ES', ?, now(), now())", id, email, nombre);
        return id;
    }

    private UUID nuevaResena(String idioma, String cuerpo) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product_review (id, product_id, user_id, author_name, rating, title, body, language,"
                        + " source, approved, created_at, updated_at) VALUES (?, ?, ?, 'Ana', 1, 'Malo', ?, ?,"
                        + " 'CUSTOMER', true, now(), now())",
                id, producto, autor, cuerpo, idioma);
        return id;
    }

    private WebTestClient.ResponseSpec denuncia(UUID id, String bearer, Map<String, Object> cuerpo) {
        WebTestClient.RequestBodySpec req = client.post().uri("/api/catalog/reviews/" + id + "/report")
                .contentType(MediaType.APPLICATION_JSON);
        return (bearer == null ? req : req.header("Authorization", bearer)).bodyValue(cuerpo).exchange();
    }

    private long denuncias() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM review_report", Long.class);
    }

    @Test
    @DisplayName("sin sesión no se puede denunciar: 401")
    void sinSesion() {
        denuncia(resena, null, Map.of("reason", "SPAM")).expectStatus().isUnauthorized();
        assertThat(denuncias()).isZero();
    }

    @Test
    @DisplayName("denunciar crea una fila OPEN y avisa al equipo UNA vez; repetirla no duplica ni vuelve a avisar")
    void idempotente() {
        denuncia(resena, tokenDenunciante, Map.of("reason", "OFFENSIVE", "comment", "Insulta")).expectStatus()
                .isNoContent();
        denuncia(resena, tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isNoContent();

        assertThat(denuncias()).isEqualTo(1);
        // La repetición no pisa el motivo original: la primera denuncia es la que cuenta.
        assertThat(jdbcTemplate.queryForObject("SELECT reason || '/' || status FROM review_report", String.class))
                .isEqualTo("OFFENSIVE/OPEN");
        verify(opsAlert, times(1)).reviewReported(any(), any(), any(), any());
    }

    @Test
    @DisplayName("si el aviso por correo falla, la denuncia se guarda igualmente")
    void avisoCaidoNoTumbaLaPeticion() {
        doThrow(new IllegalStateException("smtp caído")).when(opsAlert).reviewReported(any(), any(), any(), any());
        denuncia(resena, tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isNoContent();
        assertThat(denuncias()).isEqualTo(1);
    }

    @Test
    @DisplayName("reseña inexistente u oculta: 404; motivo desconocido: 400")
    void noExisteOOculta() {
        denuncia(UUID.randomUUID(), tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isNotFound();
        jdbcTemplate.update("UPDATE product_review SET approved = false WHERE id = ?", resena);
        denuncia(resena, tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isNotFound();
        jdbcTemplate.update("UPDATE product_review SET approved = true WHERE id = ?", resena);
        denuncia(resena, tokenDenunciante, Map.of("reason", "INVENTADO")).expectStatus().isBadRequest();
        assertThat(denuncias()).isZero();
    }

    @Test
    @DisplayName("el comentario pasa de 500 caracteres: 400 y nada guardado")
    void comentarioLargo() {
        denuncia(resena, tokenDenunciante, Map.of("reason", "OTHER", "comment", "x".repeat(501))).expectStatus()
                .isBadRequest();
        assertThat(denuncias()).isZero();
    }

    @Test
    @DisplayName("el límite de ritmo corta con 429 y Retry-After")
    void limiteDeRitmo() {
        UUID[] resenas = new UUID[11];
        for (int i = 0; i < resenas.length; i++) {
            resenas[i] = nuevaResena("es", "t" + i);
        }
        for (int i = 0; i < 10; i++) {
            denuncia(resenas[i], tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isNoContent();
        }
        denuncia(resenas[10], tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isEqualTo(429).expectHeader()
                .exists("Retry-After");
    }

    @Test
    @DisplayName("la bandeja es solo de ADMIN y enseña texto, autor, producto, motivo y nº de denuncias")
    void bandeja() {
        UUID otro = usuario("otro@nx036.test", "Cleo");
        denuncia(resena, tokenDenunciante, Map.of("reason", "OFFENSIVE")).expectStatus().isNoContent();
        denuncia(resena, "Bearer " + jwt.userToken(otro, "otro@nx036.test", "USER"), Map.of("reason", "SPAM"))
                .expectStatus().isNoContent();

        client.get().uri("/api/admin/reviews/reports").header("Authorization", tokenDenunciante).exchange()
                .expectStatus().isForbidden();
        client.get().uri("/api/admin/reviews/reports?status=OPEN&page=0&size=1").header("Authorization", tokenAdmin)
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.totalElements").isEqualTo(2)
                .jsonPath("$.totalPages").isEqualTo(2).jsonPath("$.items.length()").isEqualTo(1)
                .jsonPath("$.items[0].reviewId").isEqualTo(resena.toString()).jsonPath("$.items[0].reviewBody")
                .isEqualTo("Texto ofensivo").jsonPath("$.items[0].authorName").isEqualTo("Ana")
                .jsonPath("$.items[0].productId").isEqualTo(producto.toString()).jsonPath("$.items[0].reportCount")
                .isEqualTo(2).jsonPath("$.items[0].status").isEqualTo("OPEN");
    }

    @Test
    @DisplayName("HIDE_REVIEW oculta la reseña, recalcula el producto y cierra TODAS las denuncias abiertas de ella")
    void ocultar() {
        UUID otro = usuario("otro@nx036.test", "Cleo");
        denuncia(resena, tokenDenunciante, Map.of("reason", "OFFENSIVE")).expectStatus().isNoContent();
        denuncia(resena, "Bearer " + jwt.userToken(otro, "otro@nx036.test", "USER"), Map.of("reason", "SPAM"))
                .expectStatus().isNoContent();
        UUID primera = jdbcTemplate.queryForObject("SELECT id FROM review_report ORDER BY created_at LIMIT 1",
                UUID.class);

        client.post().uri("/api/admin/reviews/reports/" + primera + "/resolve").header("Authorization", tokenAdmin)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("action", "HIDE_REVIEW", "note", "Insulto"))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("ACTIONED");

        assertThat(
                jdbcTemplate.queryForObject("SELECT approved FROM product_review WHERE id = ?", Boolean.class, resena))
                .isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM review_report WHERE status = 'ACTIONED' AND resolved_by IS NOT NULL", Long.class))
                .isEqualTo(2);
        assertThat(
                jdbcTemplate.queryForObject("SELECT review_count FROM product WHERE id = ?", Integer.class, producto))
                .isZero();
        client.get().uri("/api/admin/reviews/reports?status=OPEN").header("Authorization", tokenAdmin).exchange()
                .expectBody().jsonPath("$.totalElements").isEqualTo(0);
    }

    @Test
    @DisplayName("DISMISS cierra solo esa denuncia y deja la reseña visible; resolver dos veces no cambia nada")
    void descartar() {
        denuncia(resena, tokenDenunciante, Map.of("reason", "SPAM")).expectStatus().isNoContent();
        UUID id = jdbcTemplate.queryForObject("SELECT id FROM review_report", UUID.class);

        for (int i = 0; i < 2; i++) {
            client.post().uri("/api/admin/reviews/reports/" + id + "/resolve").header("Authorization", tokenAdmin)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("action", "DISMISS")).exchange()
                    .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("DISMISSED");
        }
        assertThat(
                jdbcTemplate.queryForObject("SELECT approved FROM product_review WHERE id = ?", Boolean.class, resena))
                .isTrue();
        client.post().uri("/api/admin/reviews/reports/" + UUID.randomUUID() + "/resolve")
                .header("Authorization", tokenAdmin).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("action", "DISMISS")).exchange().expectStatus().isNotFound();
    }
}
