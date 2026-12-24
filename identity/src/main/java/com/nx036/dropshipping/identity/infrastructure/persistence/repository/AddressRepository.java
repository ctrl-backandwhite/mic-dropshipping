package com.nx036.dropshipping.identity.infrastructure.persistence.repository;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.AddressEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface AddressRepository extends JpaRepository<AddressEntity, UUID> {
}
