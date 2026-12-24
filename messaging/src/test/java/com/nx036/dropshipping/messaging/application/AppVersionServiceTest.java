package com.nx036.dropshipping.messaging.application;

import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.messaging.application.service.AppVersionService;
import com.nx036.dropshipping.messaging.application.service.AppVersionService.AppVersion;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.AppReleaseEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.AppReleaseRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Versión de la app. Qué se rompería: una versión mínima mayor que la última bloquearía a TODOS los usuarios
 * sin forma de actualizar, y una URL que no sea https mandaría a la gente a un sitio que no es la tienda.
 */
@DisplayName("Versión de la app · lectura y validación del panel")
class AppVersionServiceTest {

    private static final String URL = "https://play.google.com/store/apps/details?id=com.nx036.app";

    private final AppReleaseRepository repo = mock(AppReleaseRepository.class);
    private final AppVersionService service = new AppVersionService(repo);

    private static AppReleaseEntity fila() {
        return AppReleaseEntity.builder().platform("android").latestVersionCode(8).minVersionCode(0).storeUrl(URL)
                .build();
    }

    @Test
    void readsTheVersionOfAPlatform() {
        when(repo.findById("android")).thenReturn(Optional.of(fila()));

        AppVersion v = service.get("android");

        assertThat(v.platform()).isEqualTo("android");
        assertThat(v.latestVersionCode()).isEqualTo(8);
        assertThat(v.minVersionCode()).isZero();
        assertThat(v.storeUrl()).isEqualTo(URL);
    }

    @Test
    void thePlatformIsNormalizedToLowercase() {
        when(repo.findById("android")).thenReturn(Optional.of(fila()));

        assertThat(service.get(" Android ").platform()).isEqualTo("android");
    }

    @Test
    void aPlatformWithoutRowIs404() {
        when(repo.findById("ios")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get("ios")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void withoutPlatformIs404() {
        assertThatThrownBy(() -> service.get(null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.get("  ")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void updatesRecordingWhoDidIt() {
        when(repo.findById("android")).thenReturn(Optional.of(fila()));
        when(repo.save(any(AppReleaseEntity.class))).thenAnswer(i -> i.getArgument(0));

        AppVersion v = service.update("android", 9, 7, URL, "admin@nx036.com");

        assertThat(v.latestVersionCode()).isEqualTo(9);
        ArgumentCaptor<AppReleaseEntity> c = ArgumentCaptor.forClass(AppReleaseEntity.class);
        verify(repo).save(c.capture());
        assertThat(c.getValue().getMinVersionCode()).isEqualTo(7);
        assertThat(c.getValue().getUpdatedBy()).isEqualTo("admin@nx036.com");
        assertThat(c.getValue().getUpdatedAt()).isNotNull();
    }

    @Test
    void createsTheRowForANewPlatform() {
        when(repo.findById("ios")).thenReturn(Optional.empty());
        when(repo.save(any(AppReleaseEntity.class))).thenAnswer(i -> i.getArgument(0));

        AppVersion v = service.update("ios", 3, 0, "https://apps.apple.com/app/id1", "a");

        assertThat(v.platform()).isEqualTo("ios");
    }

    @Test
    void minimumGreaterThanLatestIsRejected() {
        assertThatThrownBy(() -> service.update("android", 8, 9, URL, "a")).isInstanceOf(ArgumentException.class);
        verify(repo, never()).save(any());
    }

    @Test
    void minimumEqualToLatestIsAllowed() {
        when(repo.findById("android")).thenReturn(Optional.of(fila()));
        when(repo.save(any(AppReleaseEntity.class))).thenAnswer(i -> i.getArgument(0));

        assertThat(service.update("android", 8, 8, URL, "a").minVersionCode()).isEqualTo(8);
    }

    @Test
    void negativesAreRejected() {
        assertThatThrownBy(() -> service.update("android", -1, 0, URL, "a")).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", 8, -1, URL, "a")).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", null, 0, URL, "a")).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", 8, null, URL, "a")).isInstanceOf(ArgumentException.class);
    }

    @Test
    void theUrlMustBeHttps() {
        assertThatThrownBy(() -> service.update("android", 8, 0, "http://play.google.com/x", "a"))
                .isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", 8, 0, "javascript:alert(1)", "a"))
                .isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", 8, 0, "", "a")).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", 8, 0, "https://", "a"))
                .isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update("android", 8, 0, "https://x y/z", "a"))
                .isInstanceOf(ArgumentException.class);
        verify(repo, never()).save(any());
    }

    @Test
    void onlyAndroidAndIos() {
        assertThatThrownBy(() -> service.update("windows", 8, 0, URL, "a")).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> service.update(null, 8, 0, URL, "a")).isInstanceOf(ArgumentException.class);
    }
}
