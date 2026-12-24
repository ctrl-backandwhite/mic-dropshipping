package com.nx036.dropshipping.catalog.infrastructure.persistence.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;
import java.util.UUID;

/**
 * Taxonomic attribute (brand=Sony, season=summer, age_group=adult, room=living…). Discrete
 * key/value pairs used for storefront facets and filtering.
 */
@Entity
@Table(name = "product_attribute")
@EntityListeners(AuditingEntityListener.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProductAttributeEntity {

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private ProductEntity product;

    @Column(name = "attr_key", nullable = false, length = 60)
    private String attrKey;

    @Column(name = "attr_value", nullable = false, length = 800)
    private String attrValue;

    /** DROP-672: idioma del valor (es/en/pt/zh). NULL = neutral (facetas/filtrado). */
    @Column(length = 8)
    private String locale;

    @CreatedDate
    @Column(name = "created_at", updatable = false, nullable = false)
    private Instant createdAt;
}
