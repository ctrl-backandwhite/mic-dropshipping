package com.nexaplatform.dropshipping.infrastructure.persistence.entity;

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
 * Constancia de que ya se avisó al comprador de que su pedido llegó a una etapa del camino al almacén
 * (tabla {@code order_stage_notice}). La clave primaria {@code (order_id, stage)} garantiza UN aviso por
 * etapa y pedido aunque haya dos réplicas o se repita la acción del panel.
 */
@Entity
@Table(name = "order_stage_notice")
@IdClass(OrderStageNoticeEntity.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class OrderStageNoticeEntity {

    @Id
    @Column(name = "order_id", columnDefinition = "uuid")
    private UUID orderId;

    @Id
    @Column(length = 20)
    private String stage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    /** Clave compuesta. */
    public record Key(UUID orderId, String stage) implements Serializable {
    }
}
