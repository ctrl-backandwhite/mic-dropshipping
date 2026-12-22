package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** El buzón contra Postgres real: guarda 300 avisos por usuario y los enseña en el idioma de la petición. */
@DisplayName("Buzón de avisos · tope e idioma")
class BuzonDeAvisosIT extends BaseIntegration {

    @Autowired
    NotificationRepository avisos;

    private UUID yo;
    private UUID otro;

    @BeforeEach
    void usuarios() {
        yo = crearUsuario();
        otro = crearUsuario();
    }

    private UUID crearUsuario() {
        UUID id = UUID.randomUUID();
        jdbcTemplate
                .update("INSERT INTO users (id, email, password_hash, role, active, language, created_at, updated_at)"
                        + " VALUES (?, ?, 'x', 'USER', true, 'es', now(), now())", id, id + "@test");
        return id;
    }

    /** {@code cuantos} avisos, del más antiguo («aviso 1») al más nuevo, todos anteriores a ahora. */
    private void siembra(UUID usuario, int cuantos) {
        jdbcTemplate.update("""
                INSERT INTO notification (id, user_id, event_type, title, body, created_at, updated_at)
                SELECT gen_random_uuid(), ?, 'ORDER_PAID', 'aviso ' || n, 'b',
                       now() - (? - n + 1) * interval '1 hour', now()
                  FROM generate_series(1, ?) n""", usuario, cuantos, cuantos);
    }

    private int cuenta(UUID usuario) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE user_id = ?", Integer.class,
                usuario);
    }

    private int titulados(String titulo) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE user_id = ? AND title = ?",
                Integer.class, yo, titulo);
    }

    private void guarda(String tipo, Map<String, Object> datos) {
        avisos.save(PlatformNotification.builder().userId(yo).eventType(tipo).title("nuevo").body("b").payload(datos)
                .build());
    }

    @Test
    void quedanLosTrescientosUltimosYNoSeTocanLosDeOtraPersona() {
        siembra(yo, 305);
        siembra(otro, 305);

        guarda("ORDER_PAID", Map.of());

        assertThat(cuenta(yo)).isEqualTo(300);
        assertThat(titulados("nuevo")).isEqualTo(1);
        assertThat(titulados("aviso 6")).as("se van los seis más antiguos").isZero();
        assertThat(titulados("aviso 7")).isEqualTo(1);
        assertThat(cuenta(otro)).isEqualTo(305);
    }

    /** Una solicitud de contacto abierta es trabajo del personal: borrarla sería perder a un cliente. */
    @Test
    void unaSolicitudDeContactoSinResolverNoSeBorraPorAntigua() {
        siembra(yo, 302);
        jdbcTemplate.update("UPDATE notification SET event_type = 'CONTACT_REQUEST', status = 'OPEN'"
                + " WHERE user_id = ? AND title = 'aviso 1'", yo);
        jdbcTemplate.update("UPDATE notification SET event_type = 'CONTACT_REQUEST', status = 'RESOLVED'"
                + " WHERE user_id = ? AND title = 'aviso 2'", yo);

        guarda("ORDER_PAID", Map.of());

        assertThat(titulados("aviso 1")).isEqualTo(1);
        assertThat(titulados("aviso 2")).isZero();
        assertThat(cuenta(yo)).isEqualTo(301);
    }

    @Test
    void laBandejaSeLeeEnElIdiomaDeLaPeticionYNoEnElQueSeGuardo() {
        guarda("ORDER_PAID", Map.of("orderNumber", "NX-1"));

        for (String lang : new String[]{"es", "de", "zh"}) {
            client.get().uri("/api/me/notifications").header("X-Lang", lang)
                    .header("Authorization", "Bearer " + jwt.userToken(yo, "yo@test", "USER")).exchange().expectStatus()
                    .isOk().expectBody().jsonPath("$[0].title").isEqualTo(OrderEmailLabel.PAID_TITLE.of(lang));
        }
    }
}
