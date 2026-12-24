package com.nx036.dropshipping.catalog.infrastructure.persistence.entity;

import com.nx036.dropshipping.catalog.domain.enums.ReviewSource;
import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.BatchSize;

import java.util.ArrayList;
import java.util.List;

/** DROP-445: reseña de un producto. */
@Entity
@Table(name = "product_review")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProductReviewEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private ProductEntity product;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private UserEntity user;

    @Column(name = "author_name", length = 120)
    private String authorName;

    @Column(name = "author_country", length = 8)
    private String authorCountry;

    @Column(nullable = false)
    private short rating;

    @Column(length = 160)
    private String title;

    @Column(columnDefinition = "text")
    private String body;

    /** Comma-separated tags (quality, shipping, value, size, color, …). */
    @Column(length = 500)
    private String tags;

    @Column(name = "helpful_count", nullable = false)
    @Builder.Default
    private int helpfulCount = 0;

    @Column(name = "verified_purchase", nullable = false)
    @Builder.Default
    private boolean verifiedPurchase = false;

    @Column(nullable = false)
    @Builder.Default
    private boolean approved = true;

    /**
     * De dónde sale la reseña. Por defecto SUPPLIER: si alguien añade un camino nuevo y olvida fijarlo,
     * la reseña se presenta como importada, que es el lado seguro. Lo contrario —dar por propia una
     * reseña ajena— es justo lo que la normativa de consumo sanciona.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    @Builder.Default
    private ReviewSource source = ReviewSource.SUPPLIER;

    @Column(length = 8)
    private String language;

    /**
     * Fotos del comprador, por orden. Solo las reseñas CUSTOMER las tienen; el bus no las lleva (cada
     * entorno tiene su almacén). {@code @BatchSize} evita una consulta por reseña al listar una página.
     */
    @OneToMany(mappedBy = "review", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<ProductReviewImageEntity> images = new ArrayList<>();
}
