package com.nx036.dropshipping.orders.infrastructure.persistence.entity;

import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Cómo viaja una clase de bultos de un pedido DIVIDIDO (v212): línea, transportista y precio del porte.
 *
 * <p>Solo hay filas en pedidos que mezclan mercancía general y con batería y se enviaron por dos líneas del mismo
 * transportista. La aduana y la emisión de guías las leen para repartir los bultos igual que se cobraron.
 */
@Entity
@Table(name = "order_shipping_group")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrderShippingGroupEntity {

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private CustomerOrderEntity order;

    /** Se guarda por NOMBRE: no renombrar las constantes de {@link ParcelClass}. */
    @Enumerated(EnumType.STRING)
    @Column(name = "clase", nullable = false, length = 16)
    private ParcelClass itemClass;

    @Column(name = "carrier", nullable = false, length = 32)
    private String carrier;

    @Column(name = "channel_code", nullable = false, length = 64)
    private String channelCode;

    @Column(name = "channel_name", length = 255)
    private String channelName;

    /** Porte de este grupo en céntimos USD, antes de subvención y derechos. */
    @Column(name = "amount_cents", nullable = false)
    private int amountCents;

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
