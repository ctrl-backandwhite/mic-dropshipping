package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.api.MeDevicesApi;
import com.nexaplatform.dropshipping.api.dto.in.DeviceRegistrationDtoIn;
import com.nexaplatform.dropshipping.api.exception.ArgumentException;
import com.nexaplatform.dropshipping.domain.repository.UserDeviceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Alta y baja del dispositivo que recibe los avisos.
 *
 * <p>La baja solo alcanza a los dispositivos de quien la pide: sin ese filtro, cualquiera con una
 * sesión podría dejar sin avisos a otra persona con solo conocer su token.
 */
@RestController
@RequestMapping("/api/me")
@RequiredArgsConstructor
public class MeDevicesController implements MeDevicesApi {

    private final UserDeviceRepository devices;

    @Override
    public ResponseEntity<Void> register(Authentication auth, DeviceRegistrationDtoIn body, String appVersion) {
        String token = body.getToken().trim();
        if (esTokenDeExpo(token)) {
            // Los testigos de Expo no sirven para FCM: aceptarlos dejaría una fila a la que nunca llega nada.
            throw new ArgumentException("El token de avisos debe ser un token de Firebase Cloud Messaging");
        }
        devices.registra(UUID.fromString(auth.getName()), token, body.getPlatform(), versionDe(appVersion));
        return ResponseEntity.noContent().build();
    }

    private static boolean esTokenDeExpo(String token) {
        return token.startsWith("ExponentPushToken[") || token.startsWith("ExpoPushToken[");
    }

    /** El versionCode de la cabecera, o {@code null} si falta, no es un entero o es negativo. */
    private static Integer versionDe(String cabecera) {
        if (cabecera == null) {
            return null;
        }
        try {
            int version = Integer.parseInt(cabecera.trim());
            return version >= 0 ? version : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public ResponseEntity<Void> unregister(Authentication auth, String token) {
        devices.olvida(UUID.fromString(auth.getName()), token);
        return ResponseEntity.noContent().build();
    }
}
