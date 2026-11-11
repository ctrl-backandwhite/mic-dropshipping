package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Tarifa guardada por <b>transportista</b>, canal, país y tramo de peso.
 *
 * <p>El transportista entra en todas las búsquedas desde la migración v183. Antes la fila se
 * identificaba por (canal, país), y eso solo funcionaba porque había un único transportista: los
 * códigos de canal de dos transportistas no se parecen en nada y, si coincidieran, nadie podría
 * distinguirlos mirando la fila.
 */
public interface CarrierRateRepository extends JpaRepository<CarrierRateEntity, UUID> {

    List<CarrierRateEntity> findByActivoTrue();

    Optional<CarrierRateEntity> findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos(
            String carrier, String channelCode, String countryCode, int hastaGramos);

    List<CarrierRateEntity> findAllByOrderByCarrierAscCountryCodeAscChannelCodeAscHastaGramosAsc();

    /** Todos los tramos de un canal de un transportista en un destino, para reemplazar el juego entero. */
    List<CarrierRateEntity> findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(String carrier,
            String channelCode, String countryCode);
}
