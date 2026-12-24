package com.nx036.dropshipping.catalog.infrastructure.persistence.entity;

import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "variant_value")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class VariantValueEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "option_id", nullable = false)
    private VariantOptionEntity option;

    @Column(name = "value_zh", nullable = false, length = 200)
    private String valueZh;

    @Column(length = 200)
    private String value;

    @Column(name = "image_source_url", length = 800)
    private String imageSourceUrl;

    @Column(name = "image_cdn_url", length = 800)
    private String imageCdnUrl;

    /** Marca de fallo de espejado (origen muerto/404): evita reintentar la imagen en bucle. */
    @Column(name = "image_mirror_failed_at")
    private Instant imageMirrorFailedAt;

    @Column(nullable = false)
    private int position;

    /** Traducciones por idioma del valor (es/en/pt/zh…). */
    @Builder.Default
    @BatchSize(size = 100)
    @OneToMany(mappedBy = "variantValue", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<VariantValueTranslationEntity> translations = new ArrayList<>();
}
