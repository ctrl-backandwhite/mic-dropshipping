package com.nx036.dropshipping.messaging.infrastructure.persistence.entity;

import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Table(name = "support_ticket")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SupportTicketEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private UserEntity user;

    @Column(nullable = false, length = 20)
    private String kind; // SUPPORT | DISPUTE
    @Column(nullable = false, length = 300)
    private String subject;
    @Column(columnDefinition = "TEXT")
    private String body;

    /** Solo el identificador: el pedido es de otro módulo. */
    @Column(name = "order_id")
    private UUID orderId;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "OPEN";
    @Column(nullable = false, length = 10)
    @Builder.Default
    private String priority = "NORMAL";

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_to")
    private UserEntity assignedTo;

    @Column(columnDefinition = "TEXT")
    private String resolution;
}
