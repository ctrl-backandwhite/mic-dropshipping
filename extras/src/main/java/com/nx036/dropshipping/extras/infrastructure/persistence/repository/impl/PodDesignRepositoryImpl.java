package com.nx036.dropshipping.extras.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.domain.model.PodDesign;
import com.nx036.dropshipping.extras.domain.repository.PodDesignRepository;
import com.nx036.dropshipping.extras.infrastructure.persistence.entity.PodDesignEntity;
import com.nx036.dropshipping.extras.infrastructure.persistence.mapper.PodDesignEntityMapper;
import com.nx036.dropshipping.extras.infrastructure.persistence.repository.PodDesignJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link PodDesignRepository} domain port
 * on top of Spring Data JPA. Owns the persistence-only concerns the domain model
 * abstracts away: resolving the {@code user} and {@code product} relations from
 * the flattened {@code userId} / {@code productId}. {@code findByUserId} preserves
 * the legacy ordering (newest first).
 */
@Repository
@RequiredArgsConstructor
public class PodDesignRepositoryImpl implements PodDesignRepository {

    private final PodDesignEntityMapper podDesignEntityMapper;
    private final PodDesignJpaRepositoryAdapter podDesignJpaRepositoryAdapter;
    private final UserRepository userRepository;
    private final ProductRepository productRepository;

    @Override
    public PodDesign save(PodDesign model) {
        PodDesignEntity entity = podDesignEntityMapper.toEntity(model);
        entity.setUser(userRepository.findById(model.getUserId())
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND)));
        entity.setProduct(productRepository.findById(model.getProductId())
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND)));
        PodDesignEntity saved = podDesignJpaRepositoryAdapter.save(entity);
        return podDesignEntityMapper.toDomain(saved);
    }

    /**
     * Actualiza un diseño existente. Sin este método se caía al {@code default} de
     * {@link com.nx036.dropshipping.common.domain.repository.BaseRepository}, que devuelve {@code null}
     * SIN escribir nada: guardar los cambios de un diseño no persistía y el caso de uso devolvía null.
     * La entidad ya lleva id, así que {@code save} de JPA hace merge.
     */
    @Override
    public PodDesign update(PodDesign model) {
        return save(model);
    }

    @Override
    public List<PodDesign> findByUserId(UUID userId) {
        return podDesignEntityMapper
                .toDomainList(podDesignJpaRepositoryAdapter.findByUser_IdOrderByCreatedAtDesc(userId));
    }

    @Override
    public PodDesign getById(UUID id) {
        return podDesignJpaRepositoryAdapter.findById(id).map(podDesignEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        podDesignJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return podDesignJpaRepositoryAdapter.existsById(id);
    }
}
