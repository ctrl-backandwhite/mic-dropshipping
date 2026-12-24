package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * Recuperar la contraseña con el código de 6 cifras, por HTTP y contra Postgres real. Lo que el unitario no puede
 * probar: que el intento fallido QUEDA ESCRITO aunque la petición responda con error. Con el rollback por defecto el
 * contador se deshacía y el límite de 5 no limitaba nada.
 */
@DisplayName("Recuperar contraseña con código · persistencia de intentos y consumo")
@Tag("identity")
@Tag("messaging")
class PasswordResetCodeIT extends BaseIntegration {

    private static final String CONFIRM = "/api/auth/password-reset/confirm";
    private static final String EMAIL = "olvido@nx036.test";
    private static final String NEW = "N3w-P@ssw0rd!x";
    private static final Pattern SIX_DIGITS = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");

    @MockitoBean
    private EmailQueueService emailQueue;
    @Autowired
    private UserUseCase userUseCase;

    private UUID user;
    private String codeText;
    private String link;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void requestTheCode() {
        user = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, country, display_name, created_at,"
                + " updated_at, google_linked, marketing_opt_out, free_trial_used) VALUES (?, ?, 'USER', true, 'es',"
                + " 'ES', 'Olvido', now(), now(), false, false, false)", user, EMAIL);

        userUseCase.requestPasswordReset(EMAIL);

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue, atLeastOnce()).send(eq(EMAIL), anyString(), anyString(), vars.capture());
        Matcher m = SIX_DIGITS.matcher((String) vars.getValue().get("bodyHtml"));
        assertThat(m.find()).isTrue();
        codeText = m.group();
        link = ((String) vars.getValue().get("ctaUrl")).replaceAll(".*token=", "");
    }

    private WebTestClient.ResponseSpec confirm(Map<String, Object> body) {
        return client.post().uri(CONFIRM).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private static String anotherCode(String codeText) {
        return "000000".equals(codeText) ? "111111" : "000000";
    }

    @Test
    @DisplayName("el código correcto cambia la contraseña y consume la solicitud (el enlace del mismo correo también muere)")
    void correctCode() {
        String before = jdbcTemplate.queryForObject("SELECT coalesce(password_hash, '') FROM users WHERE id = ?",
                String.class, user);

        confirm(Map.of("email", EMAIL, "code", codeText, "newPassword", NEW)).expectStatus().isNoContent();

        String after = jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, user);
        assertThat(after).isNotBlank().isNotEqualTo(before);
        assertThat(
                jdbcTemplate.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_token", Boolean.class))
                .isTrue();
        confirm(Map.of("token", link, "newPassword", NEW + "2")).expectStatus().is4xxClientError();
    }

    @Test
    @DisplayName("el enlace de siempre sigue funcionando")
    void theLinkStillWorks() {
        confirm(Map.of("token", link, "newPassword", NEW)).expectStatus().isNoContent();
        assertThat(jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, user))
                .isNotBlank();
    }

    @Test
    @DisplayName("cada código erróneo queda anotado en la base y al 5.º la solicitud muere: el bueno ya no sirve")
    void fiveAttemptsPersist() {
        for (int i = 1; i <= 4; i++) {
            confirm(Map.of("email", EMAIL, "code", anotherCode(codeText), "newPassword", NEW)).expectStatus()
                    .isEqualTo(422);
            assertThat(jdbcTemplate.queryForObject("SELECT code_attempts FROM password_reset_token", Integer.class))
                    .isEqualTo(i);
        }
        // El 5.º: error, y la fila queda consumida.
        confirm(Map.of("email", EMAIL, "code", anotherCode(codeText), "newPassword", NEW)).expectStatus()
                .isEqualTo(422);
        assertThat(jdbcTemplate.queryForObject("SELECT code_attempts FROM password_reset_token", Integer.class))
                .isEqualTo(5);
        assertThat(
                jdbcTemplate.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_token", Boolean.class))
                .isTrue();

        // Con el código BUENO, pero tarde: no entra (aquí puede cortar antes el límite por IP, 5 por hora, que también
        // vale; lo que se afirma es que la contraseña NO cambia).
        confirm(Map.of("email", EMAIL, "code", codeText, "newPassword", NEW)).expectStatus().is4xxClientError();
        assertThat(jdbcTemplate.queryForObject("SELECT coalesce(password_hash, '') FROM users WHERE id = ?",
                String.class, user)).isEmpty();
    }

    @Test
    @DisplayName("un correo que no existe da el MISMO estado y cuerpo de error que un código malo")
    void noEnumeration() {
        byte[] bad = confirm(Map.of("email", EMAIL, "code", anotherCode(codeText), "newPassword", NEW)).expectStatus()
                .isEqualTo(422).expectBody().returnResult().getResponseBody();
        byte[] missing = confirm(Map.of("email", "nadie@nx036.test", "code", codeText, "newPassword", NEW))
                .expectStatus().isEqualTo(422).expectBody().returnResult().getResponseBody();

        assertThat(new String(missing).replaceAll("\"timestamp\":\"[^\"]*\"", ""))
                .isEqualTo(new String(bad).replaceAll("\"timestamp\":\"[^\"]*\"", ""));
    }

    @Test
    @DisplayName("pedir otro correo invalida el código anterior")
    void anotherEmailInvalidatesThePrevious() {
        userUseCase.requestPasswordReset(EMAIL);

        confirm(Map.of("email", EMAIL, "code", codeText, "newPassword", NEW)).expectStatus().isEqualTo(422);
    }

    /**
     * Doce confirmaciones simultáneas con un código malo. Sin bloquear la fila, todas leían el mismo contador y lo
     * subían a la vez: se comparaban doce códigos con una solicitud que solo admite cinco, y la fila ni siquiera
     * quedaba consumida (revisión de seguridad, 14-dic-2026).
     */
    @Test
    @DisplayName("las confirmaciones simultáneas no se saltan los 5 intentos: el contador llega a 5 y la solicitud muere")
    void simultaneousConfirmationsDoNotBypassTheCap() throws InterruptedException {
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch output = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    output.await();
                    userUseCase.confirmPasswordResetWithCode(EMAIL, anotherCode(codeText), NEW);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException e) {
                    failures.incrementAndGet();
                }
            });
        }
        output.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

        assertThat(failures.get()).isEqualTo(threads);
        Integer attempts = jdbcTemplate.queryForObject("SELECT code_attempts FROM password_reset_token", Integer.class);
        Boolean consumed = jdbcTemplate.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_token",
                Boolean.class);
        assertThat(attempts).isEqualTo(5);
        assertThat(consumed).isTrue();
    }
}
