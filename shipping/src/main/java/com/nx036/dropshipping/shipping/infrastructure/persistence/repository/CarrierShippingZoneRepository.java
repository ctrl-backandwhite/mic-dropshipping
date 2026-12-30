package com.nx036.dropshipping.shipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Cobertura de envío por transportista y país: a dónde llega cada uno, con su tarifa de reserva y su
 * plazo.
 *
 * <p><b>Toda consulta lleva el transportista.</b> Las que no lo llevaban cuando la tabla era global
 * devolvían la cobertura de «la plataforma», que con dos transportistas no significa nada: un destino
 * que solo sirve uno no lo sirve el otro. La única que sigue siendo global es
 * {@link #findByEnabledTrueOrderByCountryNameAsc()}, y es a propósito —ver su javadoc—.
 */
public interface CarrierShippingZoneRepository extends JpaRepository<CarrierShippingZoneEntity, UUID> {

    /** La cobertura de ESE transportista para ese país, esté habilitada o no. */
    Optional<CarrierShippingZoneEntity> findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(String carrier,
            String countryCode);

    /** Los destinos habilitados de ESE transportista, ordenados por nombre. */
    List<CarrierShippingZoneEntity> findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(String carrier);

    /**
     * Todos los destinos habilitados, de cualquier transportista.
     *
     * <p>Solo para el panel, donde lo que se quiere ver es la tabla entera. <b>No sirve para decidir si
     * se puede enviar a un país</b>: para eso hay que preguntar por transportista, porque un destino
     * presente aquí puede ser de otro y el pedido saldría por quien no llega.
     */
    List<CarrierShippingZoneEntity> findByEnabledTrueOrderByCountryNameAsc();

    /** La tabla entera para el panel, incluidos los destinos apagados. */
    List<CarrierShippingZoneEntity> findAllByOrderByCarrierAscCountryNameAsc();

    /** El menor peso facturable con tarifa entre los transportistas que sirven ese país; nulo si no lo sirve ninguno. */
    @Query("SELECT MIN(z.maxBillableGrams) FROM CarrierShippingZoneEntity z"
            + " WHERE z.enabled = true AND UPPER(z.countryCode) = :country")
    Integer smallestMaxBillableGrams(@Param("country") String country);
}
