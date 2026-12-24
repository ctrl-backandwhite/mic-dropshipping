package com.nx036.dropshipping.identity.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.domain.model.UserAddress;
import com.nx036.dropshipping.identity.domain.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserAddressEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.mapper.UserAddressEntityMapper;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressJpaRepositoryAdapter;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link UserAddressRepository} domain port
 * on top of Spring Data JPA. {@code findByUserId} preserves the legacy contract of
 * the "my addresses" list (default first, then newest). The owning {@code user}
 * relation is resolved here from the model's {@code userId}.
 */
@Repository
@RequiredArgsConstructor
public class UserAddressRepositoryImpl implements UserAddressRepository {

    private final UserAddressEntityMapper userAddressEntityMapper;
    private final UserAddressJpaRepositoryAdapter userAddressJpaRepositoryAdapter;
    private final UserRepository userRepository;

    @Override
    public UserAddress save(UserAddress model) {
        UserAddressEntity entity = userAddressEntityMapper.toEntity(model);
        UserEntity user = userRepository.findById(model.getUserId())
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
        entity.setUser(user);
        return userAddressEntityMapper.toDomain(userAddressJpaRepositoryAdapter.save(entity));
    }

    @Override
    public List<UserAddress> findByUserId(UUID userId) {
        return userAddressEntityMapper
                .toDomainList(userAddressJpaRepositoryAdapter.findByUser_IdOrderByIsDefaultDescCreatedAtDesc(userId));
    }

    @Override
    public UserAddress update(UserAddress model) {
        return this.save(model);
    }

    @Override
    public UserAddress getById(UUID id) {
        return userAddressJpaRepositoryAdapter.findById(id).map(userAddressEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        userAddressJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return userAddressJpaRepositoryAdapter.existsById(id);
    }
}
