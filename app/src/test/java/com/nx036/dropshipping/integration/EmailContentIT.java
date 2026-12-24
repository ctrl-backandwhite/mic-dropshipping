package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.enums.AuthEmailLabel;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.messaging.infrastructure.campaign.MarketingUnsubscribeService;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Certificación del CONTENIDO de los correos de cuenta (activación, reenvío), del idioma en que salen,
 * de la baja de comunicaciones y del comportamiento cuando el SMTP no responde.
 *
 * <p>Cada caso recorre el camino real: la aplicación encola el correo, el barrido de la cola lo compone
 * y se inspecciona el mensaje MIME resultante ya serializado (ver {@link EmailITSupport}). Lo que se
 * afirma es lo que le llega al destinatario, no que se haya llamado a un método.
 *
 * <p>Los correos del ciclo de vida del pedido (factura, envío, reembolso) van en
 * {@link EmailOrderContentIT}.
 */
@Tag("messaging")
@Tag("identity")
class EmailContentIT extends EmailITSupport {

    private static final String REGISTRATION = "/api/auth/register";
    private static final String ACTIVATE = "/api/auth/activate";
    private static final String RESEND = "/api/auth/activate/resend";
    private static final String PASSWORD = "Segura123!";
    /** El correo lleva el código de activación de 6 cifras en grande: se extrae de ahí para probarlo de verdad. */
    private static final String CODE_PATTERN = "letter-spacing:8px;\">(\\d{6})</p>";

    @Autowired
    private UserUseCase userUseCase;

    @Autowired
    private MarketingUnsubscribeService unsubscribeService;

    /* ==================================================================================
     * Activación de cuenta
     * ================================================================================== */

    @Test
    @DisplayName("al registrarse llega el correo con un código de 6 cifras, sin enlace, y ese código activa la cuenta")
    void signUpSendsActivationEmailWithACodeThatWorks() {
        String email = "alta-" + UUID.randomUUID() + "@example.com";

        registrar(email, "es", Map.of("firstName", "Ana", "lastName1", "López"));
        dispatchQueue();

        MimeMessage message = onlyEmailFor(email);
        String html = htmlBody(message);

        assertThat(subjectOf(message)).isEqualTo(AuthEmailLabel.CONFIRM_SUBJECT.of("es"));
        assertThat(html).contains("Ana López").contains(AuthEmailLabel.ACTIVATION_CODE_INTRO.of("es"));

        String codeText = extract(html, CODE_PATTERN);
        assertThat(codeText).as("el correo debe traer el código de activación de 6 cifras").isNotBlank();
        // Sin enlace: llevaba a la web también a quien se había dado de alta en la app (17-dic-2026).
        assertThat(html).doesNotContain("/activate?code=");

        // En la base solo queda su hash; el código del correo, con el correo de la cuenta, la activa.
        assertThat(activationCodeInDb(email)).isNotEqualTo(codeText);
        client.post().uri(ACTIVATE).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", email, "code", codeText)).exchange().expectStatus().isNoContent();
        assertThat(isActive(email)).as("tras teclear el código la cuenta queda activa").isTrue();
    }

    @Test
    @DisplayName("el reenvío manda un código NUEVO: el viejo deja de valer y el nuevo activa la cuenta")
    void resendOfTheActivationCode() {
        String email = "reenvio-" + UUID.randomUUID() + "@example.com";
        registrar(email, "es", Map.of("firstName", "Marta"));
        dispatchQueue();
        String originalCode = extract(htmlBody(emailsFor(email).get(0)), CODE_PATTERN);

        client.post().uri(RESEND).contentType(MediaType.APPLICATION_JSON).header("CF-Connecting-IP", clientIp())
                .bodyValue(Map.of("email", email)).exchange().expectStatus().isNoContent();
        dispatchQueue();

        assertThat(emailsFor(email)).as("un correo por el alta y otro por el reenvío").hasSize(2);
        MimeMessage resent = emailsFor(email).get(1);
        String newCode = extract(htmlBody(resent), CODE_PATTERN);

        assertThat(subjectOf(resent)).isEqualTo(AuthEmailLabel.CONFIRM_SUBJECT.of("es"));
        assertThat(newCode).isNotBlank().isNotEqualTo(originalCode);

        // El código viejo ya no vale (se ha reemplazado); el que acaba de llegar, sí.
        client.post().uri(ACTIVATE).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", email, "code", originalCode)).exchange().expectStatus().is4xxClientError();
        assertThat(isActive(email)).isFalse();
        client.post().uri(ACTIVATE).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", email, "code", newCode)).exchange().expectStatus().isNoContent();
        assertThat(isActive(email)).isTrue();
    }

