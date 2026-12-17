package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.service.AppUpdateAnnouncer;
import com.nexaplatform.dropshipping.application.service.AppVersionService;
import com.nexaplatform.dropshipping.application.service.AppVersionService.AppVersion;
import com.nexaplatform.dropshipping.domain.model.UserDevice;
import com.nexaplatform.dropshipping.domain.repository.UserDeviceRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.push.FcmPushSender;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El anuncio «Nueva versión disponible» solo va a quien tiene una versión VIEJA, en su idioma, y no escribe
 * en el buzón: manda el push directo. Qué se rompería: avisar de «actualiza» a quien ya está al día es ruido
 * que acaba en desinstalaciones.
 */
@DisplayName("Anuncio de versión nueva · solo a versiones viejas, en el idioma de cada uno")
class AppUpdateAnnouncerTest {

    private final AppVersionService versiones = mock(AppVersionService.class);
    private final UserDeviceRepository dispositivos = mock(UserDeviceRepository.class);
    private final FcmPushSender sender = mock(FcmPushSender.class);
    private final AppUpdateAnnouncer announcer = new AppUpdateAnnouncer(versiones, dispositivos, sender);

    private static UserDevice dispositivo(String idioma, Integer version) {
        return UserDevice.builder().id(UUID.randomUUID()).userId(UUID.randomUUID()).pushToken("tok-" + idioma)
                .plataforma("android").idioma(idioma).appVersionCode(version).build();
    }

    @SuppressWarnings("unchecked")
    @Test
    void avisaSoloALosDesactualizadosAgrupadosPorIdioma() {
        when(versiones.get("android")).thenReturn(new AppVersion("android", 9, 0, "https://play.google.com/x"));
        UserDevice es1 = dispositivo("es", 7);
        UserDevice es2 = dispositivo("es", null);
        UserDevice en = dispositivo("en", 8);
        when(dispositivos.desactualizados("android", 9)).thenReturn(List.of(es1, es2, en));
        when(sender.repartePorDispositivos(any(), anyString(), anyString(), any()))
                .thenAnswer(i -> ((List<?>) i.getArgument(0)).size());

        int notificados = announcer.announce("android");

        assertThat(notificados).isEqualTo(3);
        ArgumentCaptor<List<UserDevice>> destinos = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(sender).repartePorDispositivos(destinos.capture(), eq("Nueva versión disponible"), anyString(),
                datos.capture());
        assertThat(destinos.getValue()).containsExactlyInAnyOrder(es1, es2);
        assertThat(datos.getValue()).containsEntry("target", "APP_UPDATE").containsEntry("eventType", "APP_UPDATE");
        verify(sender).repartePorDispositivos(any(), eq("New version available"), anyString(), any());
    }

    @Test
    void unIdiomaDesconocidoONuloCaeAEspanol() {
        when(versiones.get("android")).thenReturn(new AppVersion("android", 9, 0, "https://x.test/a"));
        when(dispositivos.desactualizados("android", 9))
                .thenReturn(List.of(dispositivo(null, 1), dispositivo("xx", 1)));
        when(sender.repartePorDispositivos(any(), anyString(), anyString(), any())).thenReturn(2);

        announcer.announce("android");

        // Ambos caen en español: UN solo envío con los dos dispositivos, no dos.
        verify(sender, times(1)).repartePorDispositivos(any(), eq("Nueva versión disponible"), anyString(), any());
    }

    @Test
    void sinDesactualizadosNoSeEnviaNada() {
        when(versiones.get("android")).thenReturn(new AppVersion("android", 9, 0, "https://x.test/a"));
        when(dispositivos.desactualizados("android", 9)).thenReturn(List.of());

        assertThat(announcer.announce("android")).isZero();

        verify(sender, never()).repartePorDispositivos(any(), any(), any(), any());
    }

    @Test
    void sinVersionPublicadaEs404() {
        when(versiones.get("ios")).thenThrow(new NotFoundException("AppRelease"));

        assertThatThrownBy(() -> announcer.announce("ios")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void elNumeroDevueltoEsElQueRealmenteSeIntento() {
        when(versiones.get("android")).thenReturn(new AppVersion("android", 9, 0, "https://x.test/a"));
        when(dispositivos.desactualizados("android", 9)).thenReturn(List.of(dispositivo("es", 1)));
        // El envío está desactivado en este entorno: no se ha avisado a nadie y no se cuenta como avisado.
        when(sender.repartePorDispositivos(any(), anyString(), anyString(), any())).thenReturn(0);

        assertThat(announcer.announce("android")).isZero();
    }
}
