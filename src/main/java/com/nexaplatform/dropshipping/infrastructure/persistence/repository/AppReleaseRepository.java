package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.AppReleaseEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/** Versión publicada de la app por plataforma; la clave es la plataforma. */
public interface AppReleaseRepository extends JpaRepository<AppReleaseEntity, String> {
}
