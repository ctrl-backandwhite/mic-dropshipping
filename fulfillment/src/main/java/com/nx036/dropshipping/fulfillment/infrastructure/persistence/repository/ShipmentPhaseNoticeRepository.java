package com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository;

import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentPhaseNoticeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

/** Registro de los avisos de fase ya enviados, uno por (bulto, fase). */
public interface ShipmentPhaseNoticeRepository
        extends
            JpaRepository<ShipmentPhaseNoticeEntity, ShipmentPhaseNoticeEntity.Key> {

    /**
     * Reserva el aviso de esta fase: devuelve 1 si lo reservó ahora y 0 si ya estaba. Es un
     * {@code INSERT … ON CONFLICT DO NOTHING} y no un «existe, luego guarda» porque dos réplicas (o el
     * sondeo y el botón del panel) pueden llegar a la vez, y el segundo no puede ni fallar ni avisar.
     */
    @Modifying
    @Query(value = "INSERT INTO shipment_phase_notice (shipment_id, phase, created_at) VALUES (:shipmentId, :phase, NOW())"
            + " ON CONFLICT (shipment_id, phase) DO NOTHING", nativeQuery = true)
    int reserve(@Param("shipmentId") UUID shipmentId, @Param("phase") String phase);
}
