package com.nx036.dropshipping.shipping.api.controller;

import com.nx036.dropshipping.catalog.application.port.PriceInvalidation;
import com.nx036.dropshipping.shipping.application.service.CarrierCoverageService;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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
 * Admin de la <b>cobertura</b>: a qué países llega cada transportista.
 *
 * <p>Es la pantalla que no existía. Hasta el 9-nov-2026 los destinos solo se cambiaban con migraciones
 * SQL, y con un solo transportista se podía vivir con eso; con dos, no: el segundo llega a 17 destinos
 * que el primero no cubre —casi todos África y Rusia— y encender cada uno no puede costar un
 * despliegue.
 *
 * <p>Lo que se edita aquí surte efecto <b>de inmediato</b>: el desplegable de países del escaparate sale
 * de la unión de las coberturas y esa consulta no se cachea.
 *
 * <p>La tarifa de esta tabla es la de <b>reserva</b>, no la que se cobra normalmente: el porte sale de
 * {@code carrier_rate}, que un cron refresca midiendo contra el transportista. Esta responde cuando no
 * hay fila medida — que es exactamente la situación de 4PX mientras se apunte a su entorno de pruebas,
 * donde su cotización no existe.
 */
@Tag(name = "Admin · Carrier coverage", description = "A qué países llega cada transportista")
@RestController
@RequestMapping("/api/admin/carrier-coverage")
@RequiredArgsConstructor
public class AdminCarrierCoverageController {

    private final CarrierCoverageService carrierCoverageService;
    private final PriceInvalidation invalidation;

    /** Vista de salida de la cobertura de un (transportista, país). */
    public record CarrierCoverageDtoOut(String carrier, String countryCode, String countryName, String zone,
            int baseCents, int perKgCents, int etaMinDays, int etaMaxDays, boolean enabled) {

        static CarrierCoverageDtoOut from(CarrierShippingZoneEntity e) {
            return new CarrierCoverageDtoOut(e.getCarrier(), e.getCountryCode(), e.getCountryName(), e.getZone(),
                    e.getBaseCents(), e.getPerKgCents(), e.getEtaMinDays(), e.getEtaMaxDays(), e.isEnabled());
        }
    }

    /**
     * Alta/edición de la cobertura.
     *
     * <p>{@code enabled} es el interruptor que decide si el destino se ofrece, y es la acción normal:
     * apagar un país conserva su tarifa de reserva y su plazo para cuando vuelva, mientras que borrarlo
     * los pierde.
     */
    public record UpsertCarrierCoverageDtoIn(@NotBlank @Size(max = 80) String countryName,
            @NotBlank @Size(max = 30) String zone, @Min(0) int baseCents, @Min(0) int perKgCents,
            @Min(0) int etaMinDays, @Min(0) int etaMaxDays, boolean enabled) {
    }

    @Operation(summary = "Listar la cobertura de todos los transportistas, destinos apagados incluidos")
    @GetMapping
    public ResponseEntity<List<CarrierCoverageDtoOut>> list() {
        return ResponseEntity.ok(carrierCoverageService.listAll().stream().map(CarrierCoverageDtoOut::from).toList());
    }

    /**
     * Los nombres de transportista válidos.
     *
     * <p>La pantalla los ofrece en un desplegable en vez de pedir texto libre, porque un nombre mal
     * escrito crearía cobertura que nadie consulta: la fila se guarda, la pantalla la enseña y el destino
     * sigue sin servirse <b>sin que nada dé error</b>.
     */
    @Operation(summary = "Transportistas disponibles para declarar cobertura")
    @GetMapping("/carriers")
    public ResponseEntity<List<String>> carriers() {
        return ResponseEntity.ok(carrierCoverageService.availableCarriers());
    }

    @Operation(summary = "Crear o actualizar la cobertura de un transportista en un país")
    @PutMapping("/{carrier}/{country}")
    public ResponseEntity<CarrierCoverageDtoOut> upsert(@PathVariable String carrier, @PathVariable String country,
            @Valid @RequestBody UpsertCarrierCoverageDtoIn req) {
        CarrierShippingZoneEntity input = CarrierShippingZoneEntity.builder().carrier(carrier).countryCode(country)
                .countryName(req.countryName()).zone(req.zone()).baseCents(req.baseCents()).perKgCents(req.perKgCents())
                .etaMinDays(req.etaMinDays()).etaMaxDays(req.etaMaxDays()).enabled(req.enabled()).build();
        CarrierShippingZoneEntity stored = carrierCoverageService.upsert(input);
        // Abrir o cerrar un destino pone o quita el IVA de sus precios, y cada réplica guarda los suyos.
        invalidation.invalidateEverywhere();
        return ResponseEntity.ok(CarrierCoverageDtoOut.from(stored));
    }

    /**
     * Baja de la cobertura de un (transportista, país).
     *
     * <p>404 cuando no había nada que borrar, en vez de 204 a secas: si la pareja estaba mal escrita, un
     * «hecho» dejaría al administrador creyendo que ha retirado un destino que sigue sirviéndose.
     */
    @Operation(summary = "Borrar la cobertura de un transportista en un país")
    @DeleteMapping("/{carrier}/{country}")
    public ResponseEntity<Void> delete(@PathVariable String carrier, @PathVariable String country) {
        if (!carrierCoverageService.delete(carrier, country)) {
            return ResponseEntity.notFound().build();
        }
        invalidation.invalidateEverywhere();
        return ResponseEntity.noContent().build();
    }
}
