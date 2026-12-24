package com.nx036.dropshipping.shipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelLimitEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Límites de bulto por <b>transportista</b>, canal y país: peso máximo, divisor volumétrico, mínimo
 * facturable y medidas.
 *
 * <p>El transportista entra en la clave desde la migración v183, por el mismo motivo que en la tarifa:
 * un canal de 4PX y uno de YunExpress con el mismo código se pisarían en silencio, y lo que se pisa
 * aquí decide en cuántos bultos se parte un pedido — y cada bulto son 3 EUR de arancel en la UE.
 */
public interface CarrierChannelLimitRepository extends JpaRepository<CarrierChannelLimitEntity, UUID> {

    Optional<CarrierChannelLimitEntity> findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(
            String carrier, String channelCode, String countryCode);

    List<CarrierChannelLimitEntity> findAllByOrderByCarrierAscChannelCodeAscCountryCodeAsc();
}
