package com.nx036.dropshipping.fulfillment.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService.IncidentView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Bandeja de incidencias de envío (admin): retenciones de aduana, envíos destruidos y devoluciones que
 * descubre el seguimiento. Se pagina en servidor.
 */
@Tag(name = "Shipment Incidents", description = "Incidencias de envío descubiertas por el seguimiento")
@RestController
@RequiredArgsConstructor
public class ShipmentIncidentController {

    private final ShipmentIncidentService incidents;

    /** Cuerpo de «resolver»: la nota es opcional. */
    public record ResolveRequest(String note) {
    }

    @Operation(summary = "Incidencias de envío, paginado en servidor, filtrable por transportista y estado (admin)")
    @GetMapping("/api/admin/shipments/incidents")
    public ResponseEntity<PageResponse<IncidentView>> list(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size, @RequestParam(required = false) String carrier,
            @RequestParam(required = false) String status) {
        return ResponseEntity.ok(PageResponse.map(incidents.page(carrier, status, page, size), v -> v));
    }

    @Operation(summary = "Cerrar una incidencia de envío con una nota (admin)")
    @PostMapping("/api/admin/shipments/incidents/{id}/resolve")
    public ResponseEntity<IncidentView> resolve(Authentication auth, @PathVariable UUID id,
            @RequestBody(required = false) ResolveRequest body) {
        return ResponseEntity.ok(incidents.resolve(id, body != null ? body.note() : null, auth.getName()));
    }
}
