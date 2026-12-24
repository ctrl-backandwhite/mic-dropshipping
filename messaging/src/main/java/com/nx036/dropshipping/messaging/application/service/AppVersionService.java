package com.nx036.dropshipping.messaging.application.service;

import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.messaging.domain.enums.MessagingErrorCode;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.AppReleaseEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.AppReleaseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;

/**
 * Última versión y versión mínima de la app por plataforma. La app las lee SIN sesión para avisar de que hay
 * una versión nueva (o exigirla); el panel las edita.
 */
@Service
@RequiredArgsConstructor
public class AppVersionService {

    private static final Set<String> PLATFORMS = Set.of("android", "ios");

    private final AppReleaseRepository releases;

    /** La versión publicada, tal como la ve la app. */
    public record AppVersion(String platform, int latestVersionCode, int minVersionCode, String storeUrl) {
    }

    /** La versión de una plataforma; {@link NotFoundException} (404) si no hay nada publicado para ella. */
    @Transactional(readOnly = true)
    public AppVersion get(String platform) {
        String clave = normaliza(platform);
        return releases.findById(clave == null ? "" : clave).map(AppVersionService::vista)
                .orElseThrow(() -> new NotFoundException(MessagingErrorCode.APP_RELEASE_NOT_FOUND));
    }

    /**
     * Publica la versión de una plataforma (alta o cambio). Rechaza con 400 lo incoherente: una mínima mayor que
     * la última dejaría a TODOS sin poder usar la app y sin versión a la que actualizar.
     */
    @Transactional
    public AppVersion update(String platform, Integer latest, Integer min, String storeUrl, String updatedBy) {
        String clave = normaliza(platform);
        if (clave == null || !PLATFORMS.contains(clave)) {
            throw new ArgumentException(MessagingErrorCode.APP_PLATFORM_INVALID);
        }
        if (latest == null || min == null || latest < 0 || min < 0) {
            throw new ArgumentException(MessagingErrorCode.APP_VERSION_NOT_INTEGER);
        }
        if (min > latest) {
            throw new ArgumentException(MessagingErrorCode.APP_MINIMUM_ABOVE_LATEST);
        }
        if (!esHttps(storeUrl)) {
            throw new ArgumentException(MessagingErrorCode.APP_STORE_URL_NOT_HTTPS);
        }
        AppReleaseEntity fila = releases.findById(clave)
                .orElseGet(() -> AppReleaseEntity.builder().platform(clave).build());
        fila.setLatestVersionCode(latest);
        fila.setMinVersionCode(min);
        fila.setStoreUrl(storeUrl.trim());
        fila.setUpdatedAt(Instant.now());
        fila.setUpdatedBy(updatedBy);
        return vista(releases.save(fila));
    }

    private static AppVersion vista(AppReleaseEntity e) {
        return new AppVersion(e.getPlatform(), e.getLatestVersionCode(), e.getMinVersionCode(), e.getStoreUrl());
    }

    private static String normaliza(String platform) {
        return platform == null || platform.isBlank() ? null : platform.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean esHttps(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI uri = new URI(url.trim());
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && !uri.getHost().isBlank();
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
