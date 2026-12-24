package com.nx036.dropshipping.extras.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.domain.model.IntelligenceAlert;
import com.nx036.dropshipping.extras.infrastructure.persistence.entity.IntelligenceAlertEntity;
import com.nx036.dropshipping.extras.infrastructure.persistence.mapper.IntelligenceAlertEntityMapper;
import com.nx036.dropshipping.extras.infrastructure.persistence.repository.IntelligenceAlertJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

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
 * Adaptador de persistencia de las alertas de inteligencia: resuelve contra la base de datos las
 * relaciones que el modelo de dominio lleva aplanadas (el dueño y la categoría, por id).
 *
 * <p>Asimetría deliberada: el DUEÑO es obligatorio (sin él la alerta no se puede guardar), mientras que
 * una categoría que ya no existe se tolera y se deja a nulo — la alerta sigue sirviendo sin ella.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov09IntelligenceAlertRepositoryImplTest {

    @Mock
    IntelligenceAlertEntityMapper intelligenceAlertEntityMapper;
    @Mock
    IntelligenceAlertJpaRepositoryAdapter intelligenceAlertJpaRepositoryAdapter;
    @Mock
    UserRepository userRepository;
    @Mock
    CategoryRepository categoryRepository;
    @InjectMocks
    IntelligenceAlertRepositoryImpl subject;

    private final UUID alertId = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private final UUID userId = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private final UUID categoryId = UUID.fromString("77777777-7777-7777-7777-777777777777");

    private IntelligenceAlert model(UUID id, UUID userId, UUID categoryId) {
        return IntelligenceAlert.builder().id(id).userId(userId).categoryId(categoryId).keyword("bolso")
                .channel("EMAIL").active(true).build();
    }

    private IntelligenceAlertEntity guardada() {
        ArgumentCaptor<IntelligenceAlertEntity> captor = ArgumentCaptor.forClass(IntelligenceAlertEntity.class);
        verify(intelligenceAlertJpaRepositoryAdapter).save(captor.capture());
        return captor.getValue();
    }

    private void userExists(UserEntity user) {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
    }

    // ---------------------------------------------------------------- dueño de la alerta

    @Test
    void theAlertIsSavedUnderTheUserResolvedByItsIdentifier() {
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);
        when(categoryRepository.findById(categoryId)).thenReturn(Optional.empty());

        subject.save(model(null, userId, categoryId));

        assertThat(guardada().getUser()).isSameAs(user);
    }

    @Test
    void anAlertOfAnUnknownUserIsNotSaved() {
        // Guardarla sin dueño reventaría más tarde contra la columna NOT NULL, lejos de la causa.
        when(userRepository.findById(userId)).thenReturn(Optional.empty());
        IntelligenceAlert model = model(null, userId, null);

        assertThatThrownBy(() -> subject.save(model)).isInstanceOf(NotFoundException.class);

        verify(intelligenceAlertJpaRepositoryAdapter, never()).save(any());
    }

    @Test
    void withoutUserIdentifierTheAlertHasNoOwnerAndNothingIsQueried() {
        subject.save(model(null, null, null));

        assertThat(guardada().getUser()).isNull();
        verify(userRepository, never()).findById(any());
    }

    // ---------------------------------------------------------------- categoría opcional

    @Test
    void aCategoryThatNoLongerExistsIsToleratedAndTheAlertIsSavedWithoutIt() {
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);
        when(categoryRepository.findById(categoryId)).thenReturn(Optional.empty());

        subject.save(model(null, userId, categoryId));

        assertThat(guardada().getCategory()).isNull();
    }

    @Test
    void theCategoryIsResolvedWhenItExists() {
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);
        CategoryEntity category = new CategoryEntity();
        category.setId(categoryId);
        when(categoryRepository.findById(categoryId)).thenReturn(Optional.of(category));

        subject.save(model(null, userId, categoryId));

        assertThat(guardada().getCategory()).isSameAs(category);
    }

    @Test
    void withoutCategoryTheCatalogIsNotEvenQueried() {
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);

        subject.save(model(null, userId, null));

        assertThat(guardada().getCategory()).isNull();
        verify(categoryRepository, never()).findById(any());
    }

    // ---------------------------------------------------------------- entidad gestionada

    @Test
    void editingAnExistingAlertReusesTheManagedRow() {
        // Reutilizar la entidad gestionada es lo que hace que sea un UPDATE y no un INSERT duplicado.
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);
        IntelligenceAlertEntity managed = new IntelligenceAlertEntity();
        managed.setId(alertId);
        when(intelligenceAlertJpaRepositoryAdapter.findById(alertId)).thenReturn(Optional.of(managed));

        subject.save(model(alertId, userId, null));

        assertThat(guardada()).isSameAs(managed);
    }

    @Test
    void anAlertWhoseIdentifierNoLongerExistsIsNotRecreated() {
        // Antes se caía a una entidad limpia: editar una alerta borrada entre medias la RECREABA con otro
        // id, así que el usuario acababa con una copia que ya no era la que tenía delante.
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);
        when(intelligenceAlertJpaRepositoryAdapter.findById(alertId)).thenReturn(Optional.empty());

        IntelligenceAlert model = model(alertId, userId, null);
        assertThatThrownBy(() -> subject.save(model)).isInstanceOf(NotFoundException.class);

        verify(intelligenceAlertJpaRepositoryAdapter, never()).save(any());
    }

    @Test
    void updatingIsExactlyTheSameAsSaving() {
        UserEntity user = new UserEntity();
        user.setId(userId);
        userExists(user);
        IntelligenceAlertEntity managed = new IntelligenceAlertEntity();
        managed.setId(alertId);
        when(intelligenceAlertJpaRepositoryAdapter.findById(alertId)).thenReturn(Optional.of(managed));

        subject.update(model(alertId, userId, null));

        assertThat(guardada()).isSameAs(managed);
    }

    // ---------------------------------------------------------------- lecturas

    @Test
    void theActiveAlertListIsRequestedOnlyForThatUser() {
        // Devolver las de otro usuario filtraría qué vigila la competencia.
        IntelligenceAlertEntity entity = new IntelligenceAlertEntity();
        when(intelligenceAlertJpaRepositoryAdapter.findByUser_IdAndActiveTrue(userId)).thenReturn(List.of(entity));
        IntelligenceAlert expected = model(alertId, userId, null);
        when(intelligenceAlertEntityMapper.toDomainList(List.of(entity))).thenReturn(List.of(expected));

        assertThat(subject.findActiveByUser(userId)).containsExactly(expected);
    }

    @Test
    void theFullListDelegatesToTheAdapter() {
        when(intelligenceAlertJpaRepositoryAdapter.findAll()).thenReturn(List.of());
        when(intelligenceAlertEntityMapper.toDomainList(List.of())).thenReturn(List.of());

        assertThat(subject.findAll()).isEmpty();
    }

    @Test
    void requestingAnUnknownAlertReturnsNullWithoutCrashing() {
        when(intelligenceAlertJpaRepositoryAdapter.findById(alertId)).thenReturn(Optional.empty());

        assertThat(subject.getById(alertId)).isNull();
    }

    @Test
    void deleteAndExistenceCheckDelegateToTheAdapter() {
        when(intelligenceAlertJpaRepositoryAdapter.existsById(alertId)).thenReturn(true);

        subject.delete(alertId);

        assertThat(subject.existsById(alertId)).isTrue();
        verify(intelligenceAlertJpaRepositoryAdapter).deleteById(alertId);
    }
}