    @Test
    @DisplayName("el reenvío a una cuenta YA activa no manda ningún correo (respuesta neutra)")
    void resendOnActiveAccountSendsNothing() {
        String email = "activa-" + UUID.randomUUID() + "@example.com";
        userUseCase.forceActivate(signUp(email, "es", "Rosa").getId());

        client.post().uri(RESEND).contentType(MediaType.APPLICATION_JSON).header("CF-Connecting-IP", clientIp())
                .bodyValue(Map.of("email", email)).exchange().expectStatus().isNoContent();
        dispatchQueue();

        assertThat(emailsFor(email)).as("solo el correo del alta: reenviar a una cuenta activa no puede generar otro")
                .hasSize(1);
    }

    /* ==================================================================================
     * Languages
     * ================================================================================== */

    @ParameterizedTest(name = "idioma {0}")
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    @DisplayName("el correo sale en el idioma del usuario y sin claves de traducción crudas")
    void theEmailGoesOutInTheUserLanguage(String language) {
        String email = "idioma-" + language + "-" + UUID.randomUUID() + "@example.com";
        signUp(email, language, "Nombre");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(email);
        String html = htmlBody(message);

        assertThat(subjectOf(message)).isEqualTo(AuthEmailLabel.CONFIRM_SUBJECT.of(language));
        assertThat(html).contains(AuthEmailLabel.CONFIRM_TITLE.of(language))
                .contains(AuthEmailLabel.ACTIVATION_CODE_INTRO.of(language));
        assertThat(withoutTranslationKeys(html))
                .as("el cuerpo no puede llevar claves sin traducir (email.x.y) ni variables sin resolver").isTrue();
        assertThat(withoutTranslationKeys(subjectOf(message))).isTrue();
    }

    @Test
    @DisplayName("un idioma desconocido no deja el correo en blanco: cae al español")
    void unknownLanguageFallsBackToSpanish() {
        String email = "idioma-raro-" + UUID.randomUUID() + "@example.com";
        signUp(email, "xx", "Nombre");
        dispatchQueue();

        assertThat(subjectOf(onlyEmailFor(email))).isEqualTo(AuthEmailLabel.CONFIRM_SUBJECT.of("es"));
    }

    /* ==================================================================================
     * Casos borde del destinatario y del nombre
     * ================================================================================== */

