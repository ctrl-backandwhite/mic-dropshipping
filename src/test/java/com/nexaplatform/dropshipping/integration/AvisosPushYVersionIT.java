package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.model.UserDevice;
import com.nexaplatform.dropshipping.infrastructure.integration.push.FcmPushSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
class AvisosPushYVersionIT extends BaseIntegration {

    private static final String URL = "https://play.google.com/store/apps/details?id=com.nx036.app";

    @MockitoBean
    FcmPushSender sender;

    @Autowired
    NotificationUseCase notificaciones;

    private UUID yo;
    private String token;

    @BeforeEach
    void usuarioYSemilla() {
        yo = crearUsuario("yo-" + UUID.randomUUID() + "@test", "es");
        token = jwt.userToken(yo, "yo@test", "USER");
        jdbcTemplate.update("INSERT INTO app_release (platform, latest_version_code, min_version_code, store_url)"
                + " VALUES ('android', 8, 0, ?)", URL);
    }

    private UUID crearUsuario(String email, String idioma) {
        UUID id = UUID.randomUUID();
        jdbcTemplate
                .update("INSERT INTO users (id, email, password_hash, role, active, language, created_at, updated_at)"
                        + " VALUES (?, ?, 'x', 'USER', true, ?, now(), now())", id, email, idioma);
        return id;
    }

    private Map<String, Object> cuerpoVersion(Object latest, Object min, String url) {
        return Map.of("platform", "android", "latestVersionCode", latest, "minVersionCode", min, "storeUrl", url);
    }

    /* ============================== preferencias de push ============================== */

    @Test
    void sinSesionLasPreferenciasDan401() {
        client.get().uri("/api/me/push-preferences").exchange().expectStatus().isUnauthorized();
        client.put().uri("/api/me/push-preferences").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("marketing", false, "orders", true)).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void porDefectoAmbosInterruptoresEstanEncendidos() {
        client.get().uri("/api/me/push-preferences").header("Authorization", bearer(token)).exchange().expectStatus()
                .isOk().expectBody().jsonPath("$.marketing").isEqualTo(true).jsonPath("$.orders").isEqualTo(true);
    }

    @Test
    void elPutGuardaYElGetLoDevuelveSinTocarLaBajaDelCorreo() {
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
    void unCuerpoIncompletoSeRechazaEnVezDeApagarEnSilencio() {
        client.put().uri("/api/me/push-preferences").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("marketing", false)).exchange().expectStatus()
                .isBadRequest();
        assertThat(jdbcTemplate.queryForObject("SELECT push_marketing FROM users WHERE id = ?", Boolean.class, yo))
                .isTrue();
    }

    /* ============================== versión pública ============================== */

    @Test
    void laVersionEsPublicaYSigueElContrato() {
        client.get().uri("/api/app/version?platform=android").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.platform").isEqualTo("android").jsonPath("$.latestVersionCode").isEqualTo(8)
                .jsonPath("$.minVersionCode").isEqualTo(0).jsonPath("$.storeUrl").isEqualTo(URL);
    }

    @Test
    void unaPlataformaSinFilaDa404() {
        client.get().uri("/api/app/version?platform=ios").exchange().expectStatus().isNotFound();
    }

    /* ============================== panel: publicar la versión ============================== */

