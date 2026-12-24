package com.nx036.dropshipping.partners.infrastructure.persistence.entity;

import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.partners.infrastructure.security.crypto.ShopMetadataConverter;
import jakarta.persistence.*;
import jakarta.persistence.Convert;
import lombok.*;
import org.hibernate.annotations.ColumnTransformer;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@Entity
@Table(name = "user_shop_connection")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShopConnectionEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private UserEntity user;

    @Column(nullable = false, length = 40)
    private String platform;

    @Column(name = "shop_handle", nullable = false, length = 180)
    private String shopHandle;

    @Column(name = "access_token_enc", length = 2000)
    private String accessTokenEnc;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "CONNECTED";

    @Column(name = "last_sync_at")
    private Instant lastSyncAt;

    // DROP-693: resultado del último sync — por qué se publicaron 0 productos, o el error de la API.
    @Column(name = "last_sync_error", length = 1000)
    private String lastSyncError;

    @Column(name = "last_sync_message", length = 500)
    private String lastSyncMessage;

    /** JSON en una columna {@code jsonb}; el secreto con el que firma la tienda va cifrado dentro. */
    @Convert(converter = ShopMetadataConverter.class)
    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    @Builder.Default
    private Map<String, Object> metadata = new HashMap<>();
}
