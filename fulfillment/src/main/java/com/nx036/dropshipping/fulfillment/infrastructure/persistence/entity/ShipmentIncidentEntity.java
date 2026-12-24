package com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Un problema de un bulto que tiene que ver un administrador (tabla {@code shipment_incident}): una
 * retención de aduana por marca ajena, un envío destruido en origen, una devolución en curso.
 *
 * <p>Hay UNA fila por (bulto, código): el sondeo recorre la trayectoria entera en cada vuelta, así que el
 * mismo hito se ve decenas de veces, y el índice único {@code uq_shipment_incident_shipment_code} es lo
 * que impide abrir decenas de filas aunque dos réplicas lo intenten a la vez.
 */
@Entity
@Table(name = "shipment_incident")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShipmentIncidentEntity {

    /** Estado de la incidencia. Se guarda por NOMBRE. */
    public enum Status {
        OPEN,
        RESOLVED
    }

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    @Column(name = "shipment_id", nullable = false, columnDefinition = "uuid")
    private UUID shipmentId;

    @Column(name = "order_id", nullable = false, columnDefinition = "uuid")
    private UUID orderId;

    @Column(length = 64)
    private String carrier;

    /** Código del hito en el transportista ({@code FPX_Q_IP}…). */
    @Column(nullable = false, length = 64)
    private String code;

    /** Qué ha pasado y qué hay que hacer, en español, para el administrador. */
    @Column(columnDefinition = "text")
    private String cause;

    /** El texto literal del transportista, que es lo que hace falta si hay que abrir un caso con ellos. */
    @Column(name = "carrier_text", length = 500)
    private String carrierText;

    /** Si el defecto es de nuestros datos (marca, partida, valor) y no del viaje. */
    @Column(name = "our_fault", nullable = false)
    private boolean ourFault;

    @Column(nullable = false, length = 16)
    @Builder.Default
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Status status = Status.OPEN;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @Column(name = "opened_at", nullable = false)
    @Builder.Default
    private Instant openedAt = Instant.now();

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by", length = 120)
    private String resolvedBy;

    @Column(columnDefinition = "text")
    private String note;
}
