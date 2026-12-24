package com.nx036.dropshipping.identity.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.mapper.UserEntityMapper;
import com.nx036.dropshipping.identity.infrastructure.persistence.mapper.UserEntityMapperImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reglas del adaptador {@link UserRepositoryImpl}: qué se conserva al guardar sobre una entidad ya
 * gestionada (auditoría, marketingOptOut) y qué se copia siempre a mano (credenciales y rol), más el
 * orden del listado de admin.
 *
 * <p>Se usa el mapper de MapStruct REAL: el valor de estos tests está justamente en comprobar qué
 * campos deja intactos el auto-mapeo, y un mapper simulado no probaría nada de eso.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov02UserRepositoryImplTest {

    @Mock
    private com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository userJpaRepository;

    private UserRepositoryImpl repository;

    @BeforeEach
    void setUp() {
        UserEntityMapper mapper = new UserEntityMapperImpl();
        repository = new UserRepositoryImpl(mapper, userJpaRepository);
    }

    private static User model(UUID id, String email) {
        return User.builder().id(id).email(email).role(UserRole.USER).active(true).passwordHash("$2a$10$hash")
                .displayName("Ana").build();
    }

    @Test
    void savingANewUserCreatesAnEntityFromScratch() {
        when(userJpaRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        User saved = repository.save(model(null, "nuevo@nx.com"));

        assertThat(saved.getEmail()).isEqualTo("nuevo@nx.com");
        assertThat(saved.getRole()).isEqualTo(UserRole.USER);
        // Un alta no debe consultar la BD buscando una entidad que todavía no existe.
        verify(userJpaRepository, never()).findById(any());
    }

    @Test
    void savingAUserWithUnknownIdFailsInsteadOfInsertingItAgain() {
        // Si el id llega de fuera y ya no está en BD, insertar en silencio duplicaría cuentas borradas.
        UUID id = UUID.randomUUID();
        when(userJpaRepository.findById(id)).thenReturn(Optional.empty());
        User user = model(id, "fantasma@nx.com");

        assertThatThrownBy(() -> repository.save(user)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void savingAnExistingUserKeepsAuditAndMarketingPreference() {
        UUID id = UUID.randomUUID();
        Instant created = Instant.parse("2024-01-01T00:00:00Z");
        UserEntity managed = new UserEntity();
        managed.setId(id);
        managed.setEmail("viejo@nx.com");
        managed.setCreatedAt(created);
        managed.setCreatedBy("registro");
        managed.setMarketingOptOut(true);
        when(userJpaRepository.findById(id)).thenReturn(Optional.of(managed));
        when(userJpaRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        repository.save(model(id, "nuevo@nx.com"));

        assertThat(managed.getEmail()).isEqualTo("nuevo@nx.com");
        assertThat(managed.getCreatedAt()).isEqualTo(created);
        assertThat(managed.getCreatedBy()).isEqualTo("registro");
        // La baja de los correos de campaña la gestiona su propio flujo: editar el perfil no la revierte.
        assertThat(managed.isMarketingOptOut()).isTrue();
    }

    @Test
    void savingAlwaysCopiesCredentialAndRoleBecauseAutoMappingSkipsThem() {
        UUID id = UUID.randomUUID();
        UserEntity managed = new UserEntity();
        managed.setId(id);
        managed.setPasswordHash("hash-viejo");
        managed.setRole(UserRole.USER);
        when(userJpaRepository.findById(id)).thenReturn(Optional.of(managed));
        when(userJpaRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        User promoted = model(id, "admin@nx.com").withRole(UserRole.ADMIN).withPasswordHash("hash-nuevo");
        repository.save(promoted);

        assertThat(managed.getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(managed.getPasswordHash()).isEqualTo("hash-nuevo");
    }

    @Test
    void updatingIsTheSamePathAsSaving() {
        UUID id = UUID.randomUUID();
        UserEntity managed = new UserEntity();
        managed.setId(id);
        when(userJpaRepository.findById(id)).thenReturn(Optional.of(managed));
        when(userJpaRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        User updated = repository.update(model(id, "update@nx.com"));

        assertThat(updated.getEmail()).isEqualTo("update@nx.com");
        verify(userJpaRepository).findById(id);
    }

    @Test
    void adminListingReturnsNewestFirstAndUndatedLast() {
        UserEntity oldOne = new UserEntity();
        oldOne.setId(UUID.randomUUID());
        oldOne.setEmail("viejo@nx.com");
        oldOne.setCreatedAt(Instant.parse("2023-01-01T00:00:00Z"));
        UserEntity newOne = new UserEntity();
        newOne.setId(UUID.randomUUID());
        newOne.setEmail("nuevo@nx.com");
        newOne.setCreatedAt(Instant.parse("2025-01-01T00:00:00Z"));
        UserEntity noDate = new UserEntity();
        noDate.setId(UUID.randomUUID());
        noDate.setEmail("sinfecha@nx.com");
        when(userJpaRepository.findAll()).thenReturn(List.of(oldOne, noDate, newOne));

        List<User> allOnes = repository.findAll();

        assertThat(allOnes).extracting(User::getEmail).containsExactly("nuevo@nx.com", "viejo@nx.com",
                "sinfecha@nx.com");
    }

    @Test
    void getByIdReturnsNullWhenMissingInsteadOfThrowing() {
        // Contrato del puerto: quien llama decide si un usuario ausente es error (login) o no (limpiezas).
        UUID id = UUID.randomUUID();
        when(userJpaRepository.findById(id)).thenReturn(Optional.empty());

        assertThat(repository.getById(id)).isNull();
    }

    @Test
    void findByEmailReturnsEmptyWhenThereIsNoMatch() {
        when(userJpaRepository.findByEmail("nadie@nx.com")).thenReturn(Optional.empty());

        assertThat(repository.findByEmail("nadie@nx.com")).isEmpty();
    }

    @Test
    void findByEmailMapsToTheDomainModel() {
        UserEntity entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail("ana@nx.com");
        entity.setRole(UserRole.ADMIN);
        when(userJpaRepository.findByEmail("ana@nx.com")).thenReturn(Optional.of(entity));

        Optional<User> found = repository.findByEmail("ana@nx.com");

        assertThat(found).isPresent();
        assertThat(found.get().getRole()).isEqualTo(UserRole.ADMIN);
    }

    @Test
    void existenceAndDeletionDelegateToTheJpaRepository() {
        UUID id = UUID.randomUUID();
        when(userJpaRepository.existsByEmail("ana@nx.com")).thenReturn(true);
        when(userJpaRepository.existsById(id)).thenReturn(true);

        assertThat(repository.existsByEmail("ana@nx.com")).isTrue();
        assertThat(repository.existsById(id)).isTrue();
        repository.delete(id);
        verify(userJpaRepository).deleteById(id);
    }
}
