package com.nx036.dropshipping.messaging.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** Última versión y versión mínima publicadas de la app, por plataforma (v208). */
@Entity
@Table(name = "app_release")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AppReleaseEntity {

    /** {@code android} o {@code ios}. */
    @Id
    @Column(length = 16)
    private String platform;

    @Column(name = "latest_version_code", nullable = false)
    private int latestVersionCode;

    @Column(name = "min_version_code", nullable = false)
    private int minVersionCode;

    @Column(name = "store_url", nullable = false)
    private String storeUrl;

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();

    @Column(name = "updated_by", length = 255)
    private String updatedBy;
}
