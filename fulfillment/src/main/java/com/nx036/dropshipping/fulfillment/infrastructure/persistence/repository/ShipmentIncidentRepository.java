package com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository;

import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Incidencias de envío de la bandeja del panel. */
public interface ShipmentIncidentRepository extends JpaRepository<ShipmentIncidentEntity, UUID> {

    /**
     * Abre la incidencia si no existe ya para ese (bulto, código): devuelve 1 si la abrió ahora y 0 si ya
     * estaba. {@code ON CONFLICT} por el mismo motivo que el aviso de fase: el sondeo vuelve a ver el
     * mismo hito en cada vuelta.
     */
    @Modifying
    @Query(value = "INSERT INTO shipment_incident (id, shipment_id, order_id, carrier, code, cause, carrier_text,"
            + " our_fault, status, occurred_at, opened_at) VALUES (gen_random_uuid(), :shipmentId, :orderId, :carrier,"
            + " :code, :cause, :carrierText, :ourFault, 'OPEN', :occurredAt, NOW())"
            + " ON CONFLICT (shipment_id, code) DO NOTHING", nativeQuery = true)
    int openIfAbsent(@Param("shipmentId") UUID shipmentId, @Param("orderId") UUID orderId,
            @Param("carrier") String carrier, @Param("code") String code, @Param("cause") String cause,
            @Param("carrierText") String carrierText, @Param("ourFault") boolean ourFault,
            @Param("occurredAt") java.time.Instant occurredAt);

    /** Página de la bandeja, el más reciente primero, con los dos filtros opcionales. */
    @Query("SELECT i FROM ShipmentIncidentEntity i WHERE (:carrier IS NULL OR UPPER(i.carrier) = :carrier)"
            + " AND (:status IS NULL OR i.status = :status) ORDER BY i.openedAt DESC, i.id")
    Page<ShipmentIncidentEntity> search(@Param("carrier") String carrier,
            @Param("status") ShipmentIncidentEntity.Status status, Pageable pageable);

    /** Incidencias abiertas de varios bultos, para el contador de la ficha del pedido. */
    @Query("SELECT i.shipmentId, COUNT(i) FROM ShipmentIncidentEntity i WHERE i.shipmentId IN :ids"
            + " AND i.status = com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity.Status.OPEN"
            + " GROUP BY i.shipmentId")
    List<Object[]> countOpenByShipmentIds(@Param("ids") Collection<UUID> ids);

    /** ¿Alguna incidencia ABIERTA de este bulto es del viaje (no nuestra)? Decide si se avisa al comprador. */
    boolean existsByShipmentIdAndStatusAndOurFaultFalse(UUID shipmentId, ShipmentIncidentEntity.Status status);
}
