package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.storefront.infrastructure.security.ReviewReportRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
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
@Tag("storefront")
@Tag("messaging")
class ReviewReportIT extends BaseIntegration {

    @MockitoSpyBean
    private OpsAlertService opsAlert;
    @Autowired
    private ReviewReportRateLimiter limiter;

    private UUID product;
    private UUID review;
    private UUID author;
    private UUID reporter;
    private UUID admin;
    private String reporterToken;
    private String tokenAdmin;

    @BeforeEach
    void setUp() {
        limiter.reset();
        author = user("autor@nx036.test", "Ana");
        reporter = user("den@nx036.test", "Beto");
        admin = user("admin@nx036.test", "Root");
        reporterToken = "Bearer " + jwt.userToken(reporter, "den@nx036.test", "USER");
        tokenAdmin = "Bearer " + jwt.userToken(admin, "admin@nx036.test", "ADMIN");
        product = UUID.randomUUID();
        String suffix = product.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " weight_grams, review_count, created_at, updated_at) VALUES (?, ?, ?, 'TEST', 'Camiseta',"
                        + " 'ACTIVE', 1, 10.0000, 'CNY', 500, 1, now(), now())",
                product, "camiseta-" + suffix, "ext-" + suffix);
        review = newReview("es", "Texto ofensivo");
    }

    private UUID user(String email, String name) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, country, display_name, created_at,"
                + " updated_at) VALUES (?, ?, 'USER', true, 'es', 'ES', ?, now(), now())", id, email, name);
        return id;
    }

    private UUID newReview(String language, String body) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product_review (id, product_id, user_id, author_name, rating, title, body, language,"
                        + " source, approved, created_at, updated_at) VALUES (?, ?, ?, 'Ana', 1, 'Malo', ?, ?,"
                        + " 'CUSTOMER', true, now(), now())",
                id, product, author, body, language);
        return id;
    }

    private WebTestClient.ResponseSpec report(UUID id, String bearer, Map<String, Object> body) {
        WebTestClient.RequestBodySpec req = client.post().uri("/api/catalog/reviews/" + id + "/report")
                .contentType(MediaType.APPLICATION_JSON);
        return (bearer == null ? req : req.header("Authorization", bearer)).bodyValue(body).exchange();
    }

    private long reports() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM review_report", Long.class);
    }

    @Test
    @DisplayName("sin sesión no se puede denunciar: 401")
    void withoutSession() {
        report(review, null, Map.of("reason", "SPAM")).expectStatus().isUnauthorized();
        assertThat(reports()).isZero();
    }

    @Test
    @DisplayName("denunciar crea una fila OPEN y avisa al equipo UNA vez; repetirla no duplica ni vuelve a avisar")
    void idempotent() {
        report(review, reporterToken, Map.of("reason", "OFFENSIVE", "comment", "Insulta")).expectStatus().isNoContent();
        report(review, reporterToken, Map.of("reason", "SPAM")).expectStatus().isNoContent();

        assertThat(reports()).isEqualTo(1);
        // La repetición no pisa el motivo original: la primera denuncia es la que cuenta.
        assertThat(jdbcTemplate.queryForObject("SELECT reason || '/' || status FROM review_report", String.class))
                .isEqualTo("OFFENSIVE/OPEN");
        verify(opsAlert, times(1)).reviewReported(any(), any(), any(), any());
    }

    @Test
    @DisplayName("si el aviso por correo falla, la denuncia se guarda igualmente")
    void failedNoticeDoesNotBringDownTheRequest() {
        doThrow(new IllegalStateException("smtp caído")).when(opsAlert).reviewReported(any(), any(), any(), any());
        report(review, reporterToken, Map.of("reason", "SPAM")).expectStatus().isNoContent();
        assertThat(reports()).isEqualTo(1);
    }

    @Test
    @DisplayName("reseña inexistente u oculta: 404; motivo desconocido: 400")
    void nonexistentOrHidden() {
        report(UUID.randomUUID(), reporterToken, Map.of("reason", "SPAM")).expectStatus().isNotFound();
        jdbcTemplate.update("UPDATE product_review SET approved = false WHERE id = ?", review);
        report(review, reporterToken, Map.of("reason", "SPAM")).expectStatus().isNotFound();
        jdbcTemplate.update("UPDATE product_review SET approved = true WHERE id = ?", review);
        report(review, reporterToken, Map.of("reason", "INVENTADO")).expectStatus().isBadRequest();
        assertThat(reports()).isZero();
    }

    @Test
    @DisplayName("el comentario pasa de 500 caracteres: 400 y nada guardado")
    void longComment() {
        report(review, reporterToken, Map.of("reason", "OTHER", "comment", "x".repeat(501))).expectStatus()
                .isBadRequest();
        assertThat(reports()).isZero();
    }

    @Test
    @DisplayName("el límite de ritmo corta con 429 y Retry-After")
    void throttleLimit() {
        UUID[] reviews = new UUID[11];
        for (int i = 0; i < reviews.length; i++) {
            reviews[i] = newReview("es", "t" + i);
        }
        for (int i = 0; i < 10; i++) {
            report(reviews[i], reporterToken, Map.of("reason", "SPAM")).expectStatus().isNoContent();
        }
        report(reviews[10], reporterToken, Map.of("reason", "SPAM")).expectStatus().isEqualTo(429).expectHeader()
                .exists("Retry-After");
    }

    @Test
    @DisplayName("la bandeja es solo de ADMIN y enseña texto, autor, producto, motivo y nº de denuncias")
    void inbox() {
        UUID other = user("otro@nx036.test", "Cleo");
        report(review, reporterToken, Map.of("reason", "OFFENSIVE")).expectStatus().isNoContent();
        report(review, "Bearer " + jwt.userToken(other, "otro@nx036.test", "USER"), Map.of("reason", "SPAM"))
                .expectStatus().isNoContent();

        client.get().uri("/api/admin/reviews/reports").header("Authorization", reporterToken).exchange().expectStatus()
                .isForbidden();
        client.get().uri("/api/admin/reviews/reports?status=OPEN&page=0&size=1").header("Authorization", tokenAdmin)
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.totalElements").isEqualTo(2)
                .jsonPath("$.totalPages").isEqualTo(2).jsonPath("$.items.length()").isEqualTo(1)
                .jsonPath("$.items[0].reviewId").isEqualTo(review.toString()).jsonPath("$.items[0].reviewBody")
                .isEqualTo("Texto ofensivo").jsonPath("$.items[0].authorName").isEqualTo("Ana")
                .jsonPath("$.items[0].productId").isEqualTo(product.toString()).jsonPath("$.items[0].reportCount")
                .isEqualTo(2).jsonPath("$.items[0].status").isEqualTo("OPEN");
    }

    @Test
    @DisplayName("HIDE_REVIEW oculta la reseña, recalcula el producto y cierra TODAS las denuncias abiertas de ella")
    void hide() {
        UUID other = user("otro@nx036.test", "Cleo");
        report(review, reporterToken, Map.of("reason", "OFFENSIVE")).expectStatus().isNoContent();
        report(review, "Bearer " + jwt.userToken(other, "otro@nx036.test", "USER"), Map.of("reason", "SPAM"))
                .expectStatus().isNoContent();
        UUID first = jdbcTemplate.queryForObject("SELECT id FROM review_report ORDER BY created_at LIMIT 1",
                UUID.class);

        client.post().uri("/api/admin/reviews/reports/" + first + "/resolve").header("Authorization", tokenAdmin)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("action", "HIDE_REVIEW", "note", "Insulto"))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("ACTIONED");

        assertThat(
                jdbcTemplate.queryForObject("SELECT approved FROM product_review WHERE id = ?", Boolean.class, review))
                .isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM review_report WHERE status = 'ACTIONED' AND resolved_by IS NOT NULL", Long.class))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT review_count FROM product WHERE id = ?", Integer.class, product))
                .isZero();
        client.get().uri("/api/admin/reviews/reports?status=OPEN").header("Authorization", tokenAdmin).exchange()
                .expectBody().jsonPath("$.totalElements").isEqualTo(0);
    }

    @Test
    @DisplayName("DISMISS cierra solo esa denuncia y deja la reseña visible; resolver dos veces no cambia nada")
    void discard() {
        report(review, reporterToken, Map.of("reason", "SPAM")).expectStatus().isNoContent();
        UUID id = jdbcTemplate.queryForObject("SELECT id FROM review_report", UUID.class);

        for (int i = 0; i < 2; i++) {
            client.post().uri("/api/admin/reviews/reports/" + id + "/resolve").header("Authorization", tokenAdmin)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("action", "DISMISS")).exchange()
                    .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("DISMISSED");
        }
        assertThat(
                jdbcTemplate.queryForObject("SELECT approved FROM product_review WHERE id = ?", Boolean.class, review))
                .isTrue();
        client.post().uri("/api/admin/reviews/reports/" + UUID.randomUUID() + "/resolve")
                .header("Authorization", tokenAdmin).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("action", "DISMISS")).exchange().expectStatus().isNotFound();
    }
}
