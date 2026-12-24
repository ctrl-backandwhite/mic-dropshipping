package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.messaging.api.dto.ContactRequest;
import com.nx036.dropshipping.messaging.application.service.ContactService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Formulario público "Contáctanos": crea una notificación en la bandeja de los administradores. */
@Tag(name = "Contact", description = "Formulario de contacto público")
@RestController
@RequestMapping("/api/contact")
@RequiredArgsConstructor
public class ContactController {

    private final ContactService contactService;

    @Operation(summary = "Enviar una solicitud de contacto (notifica a los administradores)")
    @PostMapping
    public ResponseEntity<Map<String, Object>> submit(@Valid @RequestBody ContactRequest body) {
        contactService.submit(body.name(), body.email(), body.subject(), body.message());
        return ResponseEntity.ok(Map.of("received", true));
    }
}
