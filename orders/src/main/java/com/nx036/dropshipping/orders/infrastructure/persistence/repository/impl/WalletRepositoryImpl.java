package com.nx036.dropshipping.orders.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.model.Wallet;
import com.nx036.dropshipping.orders.domain.repository.WalletRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.WalletEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.mapper.WalletEntityMapper;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.WalletJpaRepositoryAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link WalletRepository} domain port on
 * top of Spring Data JPA. Owns the persistence-only concern the domain model
 * abstracts away: resolving the managed {@code user} relation from the flattened
 * {@code userId} on save/update. The legacy Spring Data {@code UserRepository} is
 * reused as a read-only collaborator to fetch the managed user.
 */
@Repository
@RequiredArgsConstructor
public class WalletRepositoryImpl implements WalletRepository {

    private final WalletEntityMapper walletEntityMapper;
    private final WalletJpaRepositoryAdapter walletJpaRepositoryAdapter;
    private final UserRepository userRepository;

    @Override
    public Wallet save(Wallet model) {
        WalletEntity entity = resolveEntity(model);
        applyModel(entity, model);
        WalletEntity saved = walletJpaRepositoryAdapter.save(entity);
        return walletEntityMapper.toDomain(saved);
    }

    @Override
    public List<Wallet> findAll() {
        return walletEntityMapper.toDomainList(walletJpaRepositoryAdapter.findAll());
    }

    @Override
    public Optional<Wallet> findByUserId(UUID userId) {
        return walletJpaRepositoryAdapter.findByUser_Id(userId).map(walletEntityMapper::toDomain);
    }

    @Override
    public Optional<Wallet> findByUserIdForUpdate(UUID userId) {
        return walletJpaRepositoryAdapter.findByUser_IdForUpdate(userId).map(walletEntityMapper::toDomain);
    }

    @Override
    public boolean applyBalanceDelta(UUID userId, long delta) {
        return walletJpaRepositoryAdapter.applyBalanceDelta(userId, delta) == 1;
    }

    @Override
    public long currentBalanceCents(UUID userId) {
        return walletJpaRepositoryAdapter.currentBalance(userId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.WALLET_NOT_FOUND));
    }

    @Override
    public Wallet update(Wallet model) {
        return this.save(model);
    }

    @Override
    public Wallet getById(UUID id) {
        return walletJpaRepositoryAdapter.findById(id).map(walletEntityMapper::toDomain).orElse(null);
    }

    @Override
    public void delete(UUID id) {
        walletJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return walletJpaRepositoryAdapter.existsById(id);
    }

    /** Loads the managed entity for an existing id, or starts a fresh one for inserts. */
    private WalletEntity resolveEntity(Wallet model) {
        if (model.getId() != null) {
            return walletJpaRepositoryAdapter.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(OrderErrorCode.WALLET_NOT_FOUND));
        }
        return new WalletEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving the managed user relation. */
    private void applyModel(WalletEntity entity, Wallet model) {
        // Campos escalares vía MapStruct; la relación gestionada user se resuelve abajo
        // porque requiere un lookup de repositorio desde el userId aplanado.
        walletEntityMapper.updateEntity(entity, model);
        entity.setUser(resolveUser(model.getUserId()));
    }

    /** Resolves the owning user from its id, failing if it does not exist. */
    private UserEntity resolveUser(UUID userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
    }
}
