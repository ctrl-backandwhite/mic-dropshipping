package com.nx036.dropshipping.messaging.application.service;

import com.nx036.dropshipping.identity.domain.model.UserDevice;
import com.nx036.dropshipping.identity.domain.repository.UserDeviceRepository;
import com.nx036.dropshipping.messaging.application.notifications.NoticeTarget;
import com.nx036.dropshipping.messaging.application.service.AppVersionService.AppVersion;
import com.nx036.dropshipping.messaging.domain.enums.AppUpdateLabel;
import com.nx036.dropshipping.messaging.infrastructure.integration.push.FcmPushSender;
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
    private final UserDeviceRepository devices;
    private final FcmPushSender sender;

    /** @return cuántos dispositivos ha aceptado el servicio de avisos (0 con el envío apagado) */
    public int announce(String platform) {
        AppVersion version = versiones.get(platform);
        List<UserDevice> oldOnes = devices.desactualizados(version.platform(), version.latestVersionCode());
        // Un envío por idioma, con el texto de ese idioma: el idioma no soportado o ausente cae a español.
        Map<String, List<UserDevice>> byLanguage = new TreeMap<>();
        for (UserDevice d : oldOnes) {
            byLanguage.computeIfAbsent(languageOf(d), k -> new ArrayList<>()).add(d);
        }
        int notifiedCount = 0;
        for (Map.Entry<String, List<UserDevice>> group : byLanguage.entrySet()) {
            notifiedCount += sender.splitByDevices(group.getValue(), AppUpdateLabel.TITLE.of(group.getKey()),
                    AppUpdateLabel.BODY.of(group.getKey()), data());
        }
        log.info("Anuncio de versión {} ({}): {} dispositivos viejos, {} avisados", version.platform(),
                version.latestVersionCode(), oldOnes.size(), notifiedCount);
        return notifiedCount;
    }

    private static Map<String, Object> data() {
        return Map.of("target", NoticeTarget.Target.APP_UPDATE.name(), "eventType", "APP_UPDATE");
    }

    private static String languageOf(UserDevice d) {
        String language = d.getLanguage() == null ? "" : d.getLanguage().trim().toLowerCase(Locale.ROOT);
        return switch (language) {
            case "en", "pt", "zh", "fr", "de", "it", "nl" -> language;
            default -> "es";
        };
    }
}
