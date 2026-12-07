package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService.Importes;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

/**
 * Importe global de los servicios de almacén (etiquetado y reempaquetado), en CNY por unidad vendida.
 * Solo administrador (todo {@code /api/admin/**}). Contrato:
 * {@code docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md}.
 */
@Tag(name = "Admin Pricing")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/pricing/warehouse-services")
public class AdminWarehouseServicesController {

    private final WarehouseServiceSettingService service;

    /** Cuerpo del PUT: los dos obligatorios, ≥ 0 y con hasta 4 decimales. */
    public record WarehouseServicesDtoIn(
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 4) BigDecimal etiquetadoCny,
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 4) BigDecimal reempaquetadoCny) {
    }

    @Operation(summary = "Get the global warehouse service amounts (labeling and repacking, CNY per unit)")
    @GetMapping
    public ResponseEntity<Importes> get() {
        return ResponseEntity.ok(service.importesCny());
    }

    @Operation(summary = "Set the global warehouse service amounts (labeling and repacking, CNY per unit)")
    @PutMapping
    public ResponseEntity<Importes> update(@Valid @RequestBody WarehouseServicesDtoIn req) {
        return ResponseEntity.ok(service.actualizar(req.etiquetadoCny(), req.reempaquetadoCny()));
    }
}
