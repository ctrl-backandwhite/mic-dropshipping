package com.nx036.dropshipping.shipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Qué mercancía admite cada línea de cada transportista. */
public interface CarrierChannelRuleRepository extends JpaRepository<CarrierChannelRuleEntity, UUID> {

    Optional<CarrierChannelRuleEntity> findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(String carrier,
            String channelCode);

    List<CarrierChannelRuleEntity> findAllByOrderByCarrierAscChannelCodeAsc();
}