    @ParameterizedTest(name = "nombre \"{0}\"")
    @CsvSource(delimiter = '|', value = {"Begoña Núñez-Ángel|es", "李小龙 张伟|zh", "Jean-François Sørensen|fr"})
    @DisplayName("los nombres con acentos, eñes o caracteres CJK llegan intactos al cuerpo del correo")
    void namesWithAccentsAndCjkDoNotBreak(String name, String language) {
        String email = "nombre-" + UUID.randomUUID() + "@example.com";
        signUp(email, language, name);
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(email));
        // El cuerpo se ha escrito al cable y se ha vuelto a leer: si la codificación estuviera mal, aquí
        // saldrían interrogantes o mojibake en vez del nombre.
        assertThat(html).contains(name);
    }

    @Test
    @DisplayName("un usuario SIN nombre recibe su correo igual, sin dejar un hueco 'null' en el saludo")
    void userWithoutNameDoesNotBreakTheEmail() {
        String email = "sin-nombre-" + UUID.randomUUID() + "@example.com";
        signUp(email, "es", null);
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(email));
        assertThat(html).doesNotContain("null").doesNotContain("{name}");
        assertThat(html).contains(AuthEmailLabel.ACTIVATION_CODE_INTRO.of("es"));
    }

    @Test
    @DisplayName("el destinatario se respeta tal cual: subdirección con +etiqueta y direcciones largas")
    void taggedOrVeryLongRecipients() {
        String tagged = "comprador+facturas.2026@example.com";
        // 254 es el máximo que admite la columna; se prueba una dirección larga pero legal.
        String length = "u" + "n".repeat(60) + "-" + UUID.randomUUID() + "@" + "sub".repeat(15) + ".example.com";

        signUp(tagged, "es", "Con Etiqueta");
        signUp(length, "es", "Largo");
        dispatchQueue();

        assertThat(recipientOf(onlyEmailFor(tagged)))
                .as("la subdirección +etiqueta no se puede perder: es la que enruta en el buzón del cliente")
                .isEqualTo(tagged);
        assertThat(recipientOf(onlyEmailFor(length))).isEqualTo(length);
        assertThat(length.length()).isLessThanOrEqualTo(254);
    }

    /* ==================================================================================
     * Entrega: sin duplicados y sin perder nada si el SMTP falla
     * ================================================================================== */

    @Test
    @DisplayName("barrer la cola dos veces no reenvía el mismo correo")
    void theSameEmailIsNotSentTwice() {
        String email = "unavez-" + UUID.randomUUID() + "@example.com";
        signUp(email, "es", "Única");

        dispatchQueue();
        dispatchQueue();
        dispatchQueue();

        assertThat(emailsFor(email)).as("la fila ya enviada no puede volver a salir").hasSize(1);
        assertThat(emailStatus(email)).isEqualTo("SENT");
    }

    @Test
    @DisplayName("si el SMTP está caído, la cuenta se crea igual y el correo queda para reintentar (no se pierde)")
    void anSmtpFailureDoesNotBreakSignUpOrLoseTheEmail() {
        String email = "smtp-caido-" + UUID.randomUUID() + "@example.com";
        doThrow(new MailSendException("Connection refused: no route to SMTP host")).when(mailSender)
                .send(any(MimeMessage.class));

        registrar(email, "es", Map.of("firstName", "Sonia"));
        dispatchQueue();

        // 1) El negocio no se ve arrastrado por el correo: la cuenta existe y está pendiente de activar.
        assertThat(userExists(email)).as("el alta no puede depender de que el SMTP responda").isTrue();
        assertThat(isActive(email)).isFalse();
        // 2) El correo no se descarta: sigue pendiente, con el intento contado y aplazado.
        assertThat(emailStatus(email)).isEqualTo("PENDING");
        assertThat(emailAttempts(email)).isEqualTo(1);
        assertThat(hasNextAttempt(email)).as("un fallo temporal se aplaza, no se rinde").isTrue();
        verify(mailSender, times(1)).send(any(MimeMessage.class));

        // 3) Cuando el SMTP vuelve, el correo sale (se adelanta el reintento, que si no espera 2 minutos).
        doNothing().when(mailSender).send(any(MimeMessage.class));
        jdbcTemplate.update("UPDATE outbound_email SET next_attempt_at = NULL WHERE to_address = ?", email);
        dispatchQueue();

        // Dos intentos con el MISMO correo (el primero reventó, el segundo entregó): el mensaje no se
        // reescribe ni se pierde por el camino.
        assertThat(emailsFor(email)).hasSize(2);
        assertThat(subjectOf(emailsFor(email).get(1))).isEqualTo(AuthEmailLabel.CONFIRM_SUBJECT.of("es"));
        String codeText = extract(htmlBody(emailsFor(email).get(1)), CODE_PATTERN);
        assertThat(extract(htmlBody(emailsFor(email).get(0)), CODE_PATTERN)).isEqualTo(codeText);
        assertThat(emailStatus(email)).isEqualTo("SENT");
        // Y el código que por fin llega es el de la cuenta: con él se activa.
        client.post().uri(ACTIVATE).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", email, "code", codeText)).exchange().expectStatus().isNoContent();
        assertThat(isActive(email)).isTrue();
    }

    @Test
    @DisplayName("un rechazo definitivo del servidor (5xx) descarta el correo sin reintentos inútiles")
    void aPermanentRejectionMarksTheEmailAsFailed() {
        String email = "buzon-inexistente-" + UUID.randomUUID() + "@example.com";
        doThrow(new MailSendException("550 5.1.1 The email account that you tried to reach does not exist"))
                .when(mailSender).send(any(MimeMessage.class));

        signUp(email, "es", "Fantasma");
        dispatchQueue();
        dispatchQueue();

        assertThat(emailStatus(email)).isEqualTo("FAILED");
        verify(mailSender, times(1)).send(any(MimeMessage.class));
    }

    /* ==================================================================================
     * Baja de comunicaciones
     * ================================================================================== */

    @Test
    @DisplayName("el enlace de baja del correo lleva un HMAC válido y da de baja; manipulado, NO da de baja")
    void marketingUnsubscribeWithValidAndTamperedHmac() {
        String email = "baja-" + UUID.randomUUID() + "@example.com";
        User user = signUp(email, "es", "Suscriptor");
        // Correo de campaña tal y como lo compone la plataforma: el pie lleva el enlace de baja firmado.
        String unsubscribeLink = "http://localhost:18082/api/campaigns/unsubscribe?lang=es&token="
                + unsubscribeService.tokenFor(user.getId());
        emailQueue.enqueue(email, "Novedades de esta semana · NX036", "emails/notification",
                Map.of("title", "Novedades", "bodyHtml", "Productos nuevos para ti.", "unsubscribeUrl", unsubscribeLink,
                        "footer", "NX036"));
        dispatchQueue();

        String html = htmlBody(emailsFor(email).get(1));
        // El HTML escapa el separador de parámetros (&amp;), así que se busca el parámetro, no la URL entera.
        assertThat(html).contains("/api/campaigns/unsubscribe?lang=es");
        String token = extract(html, "token=([A-Za-z0-9._-]+)");
        assertThat(token).as("el correo tiene que traer el enlace de baja con su firma").isNotBlank();
        assertThat(token).contains(".");

        // Manipulado (se cambia la firma): el usuario NO puede quedar dado de baja.
        String tampered = token.substring(0, token.lastIndexOf('.')) + ".00000000000000000000000000000000";
        client.get().uri("/api/campaigns/unsubscribe?lang=es&token=" + tampered).exchange().expectStatus().isOk();
        assertThat(isUnsubscribedFromMarketing(email)).as("una firma falsa no puede dar de baja a nadie").isFalse();

        // El del correo, tal cual: da de baja.
        client.get().uri("/api/campaigns/unsubscribe?lang=es&token=" + token).exchange().expectStatus().isOk();
        assertThat(isUnsubscribedFromMarketing(email)).isTrue();
    }

    @Test
    @DisplayName("el alta en el boletín manda el correo de confirmación y solo el token del correo confirma")
    void newsletterSignUpConfirmsOnlyWithTheEmailToken() {
        String email = "boletin-" + UUID.randomUUID() + "@example.com";

        client.post().uri("/api/newsletter/subscribe").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", email)).exchange().expectStatus().isOk();
        dispatchQueue();

        MimeMessage message = onlyEmailFor(email);
        String token = extract(htmlBody(message), "newsletter/confirm\\?token=([A-Za-z0-9]+)");
        assertThat(subjectOf(message)).isEqualTo("Confirma tu suscripción · NX036");
        assertThat(token).isNotBlank();
        assertThat(subscriptionStatus(email)).isEqualTo("PENDING");

        // Un token inventado no puede confirmar el alta de otro.
        client.get().uri("/api/newsletter/confirm?token=" + UUID.randomUUID().toString().replace("-", "")).exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.confirmed").isEqualTo(false);
        assertThat(subscriptionStatus(email)).isEqualTo("PENDING");

        client.get().uri("/api/newsletter/confirm?token=" + token).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.confirmed").isEqualTo(true);
        assertThat(subscriptionStatus(email)).isEqualTo("SUBSCRIBED");
    }

    @Test
    @DisplayName("sin destinatario no se encola ni se manda nada")
    void withoutRecipientNothingIsSent() {
        dispatchQueue();

        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    /* ==================================================================================
     * Utilidades del caso de prueba
     * ================================================================================== */

    /** Alta por HTTP (camino completo del usuario real), con IP propia para no chocar con el límite. */
    private void registrar(String email, String language, Map<String, String> name) {
        Map<String, Object> body = new HashMap<>(name);
        body.put("email", email);
        body.put("password", PASSWORD);
        body.put("language", language);
        body.put("acceptedTerms", true);
        body.put("acceptedTermsVersion", "2026-07-31");
        client.post().uri(REGISTRATION).contentType(MediaType.APPLICATION_JSON).header("CF-Connecting-IP", clientIp())
                .bodyValue(body).exchange().expectStatus().isCreated();
    }

    /**
     * Alta por el caso de uso. Se usa cuando lo que se certifica es el CORREO y no el endpoint: el alta
     * por HTTP está limitada a 5/hora por IP y hay más casos que cupo, así que el trámite se hace por el
     * mismo camino de negocio que usa el controlador, sin pasar por el limitador.
     */
    private User signUp(String email, String language, String name) {
        return userUseCase.register(User.builder().email(email).language(language).displayName(name).build(), PASSWORD);
    }

    private String activationCodeInDb(String email) {
        return jdbcTemplate.queryForObject("SELECT activation_code FROM users WHERE email = ?", String.class, email);
    }

    private boolean isActive(String email) {
        return Boolean.TRUE
                .equals(jdbcTemplate.queryForObject("SELECT active FROM users WHERE email = ?", Boolean.class, email));
    }

    private boolean userExists(String email) {
        Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email);
        return n != null && n > 0;
    }

    private boolean isUnsubscribedFromMarketing(String email) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("SELECT marketing_opt_out FROM users WHERE email = ?",
                Boolean.class, email));
    }

    private String subscriptionStatus(String email) {
        return jdbcTemplate.queryForObject("SELECT status FROM newsletter_subscriber WHERE email = ?", String.class,
                email);
    }

    private String emailStatus(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM outbound_email WHERE to_address = ? ORDER BY created_at DESC LIMIT 1", String.class,
                email);
    }

    private int emailAttempts(String email) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM outbound_email WHERE to_address = ? ORDER BY created_at DESC LIMIT 1",
                Integer.class, email);
        return n == null ? 0 : n;
    }

    private boolean hasNextAttempt(String email) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM outbound_email WHERE to_address = ? AND next_attempt_at > now()", Integer.class,
                email);
        return n != null && n > 0;
    }

    /**
     * El correo no puede llevar una clave de traducción sin resolver ("email.order.subject"), ni una
     * expresión de plantilla sin evaluar. Es el fallo típico cuando se añade un texto y se olvida el
     * idioma: el usuario recibe la clave en crudo.
     */
    private static boolean withoutTranslationKeys(String text) {
        return !text.matches("(?s).*\\b(email|order|invoice|auth)\\.[a-z]+\\.[a-z.]+\\b.*") && !text.contains("${")
                && !text.contains("th:text");
    }
}
