package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** El buzón contra Postgres real: guarda 300 avisos por usuario y los enseña en el idioma de la petición. */
@DisplayName("Buzón de avisos · tope e idioma")
@Tag("messaging")
class NoticeInboxIT extends BaseIntegration {

    @Autowired
    NotificationRepository notices;

    private UUID yo;
    private UUID other;

    @BeforeEach
    void usuarios() {
        yo = createUser();
        other = createUser();
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbcTemplate
                .update("INSERT INTO users (id, email, password_hash, role, active, language, created_at, updated_at)"
                        + " VALUES (?, ?, 'x', 'USER', true, 'es', now(), now())", id, id + "@test");
        return id;
    }

    /** {@code cuantos} avisos, del más antiguo («aviso 1») al más nuevo, todos anteriores a ahora. */
    private void seed(UUID user, int howMany) {
        jdbcTemplate.update("""
                INSERT INTO notification (id, user_id, event_type, title, body, created_at, updated_at)
                SELECT gen_random_uuid(), ?, 'ORDER_PAID', 'aviso ' || n, 'b',
                       now() - (? - n + 1) * interval '1 hour', now()
                  FROM generate_series(1, ?) n""", user, howMany, howMany);
    }

    private int cuenta(UUID user) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE user_id = ?", Integer.class, user);
    }

    private int titled(String titulo) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE user_id = ? AND title = ?",
                Integer.class, yo, titulo);
    }

    private void store(String kind, Map<String, Object> data) {
        notices.save(PlatformNotification.builder().userId(yo).eventType(kind).title("nuevo").body("b").payload(data)
                .build());
    }

    @Test
    void theLastThreeHundredRemainAndOthersAreUntouched() {
        seed(yo, 305);
        seed(other, 305);

        store("ORDER_PAID", Map.of());

        assertThat(cuenta(yo)).isEqualTo(300);
        assertThat(titled("nuevo")).isEqualTo(1);
        assertThat(titled("aviso 6")).as("se van los seis más antiguos").isZero();
        assertThat(titled("aviso 7")).isEqualTo(1);
        assertThat(cuenta(other)).isEqualTo(305);
    }

    /** Una solicitud de contacto abierta es trabajo del personal: borrarla sería perder a un cliente. */
    @Test
    void anUnresolvedContactRequestIsNotDeletedForBeingOld() {
        seed(yo, 302);
        jdbcTemplate.update("UPDATE notification SET event_type = 'CONTACT_REQUEST', status = 'OPEN'"
                + " WHERE user_id = ? AND title = 'aviso 1'", yo);
        jdbcTemplate.update("UPDATE notification SET event_type = 'CONTACT_REQUEST', status = 'RESOLVED'"
                + " WHERE user_id = ? AND title = 'aviso 2'", yo);

        store("ORDER_PAID", Map.of());

        assertThat(titled("aviso 1")).isEqualTo(1);
        assertThat(titled("aviso 2")).isZero();
        assertThat(cuenta(yo)).isEqualTo(301);
    }

    @Test
    void theInboxIsReadInTheRequestLanguageNotTheStoredOne() {
        store("ORDER_PAID", Map.of("orderNumber", "NX-1"));

        for (String lang : new String[]{"es", "de", "zh"}) {
            client.get().uri("/api/me/notifications").header("X-Lang", lang)
                    .header("Authorization", "Bearer " + jwt.userToken(yo, "yo@test", "USER")).exchange().expectStatus()
                    .isOk().expectBody().jsonPath("$[0].title").isEqualTo(OrderEmailLabel.PAID_TITLE.of(lang));
        }
    }
}
