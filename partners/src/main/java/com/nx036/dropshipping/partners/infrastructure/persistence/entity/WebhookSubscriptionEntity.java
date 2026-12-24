package com.nx036.dropshipping.partners.infrastructure.persistence.entity;

import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import com.nx036.dropshipping.common.infrastructure.security.crypto.EncryptedAtRestConverter;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import jakarta.persistence.*;
import jakarta.persistence.Convert;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.ArrayList;
import java.util.List;

/**
 * Partner-configurable HTTPS endpoint that NX036 calls with HMAC-SHA256-signed payloads
 * whenever a subscribed event happens (order.created, order.shipped, …).
 */
@Entity
@Table(name = "webhook_subscription")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WebhookSubscriptionEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private UserEntity user;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "target_url", nullable = false, length = 800)
    private String targetUrl;

    @Convert(converter = EncryptedAtRestConverter.class)
    @Column(nullable = false, length = 512)
    private String secret;

    /** Event type filter, e.g. ["order.created","order.shipped"]; empty list = subscribe to all. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    @Builder.Default
    private List<String> events = new ArrayList<>();

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(length = 400)
    private String description;
}
