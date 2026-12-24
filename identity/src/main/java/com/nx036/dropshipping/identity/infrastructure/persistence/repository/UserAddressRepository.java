package com.nx036.dropshipping.identity.infrastructure.persistence.repository;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserAddressEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface UserAddressRepository extends JpaRepository<UserAddressEntity, UUID> {
    List<UserAddressEntity> findByUser_IdOrderByIsDefaultDescCreatedAtDesc(UUID userId);
}
