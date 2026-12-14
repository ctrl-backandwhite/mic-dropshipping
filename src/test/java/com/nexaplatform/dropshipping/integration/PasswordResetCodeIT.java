package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
class PasswordResetCodeIT extends BaseIntegration {

    private static final String CONFIRM = "/api/auth/password-reset/confirm";
    private static final String EMAIL = "olvido@nx036.test";
    private static final String NUEVA = "N3w-P@ssw0rd!x";
    private static final Pattern SEIS_CIFRAS = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");

    @MockitoBean
    private EmailQueueService emailQueue;
    @Autowired
    private UserUseCase userUseCase;

    private UUID usuario;
    private String codigo;
    private String enlace;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void pedirElCodigo() {
        usuario = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, country, display_name, created_at,"
                + " updated_at, google_linked, marketing_opt_out, free_trial_used) VALUES (?, ?, 'USER', true, 'es',"
                + " 'ES', 'Olvido', now(), now(), false, false, false)", usuario, EMAIL);

        userUseCase.requestPasswordReset(EMAIL);

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue, atLeastOnce()).enqueue(eq(EMAIL), anyString(), anyString(), vars.capture());
        Matcher m = SEIS_CIFRAS.matcher((String) vars.getValue().get("bodyHtml"));
        assertThat(m.find()).isTrue();
        codigo = m.group();
        enlace = ((String) vars.getValue().get("ctaUrl")).replaceAll(".*token=", "");
    }

    private WebTestClient.ResponseSpec confirma(Map<String, Object> cuerpo) {
        return client.post().uri(CONFIRM).contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange();
    }

    private static String otro(String codigo) {
        return "000000".equals(codigo) ? "111111" : "000000";
    }

    @Test
    @DisplayName("el código correcto cambia la contraseña y consume la solicitud (el enlace del mismo correo también muere)")
    void codigoCorrecto() {
        String antes = jdbcTemplate.queryForObject("SELECT coalesce(password_hash, '') FROM users WHERE id = ?",
                String.class, usuario);

        confirma(Map.of("email", EMAIL, "code", codigo, "newPassword", NUEVA)).expectStatus().isNoContent();

        String despues = jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class,
                usuario);
        assertThat(despues).isNotBlank().isNotEqualTo(antes);
        assertThat(
                jdbcTemplate.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_token", Boolean.class))
                .isTrue();
        confirma(Map.of("token", enlace, "newPassword", NUEVA + "2")).expectStatus().is4xxClientError();
    }

    @Test
    @DisplayName("el enlace de siempre sigue funcionando")
    void elEnlaceSigue() {
        confirma(Map.of("token", enlace, "newPassword", NUEVA)).expectStatus().isNoContent();
        assertThat(jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, usuario))
                .isNotBlank();
    }

    @Test
    @DisplayName("cada código erróneo queda anotado en la base y al 5.º la solicitud muere: el bueno ya no sirve")
    void cincoIntentosPersisten() {
        for (int i = 1; i <= 4; i++) {
            confirma(Map.of("email", EMAIL, "code", otro(codigo), "newPassword", NUEVA)).expectStatus().isEqualTo(422);
            assertThat(jdbcTemplate.queryForObject("SELECT code_attempts FROM password_reset_token", Integer.class))
                    .isEqualTo(i);
        }
        // El 5.º: error, y la fila queda consumida.
        confirma(Map.of("email", EMAIL, "code", otro(codigo), "newPassword", NUEVA)).expectStatus().isEqualTo(422);
        assertThat(jdbcTemplate.queryForObject("SELECT code_attempts FROM password_reset_token", Integer.class))
                .isEqualTo(5);
        assertThat(
                jdbcTemplate.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_token", Boolean.class))
                .isTrue();

        // Con el código BUENO, pero tarde: no entra (aquí puede cortar antes el límite por IP, 5 por hora, que también
        // vale; lo que se afirma es que la contraseña NO cambia).
        confirma(Map.of("email", EMAIL, "code", codigo, "newPassword", NUEVA)).expectStatus().is4xxClientError();
        assertThat(jdbcTemplate.queryForObject("SELECT coalesce(password_hash, '') FROM users WHERE id = ?",
                String.class, usuario)).isEmpty();
    }

    @Test
    @DisplayName("un correo que no existe da el MISMO estado y cuerpo de error que un código malo")
    void sinEnumeracion() {
        byte[] malo = confirma(Map.of("email", EMAIL, "code", otro(codigo), "newPassword", NUEVA)).expectStatus()
                .isEqualTo(422).expectBody().returnResult().getResponseBody();
        byte[] inexistente = confirma(Map.of("email", "nadie@nx036.test", "code", codigo, "newPassword", NUEVA))
                .expectStatus().isEqualTo(422).expectBody().returnResult().getResponseBody();

        assertThat(new String(inexistente).replaceAll("\"timestamp\":\"[^\"]*\"", ""))
                .isEqualTo(new String(malo).replaceAll("\"timestamp\":\"[^\"]*\"", ""));
    }

    @Test
    @DisplayName("pedir otro correo invalida el código anterior")
    void otroCorreoInvalidaElAnterior() {
        userUseCase.requestPasswordReset(EMAIL);

        confirma(Map.of("email", EMAIL, "code", codigo, "newPassword", NUEVA)).expectStatus().isEqualTo(422);
    }

    /**
     * Doce confirmaciones simultáneas con un código malo. Sin bloquear la fila, todas leían el mismo contador y lo
     * subían a la vez: se comparaban doce códigos con una solicitud que solo admite cinco, y la fila ni siquiera
     * quedaba consumida (revisión de seguridad, 14-dic-2026).
     */
    @Test
    @DisplayName("las confirmaciones simultáneas no se saltan los 5 intentos: el contador llega a 5 y la solicitud muere")
    void confirmacionesSimultaneasNoSeSaltanElTope() throws InterruptedException {
        int hilos = 12;
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        CountDownLatch salida = new CountDownLatch(1);
        AtomicInteger fallos = new AtomicInteger();
        for (int i = 0; i < hilos; i++) {
            pool.submit(() -> {
                try {
                    salida.await();
                    userUseCase.confirmPasswordResetWithCode(EMAIL, otro(codigo), NUEVA);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException e) {
                    fallos.incrementAndGet();
                }
            });
        }
        salida.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

        assertThat(fallos.get()).isEqualTo(hilos);
        Integer intentos = jdbcTemplate.queryForObject("SELECT code_attempts FROM password_reset_token", Integer.class);
        Boolean consumida = jdbcTemplate.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_token",
                Boolean.class);
        assertThat(intentos).isEqualTo(5);
        assertThat(consumida).isTrue();
    }
}
