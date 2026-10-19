package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Spring Data repo de la tarifa del transportista por canal, país y tramo de peso. */
public interface CarrierRateRepository extends JpaRepository<CarrierRateEntity, UUID> {

    List<CarrierRateEntity> findByActivoTrue();

    Optional<CarrierRateEntity> findByChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos(String channelCode,
            String countryCode, int hastaGramos);

    List<CarrierRateEntity> findAllByOrderByCountryCodeAscChannelCodeAscHastaGramosAsc();

    /** Todos los tramos de un canal en un destino, para poder reemplazar el juego entero. */
    List<CarrierRateEntity> findByChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(String channelCode, String countryCode);
}
