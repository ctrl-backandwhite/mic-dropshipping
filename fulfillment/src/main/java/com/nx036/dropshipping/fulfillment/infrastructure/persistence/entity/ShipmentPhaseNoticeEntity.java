package com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/**
 * Constancia de que ya se avisó al comprador de que un bulto llegó a una fase (tabla
 * {@code shipment_phase_notice}). La clave primaria {@code (shipment_id, phase)} es lo que garantiza UN
 * aviso por fase y bulto aunque haya dos réplicas o un reinicio por medio.
 */
@Entity
@Table(name = "shipment_phase_notice")
@IdClass(ShipmentPhaseNoticeEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ShipmentPhaseNoticeEntity {

    @Id
    @Column(name = "shipment_id", columnDefinition = "uuid")
    private UUID shipmentId;

    @Id
    @Column(length = 30)
    private String phase;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    /** Clave compuesta. */
    public record Key(UUID shipmentId, String phase) implements Serializable {
    }
}
