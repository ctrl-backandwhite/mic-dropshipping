package com.nx036.dropshipping.extras.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.domain.enums.ExtrasErrorCode;
import com.nx036.dropshipping.extras.domain.model.IntelligenceAlert;
import com.nx036.dropshipping.extras.domain.repository.IntelligenceAlertRepository;
import com.nx036.dropshipping.extras.infrastructure.persistence.entity.IntelligenceAlertEntity;
import com.nx036.dropshipping.extras.infrastructure.persistence.mapper.IntelligenceAlertEntityMapper;
import com.nx036.dropshipping.extras.infrastructure.persistence.repository.IntelligenceAlertJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link IntelligenceAlertRepository}
 * domain port on top of Spring Data JPA. Owns the persistence-only concerns the
 * domain model abstracts away: resolving the required {@code user} owner and the
 * optional {@code category} relation from their flattened ids. A missing category
 * is tolerated (left null), preserving the legacy controller behaviour.
 */
@Repository
@RequiredArgsConstructor
public class IntelligenceAlertRepositoryImpl implements IntelligenceAlertRepository {

    private final IntelligenceAlertEntityMapper intelligenceAlertEntityMapper;
    private final IntelligenceAlertJpaRepositoryAdapter intelligenceAlertJpaRepositoryAdapter;
    private final UserRepository userRepository;
    private final CategoryRepository categoryRepository;

    @Override
    public IntelligenceAlert save(IntelligenceAlert model) {
        IntelligenceAlertEntity entity = resolveEntity(model);
        applyModel(entity, model);
        IntelligenceAlertEntity saved = intelligenceAlertJpaRepositoryAdapter.save(entity);
        return intelligenceAlertEntityMapper.toDomain(saved);
    }

    @Override
    public List<IntelligenceAlert> findAll() {
        return intelligenceAlertEntityMapper.toDomainList(intelligenceAlertJpaRepositoryAdapter.findAll());
    }

    @Override
    public List<IntelligenceAlert> findActiveByUser(UUID userId) {
        return intelligenceAlertEntityMapper
                .toDomainList(intelligenceAlertJpaRepositoryAdapter.findByUser_IdAndActiveTrue(userId));
    }

    @Override
    public IntelligenceAlert update(IntelligenceAlert model) {
        return this.save(model);
    }

    @Override
    public IntelligenceAlert getById(UUID id) {
        return intelligenceAlertJpaRepositoryAdapter.findById(id).map(intelligenceAlertEntityMapper::toDomain)
                .orElse(null);
    }

    @Override
    public void delete(UUID id) {
        intelligenceAlertJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return intelligenceAlertJpaRepositoryAdapter.existsById(id);
    }

    /**
     * Loads the managed entity for an existing id, or starts a fresh one for inserts.
     *
     * <p>Un id que ya no existe es un error, no un alta: antes se caía a una entidad nueva y guardar
     * una alerta borrada entre medias la RECREABA con otro id, así que el usuario editaba una alerta
     * y acababa con una copia que ya no era la que tenía en pantalla. Es lo que hace también
     * CategoryRepositoryImpl.
     */
    private IntelligenceAlertEntity resolveEntity(IntelligenceAlert model) {
        if (model.getId() != null) {
            return intelligenceAlertJpaRepositoryAdapter.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(ExtrasErrorCode.INTELLIGENCE_ALERT_NOT_FOUND));
        }
        return new IntelligenceAlertEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving user and category. */
    private void applyModel(IntelligenceAlertEntity entity, IntelligenceAlert model) {
        // Campos escalares vía MapStruct; las relaciones gestionadas (user, category) se resuelven
        // abajo porque requieren lookups de repositorio.
        intelligenceAlertEntityMapper.updateEntity(entity, model);
        entity.setUser(resolveUser(model.getUserId()));
        entity.setCategory(resolveCategory(model.getCategoryId()));
    }

    /** Resolves the alert owner from its id (required by the entity). */
    private UserEntity resolveUser(UUID userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
    }

    /** Resolves the optional category from its id; a missing category is left null. */
    private CategoryEntity resolveCategory(UUID categoryId) {
        if (categoryId == null) {
            return null;
        }
        return categoryRepository.findById(categoryId).orElse(null);
    }
}
