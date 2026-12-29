package com.nx036.dropshipping.customs.api.controller;

import com.nx036.dropshipping.catalog.application.port.PriceInvalidation;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CountryTaxRateEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Admin de impuestos por país. Configura la tasa (IVA/sales tax) que se aplica al crear pedidos con destino
 * en ese país; donde liquidamos el impuesto va dentro de los precios, y donde no, se avisa de que se paga al recibir.
 */
@Tag(name = "Admin · Country tax")
@RestController
@RequestMapping("/api/admin/tax-rates")
@RequiredArgsConstructor
public class AdminCountryTaxController {

    private final CountryTaxService countryTaxService;
    private final PriceInvalidation invalidation;

    /** Vista de salida (la tasa en % además de bps para la UI). */
    public record CountryTaxDtoOut(String countryCode, String label, int rateBps, double ratePercent, boolean active) {
        static CountryTaxDtoOut from(CountryTaxRateEntity e) {
            return new CountryTaxDtoOut(e.getCountryCode(), e.getLabel(), e.getRateBps(), e.getRateBps() / 100.0,
                    e.isActive());
        }
    }

    public record UpsertTaxDtoIn(@NotBlank String label, @Min(0) @Max(10_000) int rateBps, boolean active) {
    }

    @Operation(summary = "List configured country tax rates")
    @GetMapping
    public ResponseEntity<List<CountryTaxDtoOut>> list() {
        return ResponseEntity.ok(countryTaxService.listAll().stream().map(CountryTaxDtoOut::from).toList());
    }

    @Operation(summary = "Create/update the tax rate for a country")
    @PutMapping("/{country}")
    public ResponseEntity<CountryTaxDtoOut> upsert(@PathVariable String country,
            @Valid @RequestBody UpsertTaxDtoIn req) {
        CountryTaxRateEntity stored = countryTaxService.upsert(country, req.label(), req.rateBps(), req.active());
        // El IVA va dentro de los precios: cambiarlo los cambia todos, y cada réplica guarda los suyos.
        invalidation.invalidateEverywhere();
        return ResponseEntity.ok(CountryTaxDtoOut.from(stored));
    }

    @Operation(summary = "Delete a country tax rate")
    @DeleteMapping("/{country}")
    public ResponseEntity<Void> delete(@PathVariable String country) {
        countryTaxService.delete(country);
        invalidation.invalidateEverywhere();
        return ResponseEntity.noContent().build();
    }
}
