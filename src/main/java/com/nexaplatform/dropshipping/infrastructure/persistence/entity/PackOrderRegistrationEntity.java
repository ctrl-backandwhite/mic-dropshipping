package com.nexaplatform.dropshipping.infrastructure.persistence.entity;

import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
 * El pedido de consolidación/reempaquetado de UN pedido de cliente en Yunfulfillment (tabla
 * {@code yunfulfillment_pack_order}). La unidad es el pedido: un YT, una orden de almacén.
 */
@Entity
@Table(name = "yunfulfillment_pack_order")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PackOrderRegistrationEntity {

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    /** Único en base de datos: es lo que impide registrar dos veces el mismo pedido. */
    @Column(name = "order_id", nullable = false, columnDefinition = "uuid")
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private PackOrderRegistrationStatus status;

    /** {@code order_code} que devolvió el almacén al crear la orden. */
    @Column(name = "order_code", length = 64)
    private String orderCode;

    @Column(name = "service_type", length = 40)
    private String serviceType;

    @Column(name = "yt_number", length = 64)
    private String ytNumber;

    /** Seguimientos nacionales enviados, separados por comas, tal cual viajaron. */
    @Column(name = "domestic_numbers", columnDefinition = "text")
    private String domesticNumbers;

    /** Creada con {@code verify=0}: existe en el almacén pero no está enviada a revisión. */
    @Column(nullable = false)
    private boolean draft;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    /** No antes de este instante se vuelve a intentar. NULL = no hay reintento automático programado. */
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    /** Cuándo se reservó el pedido para la llamada en curso (detecta una reserva huérfana). */
    @Column(name = "claimed_at")
    private Instant claimedAt;

    /** Cuándo el cron lo detectó listo (base del aviso por días pendiente). */
    @Column(name = "pending_since")
    private Instant pendingSince;

    /** Motivo que dio el admin al cancelar. */
    @Column(name = "cancel_reason", length = 200)
    private String cancelReason;

    @Column(name = "registered_at")
    private Instant registeredAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