    @Test
    void publicarLaVersionExigeAdmin() {
        client.put().uri("/api/admin/app/version").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(cuerpoVersion(9, 0, URL)).exchange().expectStatus().isUnauthorized();
        client.put().uri("/api/admin/app/version").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpoVersion(9, 0, URL)).exchange().expectStatus()
                .isForbidden();
        assertThat(jdbcTemplate.queryForObject("SELECT latest_version_code FROM app_release", Integer.class))
                .isEqualTo(8);
    }

    @Test
    void elAdminPublicaYQuedaRegistradoQuienLoHizo() {
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");

        client.put().uri("/api/admin/app/version").header("Authorization", bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpoVersion(9, 7, URL)).exchange().expectStatus()
                .isOk().expectBody().jsonPath("$.latestVersionCode").isEqualTo(9).jsonPath("$.minVersionCode")
                .isEqualTo(7);

        client.get().uri("/api/app/version?platform=android").exchange().expectBody().jsonPath("$.latestVersionCode")
                .isEqualTo(9);
        assertThat(jdbcTemplate.queryForObject("SELECT updated_by FROM app_release", String.class))
                .isEqualTo("admin@nx036.test");
    }

    @Test
    void laValidacionRechazaLoIncoherenteConUn400() {
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");
        for (Map<String, Object> malo : List.of(cuerpoVersion(8, 9, URL), cuerpoVersion(-1, 0, URL),
                cuerpoVersion(8, -1, URL), cuerpoVersion(8, 0, "http://play.google.com/x"),
                cuerpoVersion(8, 0, "javascript:alert(1)"))) {
            client.put().uri("/api/admin/app/version").header("Authorization", bearer(admin))
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(malo).exchange().expectStatus().isBadRequest();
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

    private Integer versionGuardada(String tokenPush) {
        return jdbcTemplate.queryForObject("SELECT app_version_code FROM user_device WHERE push_token = ?",
                Integer.class, tokenPush);
    }

    @Test
    void laCabeceraSeGuardaYSeActualizaSiElDispositivoYaExistia() {
        registra("fcm-token-a", "7");
        assertThat(versionGuardada("fcm-token-a")).isEqualTo(7);

        registra("fcm-token-a", "8");
        assertThat(versionGuardada("fcm-token-a")).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_device", Integer.class)).isEqualTo(1);
    }

    @Test
    void sinCabeceraOConUnaBasuraNoSeRompeNiSeInventaUnaVersion() {
        registra("fcm-token-b", null);
        assertThat(versionGuardada("fcm-token-b")).isNull();

        registra("fcm-token-c", "abc");
        assertThat(versionGuardada("fcm-token-c")).isNull();

        registra("fcm-token-d", "-3");
        assertThat(versionGuardada("fcm-token-d")).isNull();
    }

    /** Los testigos de Expo no sirven para FCM: aceptarlos dejaría una fila a la que nunca llega nada. */
    @Test
    void unTestigoConFormatoDeExpoSeRechazaConUn400() {
        for (String expo : List.of("ExponentPushToken[xxxxxxxxxxxxxxxxxxxxxx]", "ExpoPushToken[yyyy]")) {
            client.post().uri("/api/me/devices").header("Authorization", bearer(token))
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("token", expo, "platform", "android"))
                    .exchange().expectStatus().isBadRequest();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_device", Integer.class)).isZero();
    }

    /* ============================== anuncio de versión nueva ============================== */

    private void dispositivo(UUID dueno, String tokenPush, String plataforma, Integer version) {
        jdbcTemplate.update(
                "INSERT INTO user_device (id, user_id, push_token, plataforma, creado_el, ultima_senal,"
                        + " app_version_code) VALUES (?, ?, ?, ?, now(), now(), ?)",
                UUID.randomUUID(), dueno, tokenPush, plataforma, version);
    }

    @Test
    void anunciarExigeAdmin() {
        client.post().uri("/api/admin/app/version/announce?platform=android").exchange().expectStatus()
                .isUnauthorized();
        client.post().uri("/api/admin/app/version/announce?platform=android").header("Authorization", bearer(token))
                .exchange().expectStatus().isForbidden();
        org.mockito.Mockito.verifyNoInteractions(sender);
    }

    @SuppressWarnings("unchecked")
    @Test
    void elAnuncioVaSoloALosDispositivosViejosYNoEscribeEnElBuzon() {
        UUID ana = crearUsuario("ana-" + UUID.randomUUID() + "@test", "en");
        dispositivo(yo, "viejo", "android", 7);
        dispositivo(ana, "sin-version", "android", null);
        dispositivo(yo, "al-dia", "android", 8);
        dispositivo(ana, "ios", "ios", 1);
        when(sender.repartePorDispositivos(any(), any(), any(), any()))
                .thenAnswer(i -> ((List<UserDevice>) i.getArgument(0)).size());
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");

        client.post().uri("/api/admin/app/version/announce?platform=android").header("Authorization", bearer(admin))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.notified").isEqualTo(2);

        ArgumentCaptor<List<UserDevice>> destinos = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(sender, org.mockito.Mockito.times(2)).repartePorDispositivos(destinos.capture(), any(), any(),
                datos.capture());
        assertThat(destinos.getAllValues().stream().flatMap(List::stream).map(UserDevice::getPushToken))
                .containsExactlyInAnyOrder("viejo", "sin-version");
        assertThat(datos.getAllValues()).allSatisfy(d -> assertThat(d).containsEntry("target", "APP_UPDATE"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Integer.class)).isZero();
    }

    @Test
    void anunciarUnaPlataformaSinVersionDa404() {
        String admin = jwt.userToken(UUID.randomUUID(), "admin@nx036.test", "ADMIN");

        client.post().uri("/api/admin/app/version/announce?platform=ios").header("Authorization", bearer(admin))
                .exchange().expectStatus().isNotFound();
    }

    /* ============================== el correo ya tiene su aviso, y el push respeta las preferencias ============== */

    @SuppressWarnings("unchecked")
    @Test
    void elAvisoDeProductosNuevosQuedaEnElBuzonYElPushRespetaElInterruptor() {
        UUID apagado = crearUsuario("off-" + UUID.randomUUID() + "@test", "es");
        jdbcTemplate.update("UPDATE users SET push_marketing = false WHERE id = ?", apagado);
        UUID dadoDeBaja = crearUsuario("baja-" + UUID.randomUUID() + "@test", "es");
        jdbcTemplate.update("UPDATE users SET marketing_opt_out = true WHERE id = ?", dadoDeBaja);

        notificaciones.newProducts(apagado, "es", null, null);
        notificaciones.newProducts(dadoDeBaja, "es", null, null);
        notificaciones.newProducts(yo, "es", "camiseta", null);

        // El buzón guarda los tres: solo se filtra el push.
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE event_type = 'NEW_PRODUCTS'",
                Integer.class)).isEqualTo(3);
        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(sender, timeout(5000)).reparte(eq(yo), any(), any(), datos.capture());
        assertThat(datos.getValue()).containsEntry("target", "PRODUCT").containsEntry("productSlug", "camiseta")
                .containsEntry("eventType", "NEW_PRODUCTS");
        verify(sender, after(300).never()).reparte(eq(apagado), any(), any(), any());
        verify(sender, never()).reparte(eq(dadoDeBaja), any(), any(), any());
    }

    @SuppressWarnings("unchecked")
    @Test
    void elReembolsoSaleComoPushDePedidoConElPedido() {
        UUID pedido = UUID.randomUUID();

        notificaciones.orderRefunded(yo, pedido, "NX-1", "es");

        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(sender, timeout(5000)).reparte(eq(yo), any(), any(), datos.capture());
        assertThat(datos.getValue()).containsEntry("target", "ORDER").containsEntry("orderId", pedido.toString())
                .containsEntry("eventType", "ORDER_REFUNDED");
    }
}
