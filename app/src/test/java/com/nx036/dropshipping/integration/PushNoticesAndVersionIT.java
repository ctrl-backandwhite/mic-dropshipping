package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.identity.domain.model.UserDevice;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.infrastructure.integration.push.FcmPushSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Avisos push de correos, preferencias y versión de la app, de extremo a extremo contra Postgres real.
 *
 * <p>Qué se rompería: las preferencias no se guardarían o se leerían de otro usuario, la versión pública
 * pediría sesión (la app la consulta ANTES de entrar), un USER podría publicar una versión mínima que bloquee
 * a todos, y el push de marketing saldría a quien lo apagó.
 */
@DisplayName("Avisos push y versión de la app · API")
@Tag("messaging")
class PushNoticesAndVersionIT extends BaseIntegration {

    private static final String URL = "https://play.google.com/store/apps/details?id=com.nx036.app";

    @MockitoBean
    FcmPushSender sender;

    @Autowired
    NotificationUseCase notifications;

    private UUID yo;
    private String token;

    @BeforeEach
    void userAndSeed() {
        yo = createUser("yo-" + UUID.randomUUID() + "@test", "es");
        token = jwt.userToken(yo, "yo@test", "USER");
        jdbcTemplate.update("INSERT INTO app_release (platform, latest_version_code, min_version_code, store_url)"
                + " VALUES ('android', 8, 0, ?)", URL);
    }

    private UUID createUser(String email, String language) {
        UUID id = UUID.randomUUID();
        jdbcTemplate
                .update("INSERT INTO users (id, email, password_hash, role, active, language, created_at, updated_at)"
                        + " VALUES (?, ?, 'x', 'USER', true, ?, now(), now())", id, email, language);
        return id;
    }

    private Map<String, Object> versionBody(Object latest, Object min, String url) {
        return Map.of("platform", "android", "latestVersionCode", latest, "minVersionCode", min, "storeUrl", url);
    }

    /* ============================== preferencias de push ============================== */

    @Test
    void withoutSessionPreferencesGive401() {
        client.get().uri("/api/me/push-preferences").exchange().expectStatus().isUnauthorized();
        client.put().uri("/api/me/push-preferences").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("marketing", false, "orders", true)).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void byDefaultBothSwitchesAreOn() {
        client.get().uri("/api/me/push-preferences").header("Authorization", bearer(token)).exchange().expectStatus()
                .isOk().expectBody().jsonPath("$.marketing").isEqualTo(true).jsonPath("$.orders").isEqualTo(true);
    }

    @Test
    void putSavesAndGetReturnsItWithoutTouchingEmailUnsubscribe() {
        client.put().uri("/api/me/push-preferences").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("marketing", false, "orders", true))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.marketing").isEqualTo(false)
                .jsonPath("$.orders").isEqualTo(true);

