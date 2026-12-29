package com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity;

import com.nx036.dropshipping.fulfillment.domain.enums.JointDissolveReason;
import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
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
 * Varios pedidos del mismo comprador y dirección que viajan —o que se decidió que no viajen— en un solo paquete.
 *
 * <p>La guía cuelga del pedido {@code hostOrderId}; los demás la comparten. Los costes van en céntimos de dólar y son
 * los estimados al decidir: no cambian lo cobrado a nadie.
 */
@Entity
@Table(name = "joint_shipment")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class JointShipmentEntity {

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    @Column(name = "host_order_id", nullable = false, columnDefinition = "uuid")
    private UUID hostOrderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private JointShipmentStatus status;

    /** La línea por la que sale el paquete común. */
    @Column(name = "channel_code", length = 40)
    private String channelCode;

    /** Hasta cuándo se espera a la mercancía que falta; nulo si aún no hay ninguna en camino. */
    @Column(name = "deadline_at")
    private Instant deadlineAt;

    @Column(name = "weight_grams", nullable = false)
    private int weightGrams;

    @Column(name = "declared_value_cents", nullable = false)
    private int declaredValueCents;

    @Column(name = "separate_cost_cents", nullable = false)
    private int separateCostCents;

    @Column(name = "joint_cost_cents", nullable = false)
    private int jointCostCents;

    @Enumerated(EnumType.STRING)
    @Column(name = "dissolve_reason", length = 30)
    private JointDissolveReason dissolveReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
