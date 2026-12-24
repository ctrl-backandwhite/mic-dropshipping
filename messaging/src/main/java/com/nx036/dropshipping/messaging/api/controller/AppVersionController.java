package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.messaging.application.service.AppVersionService;
import com.nx036.dropshipping.messaging.application.service.AppVersionService.AppVersion;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Última versión y mínima de la app. PÚBLICO y sin sesión: la app lo consulta antes de que nadie inicie sesión. */
@Tag(name = "App · versión")
@RestController
@RequestMapping("/api/app/version")
@RequiredArgsConstructor
public class AppVersionController {

    private final AppVersionService versiones;

    @Operation(summary = "Última versión y versión mínima de la app de una plataforma; 404 si no hay ninguna")
    @GetMapping
    public ResponseEntity<AppVersion> get(@RequestParam String platform) {
        return ResponseEntity.ok(versiones.get(platform));
    }
}