        client.get().uri("/api/me/push-preferences").header("Authorization", bearer(token)).exchange().expectStatus()
                .isOk().expectBody().jsonPath("$.marketing").isEqualTo(false).jsonPath("$.orders").isEqualTo(true);
        assertThat(jdbcTemplate.queryForObject("SELECT push_marketing FROM users WHERE id = ?", Boolean.class, yo))
                .isFalse();
        // Los interruptores de la app y la baja del correo son cosas distintas: una no mueve la otra.
        assertThat(jdbcTemplate.queryForObject("SELECT marketing_opt_out FROM users WHERE id = ?", Boolean.class, yo))
                .isFalse();
    }

    @Test
    void anIncompleteBodyIsRejectedInsteadOfSilentlyTurningOff() {
        client.put().uri("/api/me/push-preferences").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("marketing", false)).exchange().expectStatus()
                .isBadRequest();
        assertThat(jdbcTemplate.queryForObject("SELECT push_marketing FROM users WHERE id = ?", Boolean.class, yo))
                .isTrue();
    }

    /* ============================== versión pública ============================== */

    @Test
    void theVersionIsPublicAndFollowsTheContract() {
        client.get().uri("/api/app/version?platform=android").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.platform").isEqualTo("android").jsonPath("$.latestVersionCode").isEqualTo(8)
                .jsonPath("$.minVersionCode").isEqualTo(0).jsonPath("$.storeUrl").isEqualTo(URL);
    }

    @Test
    void aPlatformWithoutRowGives404() {
        client.get().uri("/api/app/version?platform=ios").exchange().expectStatus().isNotFound();
    }

    /* ============================== panel: publicar la versión ============================== */

    @Test
    void publishingTheVersionRequiresAdmin() {
        client.put().uri("/api/admin/app/version").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(versionBody(9, 0, URL)).exchange().expectStatus().isUnauthorized();
        client.put().uri("/api/admin/app/version").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(versionBody(9, 0, URL)).exchange().expectStatus()
                .isForbidden();
        assertThat(jdbcTemplate.queryForObject("SELECT latest_version_code FROM app_release", Integer.class))
                .isEqualTo(8);
    }

    @Test
    void theAdminPublishesAndWhoDidItIsRecorded() {
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");

        client.put().uri("/api/admin/app/version").header("Authorization", bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(versionBody(9, 7, URL)).exchange().expectStatus()
                .isOk().expectBody().jsonPath("$.latestVersionCode").isEqualTo(9).jsonPath("$.minVersionCode")
                .isEqualTo(7);

        client.get().uri("/api/app/version?platform=android").exchange().expectBody().jsonPath("$.latestVersionCode")
                .isEqualTo(9);
        assertThat(jdbcTemplate.queryForObject("SELECT updated_by FROM app_release", String.class))
                .isEqualTo("admin@nx036.test");
    }

    @Test
    void validationRejectsInconsistentInputWith400() {
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");
        for (Map<String, Object> bad : List.of(versionBody(8, 9, URL), versionBody(-1, 0, URL), versionBody(8, -1, URL),
                versionBody(8, 0, "http://play.google.com/x"), versionBody(8, 0, "javascript:alert(1)"))) {
            client.put().uri("/api/admin/app/version").header("Authorization", bearer(admin))
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(bad).exchange().expectStatus().isBadRequest();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT latest_version_code FROM app_release", Integer.class))
                .isEqualTo(8);
    }

    /* ============================== cabecera X-App-Version ============================== */

    private void registra(String tokenPush, String version) {
        var req = client.post().uri("/api/me/devices").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON);
        if (version != null) {
            req = req.header("X-App-Version", version);
        }
        req.bodyValue(Map.of("token", tokenPush, "platform", "android")).exchange().expectStatus().isNoContent();
    }

    private Integer savedVersion(String tokenPush) {
        return jdbcTemplate.queryForObject("SELECT app_version_code FROM user_device WHERE push_token = ?",
                Integer.class, tokenPush);
    }

    @Test
    void theHeaderIsStoredAndUpdatedIfTheDeviceExisted() {
        registra("fcm-token-a", "7");
        assertThat(savedVersion("fcm-token-a")).isEqualTo(7);

        registra("fcm-token-a", "8");
        assertThat(savedVersion("fcm-token-a")).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_device", Integer.class)).isEqualTo(1);
    }

    @Test
    void missingOrGarbageHeaderNeitherBreaksNorInventsAVersion() {
        registra("fcm-token-b", null);
        assertThat(savedVersion("fcm-token-b")).isNull();

        registra("fcm-token-c", "abc");
        assertThat(savedVersion("fcm-token-c")).isNull();

        registra("fcm-token-d", "-3");
        assertThat(savedVersion("fcm-token-d")).isNull();
    }

    /** Los testigos de Expo no sirven para FCM: aceptarlos dejaría una fila a la que nunca llega nada. */
    @Test
    void anExpoFormatTokenIsRejectedWith400() {
        for (String expo : List.of("ExponentPushToken[xxxxxxxxxxxxxxxxxxxxxx]", "ExpoPushToken[yyyy]")) {
            client.post().uri("/api/me/devices").header("Authorization", bearer(token))
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("token", expo, "platform", "android"))
                    .exchange().expectStatus().isBadRequest();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_device", Integer.class)).isZero();
    }

    /* ============================== anuncio de versión nueva ============================== */

    private void dispositivo(UUID owner, String tokenPush, String platform, Integer version) {
        jdbcTemplate.update(
                "INSERT INTO user_device (id, user_id, push_token, plataforma, creado_el, ultima_senal,"
                        + " app_version_code) VALUES (?, ?, ?, ?, now(), now(), ?)",
                UUID.randomUUID(), owner, tokenPush, platform, version);
    }

    @Test
    void announcingRequiresAdmin() {
        client.post().uri("/api/admin/app/version/announce?platform=android").exchange().expectStatus()
                .isUnauthorized();
        client.post().uri("/api/admin/app/version/announce?platform=android").header("Authorization", bearer(token))
                .exchange().expectStatus().isForbidden();
        org.mockito.Mockito.verifyNoInteractions(sender);
    }

    @SuppressWarnings("unchecked")
    @Test
    void theAnnouncementGoesOnlyToOldDevicesAndSkipsTheInbox() {
        UUID ana = createUser("ana-" + UUID.randomUUID() + "@test", "en");
        dispositivo(yo, "viejo", "android", 7);
        dispositivo(ana, "sin-version", "android", null);
        dispositivo(yo, "al-dia", "android", 8);
        dispositivo(ana, "ios", "ios", 1);
        when(sender.splitByDevices(any(), any(), any(), any()))
                .thenAnswer(i -> ((List<UserDevice>) i.getArgument(0)).size());
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");

        client.post().uri("/api/admin/app/version/announce?platform=android").header("Authorization", bearer(admin))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.notified").isEqualTo(2);

        ArgumentCaptor<List<UserDevice>> destinations = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(sender, org.mockito.Mockito.times(2)).splitByDevices(destinations.capture(), any(), any(),
                data.capture());
        assertThat(destinations.getAllValues().stream().flatMap(List::stream).map(UserDevice::getPushToken))
                .containsExactlyInAnyOrder("viejo", "sin-version");
        assertThat(data.getAllValues()).allSatisfy(d -> assertThat(d).containsEntry("target", "APP_UPDATE"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Integer.class)).isZero();
    }

    @Test
    void announcingAPlatformWithoutVersionGives404() {
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");

        client.post().uri("/api/admin/app/version/announce?platform=ios").header("Authorization", bearer(admin))
                .exchange().expectStatus().isNotFound();
    }

    /* ============================== el correo ya tiene su aviso, y el push respeta las preferencias ============== */

    @SuppressWarnings("unchecked")
    @Test
    void newProductsNoticeStaysInInboxAndPushRespectsTheSwitch() {
        UUID turnedOff = createUser("off-" + UUID.randomUUID() + "@test", "es");
        jdbcTemplate.update("UPDATE users SET push_marketing = false WHERE id = ?", turnedOff);
        UUID unsubscribed = createUser("baja-" + UUID.randomUUID() + "@test", "es");
        jdbcTemplate.update("UPDATE users SET marketing_opt_out = true WHERE id = ?", unsubscribed);

        notifications.newProducts(turnedOff, "es", null, null);
        notifications.newProducts(unsubscribed, "es", null, null);
        notifications.newProducts(yo, "es", "camiseta", null);

        // El buzón guarda los tres: solo se filtra el push.
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE event_type = 'NEW_PRODUCTS'",
                Integer.class)).isEqualTo(3);
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(sender, timeout(5000)).reparte(eq(yo), any(), any(), data.capture());
        assertThat(data.getValue()).containsEntry("target", "PRODUCT").containsEntry("productSlug", "camiseta")
                .containsEntry("eventType", "NEW_PRODUCTS");
        verify(sender, after(300).never()).reparte(eq(turnedOff), any(), any(), any());
        verify(sender, never()).reparte(eq(unsubscribed), any(), any(), any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void theRefundGoesOutAsOrderPushWithTheOrder() {
        UUID order = UUID.randomUUID();

        notifications.orderRefunded(yo, order, "NX-1", "es");

        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(sender, timeout(5000)).reparte(eq(yo), any(), any(), data.capture());
        assertThat(data.getValue()).containsEntry("target", "ORDER").containsEntry("orderId", order.toString())
                .containsEntry("eventType", "ORDER_REFUNDED");
    }
}
