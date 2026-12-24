package com.nx036.dropshipping.shipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Lo que cada transportista acepta en cada país. */
public interface CarrierDestinationTermsRepository extends JpaRepository<CarrierDestinationTermsEntity, UUID> {

    Optional<CarrierDestinationTermsEntity> findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(
            String carrier, String channelCode, String countryCode);

    List<CarrierDestinationTermsEntity> findAllByOrderByCarrierAscCountryCodeAscChannelCodeAsc();
}
