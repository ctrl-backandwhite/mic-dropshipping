package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.messaging.api.dto.in.AppVersionDtoIn;
import com.nx036.dropshipping.messaging.application.service.AppUpdateAnnouncer;
import com.nx036.dropshipping.messaging.application.service.AppVersionService;
import com.nx036.dropshipping.messaging.application.service.AppVersionService.AppVersion;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Panel: publicar la versión de la app y anunciarla por push. Solo ADMIN (lo exige {@code /api/admin/**}). */
@Tag(name = "Admin · versión de la app")
@RestController
@RequestMapping("/api/admin/app/version")
@RequiredArgsConstructor
public class AdminAppVersionController {

    private final AppVersionService versiones;
    private final AppUpdateAnnouncer announcer;

    @Operation(summary = "Publica la última versión y la mínima de una plataforma")
    @PutMapping
    public ResponseEntity<AppVersion> update(Authentication auth, @Valid @RequestBody AppVersionDtoIn body) {
        return ResponseEntity.ok(versiones.update(body.platform(), body.latestVersionCode(), body.minVersionCode(),
                body.storeUrl(), who(auth)));
    }

    @Operation(summary = "Push «Nueva versión disponible» a los dispositivos con una versión anterior", description = "No escribe en el buzón. Devuelve cuántos dispositivos ha aceptado el servicio de avisos.")
    @PostMapping("/announce")
    public ResponseEntity<Map<String, Integer>> announce(@RequestParam String platform) {
        return ResponseEntity.ok(Map.of("notified", announcer.announce(platform)));
    }

    private static String who(Authentication auth) {
        if (auth.getPrincipal() instanceof Jwt jwt && jwt.getClaimAsString("email") != null) {
            return jwt.getClaimAsString("email");
        }
        return auth.getName();
    }
}
