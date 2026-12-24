package com.nx036.dropshipping.partners.infrastructure.persistence.entity;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "shop_product_listing", uniqueConstraints = @UniqueConstraint(columnNames = {"user_shop_connection_id",
        "product_id"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShopProductListingEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_shop_connection_id", nullable = false)
    private ShopConnectionEntity shopConnection;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private ProductEntity product;

    @Column(name = "remote_product_id", length = 180)
    private String remoteProductId;
    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "DRAFT";
    @Column(name = "last_pushed_at")
    private Instant lastPushedAt;
    // DROP-693: error de publicación de este producto en la tienda (cuando status=ERROR).
    @Column(name = "error_message", length = 1000)
    private String errorMessage;
}
