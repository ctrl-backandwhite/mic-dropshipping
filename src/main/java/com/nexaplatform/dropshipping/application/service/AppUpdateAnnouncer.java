package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.notifications.AvisoDestino;
import com.nexaplatform.dropshipping.application.service.AppVersionService.AppVersion;
import com.nexaplatform.dropshipping.domain.enums.AppUpdateLabel;
import com.nexaplatform.dropshipping.domain.model.UserDevice;
import com.nexaplatform.dropshipping.domain.repository.UserDeviceRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.push.FcmPushSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Anuncia «Nueva versión disponible» por push SOLO a los dispositivos con una versión anterior a la última
 * publicada (o sin versión conocida), en el idioma de su dueño. No escribe en el buzón: es un aviso del sistema,
 * no un mensaje que haya que conservar; manda el push directamente.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AppUpdateAnnouncer {

    private final AppVersionService versiones;
    private final UserDeviceRepository dispositivos;
    private final FcmPushSender sender;

    /** @return cuántos dispositivos ha aceptado el servicio de avisos (0 con el envío apagado) */
    public int announce(String platform) {
        AppVersion version = versiones.get(platform);
        List<UserDevice> viejos = dispositivos.desactualizados(version.platform(), version.latestVersionCode());
        // Un envío por idioma, con el texto de ese idioma: el idioma no soportado o ausente cae a español.
        Map<String, List<UserDevice>> porIdioma = new TreeMap<>();
        for (UserDevice d : viejos) {
            porIdioma.computeIfAbsent(idiomaDe(d), k -> new ArrayList<>()).add(d);
        }
        int notificados = 0;
        for (Map.Entry<String, List<UserDevice>> grupo : porIdioma.entrySet()) {
            notificados += sender.repartePorDispositivos(grupo.getValue(), AppUpdateLabel.TITLE.of(grupo.getKey()),
                    AppUpdateLabel.BODY.of(grupo.getKey()), datos());
        }
        log.info("Anuncio de versión {} ({}): {} dispositivos viejos, {} avisados", version.platform(),
                version.latestVersionCode(), viejos.size(), notificados);
        return notificados;
    }

    private static Map<String, Object> datos() {
        return Map.of("target", AvisoDestino.Target.APP_UPDATE.name(), "eventType", "APP_UPDATE");
    }

    private static String idiomaDe(UserDevice d) {
        String idioma = d.getIdioma() == null ? "" : d.getIdioma().trim().toLowerCase(Locale.ROOT);
        return switch (idioma) {
            case "en", "pt", "zh", "fr", "de", "it", "nl" -> idioma;
            default -> "es";
        };
    }
}
