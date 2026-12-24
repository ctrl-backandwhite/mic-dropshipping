package com.nx036.dropshipping.extras.api.controller;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.infrastructure.persistence.entity.MentorProfileEntity;
import com.nx036.dropshipping.extras.infrastructure.persistence.repository.MentorProfileJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CRUD de mentores del panel de administración.
 *
 * <p>Un mentor SIEMPRE cuelga de un usuario existente (columna obligatoria) y siempre tiene titular: son
 * las dos condiciones que, si se saltan, dejan filas que el escaparate no puede pintar. El resto de
 * campos son opcionales y el alta debe distinguir "no lo mandes" de "bórralo".
 */
class Cov08AdminMentorsControllerTest {

    private MentorProfileJpaRepositoryAdapter repository;
    private UserRepository userRepository;
    private AdminMentorsController controller;

    @BeforeEach
    void setUp() {
        repository = mock(MentorProfileJpaRepositoryAdapter.class);
        userRepository = mock(UserRepository.class);
        controller = new AdminMentorsController(repository, userRepository);
        when(repository.save(any(MentorProfileEntity.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static UserEntity user(String email, String displayName) {
        UserEntity u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setEmail(email);
        u.setDisplayName(displayName);
        return u;
    }

    private Map<String, Object> validCreation() {
        Map<String, Object> body = new HashMap<>();
        body.put("userEmail", " mentor@nx.local ");
        body.put("headline", "Experta en dropshipping");
        return body;
    }

    private void userExists(String email, UserEntity user) {
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
    }

    // ─────────────────────── alta ───────────────────────

    @Test
    void withoutUserEmailAMentorCannotBeCreated() {
        Map<String, Object> withoutEmail = new HashMap<>();
        withoutEmail.put("headline", "Experta");

        assertThatThrownBy(() -> controller.create(withoutEmail)).isInstanceOf(BusinessException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void aBlankEmailIsNotValidEither() {
        Map<String, Object> body = new HashMap<>();
        body.put("userEmail", "   ");

        assertThatThrownBy(() -> controller.create(body)).isInstanceOf(BusinessException.class);
    }

    @Test
    void aMentorForAnUnknownUserCannotBeCreated() {
        // La FK es obligatoria: un mentor huérfano no se puede guardar y el error debe salir aquí, no
        // como violación de integridad en el commit.
        Map<String, Object> body = validCreation();
        when(userRepository.findByEmail("mentor@nx.local")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.create(body)).isInstanceOf(BusinessException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void aMentorWithoutOwnerIsNotSaved() {
        Map<String, Object> body = new HashMap<>();
        body.put("userEmail", "mentor@nx.local");
        userExists("mentor@nx.local", user("mentor@nx.local", "Marta"));

        assertThatThrownBy(() -> controller.create(body)).isInstanceOf(BusinessException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void creationNormalizesListsRateAndStatus() {
        Map<String, Object> body = validCreation();
        body.put("expertise", List.of(" SEO ", "", "  ", "Ads"));
        body.put("languages", List.of("es", " en "));
        body.put("hourlyRateUsd", 49.99);
        body.put("active", "false");
        userExists("mentor@nx.local", user("mentor@nx.local", "Marta"));

        Map<String, Object> created = controller.create(body).getBody();

        assertThat(created).containsEntry("expertise", List.of("SEO", "Ads"))
                .containsEntry("languages", List.of("es", "en")).containsEntry("hourlyRateUsd", 49.99)
                .containsEntry("active", false).containsEntry("name", "Marta");
    }

    @Test
    void theRateCanAlsoBeSentAlreadyInCents() {
        // El panel manda euros/dólares con decimales; las importaciones antiguas mandan céntimos enteros.
        Map<String, Object> body = validCreation();
        body.put("hourlyRateUsdCents", 3500);
        userExists("mentor@nx.local", user("mentor@nx.local", "Marta"));

        assertThat(controller.create(body).getBody()).containsEntry("hourlyRateUsd", 35.0);
    }

    // ─────────────────────── edición ───────────────────────

    @Test
    void editingAnUnknownMentorReturnsNotFound() {
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(Optional.empty());
        Map<String, Object> body = new HashMap<>();

        assertThatThrownBy(() -> controller.update(id, body)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void whatDoesNotTravelInTheBodyIsNotErased() {
        // Una edición parcial (solo el titular) no puede vaciar la biografía ni la zona horaria.
        UUID id = UUID.randomUUID();
        MentorProfileEntity existing = new MentorProfileEntity();
        existing.setId(id);
        existing.setUser(user("mentor@nx.local", "Marta"));
        existing.setHeadline("Antiguo");
        existing.setBio("Biografía larga");
        existing.setTimezone("Europe/Madrid");
        when(repository.findById(id)).thenReturn(Optional.of(existing));
        Map<String, Object> body = new HashMap<>();
        body.put("headline", "Nuevo titular");

        Map<String, Object> updated = controller.update(id, body).getBody();

        assertThat(updated).containsEntry("headline", "Nuevo titular").containsEntry("bio", "Biografía larga")
                .containsEntry("timezone", "Europe/Madrid");
    }

    @Test
    void sendingTheFieldBlankDoesEraseIt() {
        // Distinguir "ausente" de "vacío" es lo que permite al admin quitar una biografía.
        UUID id = UUID.randomUUID();
        MentorProfileEntity existing = new MentorProfileEntity();
        existing.setId(id);
        existing.setUser(user("mentor@nx.local", "Marta"));
        existing.setBio("Biografía larga");
        existing.setTimezone("Europe/Madrid");
        when(repository.findById(id)).thenReturn(Optional.of(existing));
        Map<String, Object> body = new HashMap<>();
        body.put("bio", "   ");
        body.put("timezone", null);

        Map<String, Object> updated = controller.update(id, body).getBody();

        assertThat(updated).containsEntry("bio", "").containsEntry("timezone", "");
        assertThat(existing.getBio()).isNull();
        assertThat(existing.getTimezone()).isNull();
    }

    // ─────────────────────── proyección al panel ───────────────────────

    @Test
    void withoutDisplayNameTheEmailIsShownAsIdentifier() {
        MentorProfileEntity mentor = new MentorProfileEntity();
        mentor.setUser(user("mentor@nx.local", null));
        mentor.setHeadline("Experta");
        when(repository.findAll()).thenReturn(List.of(mentor));

        assertThat(controller.list().get(0)).containsEntry("name", "mentor@nx.local");
    }

    @Test
    void anOrphanProfileComesOutWithEmptyFieldsNotNulls() {
        // El front pinta estos campos sin comprobar nulos; un mentor sin usuario (histórico) reventaría
        // el listado entero del panel.
        MentorProfileEntity orphan = new MentorProfileEntity();
        when(repository.findAll()).thenReturn(List.of(orphan));

        Map<String, Object> fila = controller.list().get(0);

        assertThat(fila).containsEntry("name", "").containsEntry("userEmail", null).containsEntry("headline", "")
                .containsEntry("bio", "").containsEntry("timezone", "").containsEntry("expertise", List.of())
                .containsEntry("languages", List.of());
    }

    @Test
    void deletingAMentorRespondsNoContent() {
        UUID id = UUID.randomUUID();

        assertThat(controller.delete(id).getStatusCode().value()).isEqualTo(204);
        verify(repository).deleteById(id);
    }
}
