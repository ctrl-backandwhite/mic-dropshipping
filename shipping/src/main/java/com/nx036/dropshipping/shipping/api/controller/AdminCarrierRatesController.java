package com.nx036.dropshipping.shipping.api.controller;

import com.nx036.dropshipping.common.domain.enums.CountryName;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.shipping.application.service.CarrierRateService;
import com.nx036.dropshipping.shipping.application.service.CarrierRateSyncService;
import com.nx036.dropshipping.shipping.domain.enums.ShippingMessage;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierRateRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Admin de la tarifa del transportista: lo que cuesta cada canal en cada destino.
 *
 * <p>La tabla la rellena sola {@link CarrierRateSyncService} cada tres horas, así que lo normal es no
 * tocar nada. Esta pantalla existe para las tres veces en que sí hace falta: mirar qué se está
 * cobrando, forzar una medición cuando el transportista acaba de cambiar precios y no se quiere
 * esperar, y corregir a mano una fila mientras se aclara con la gestora.
 *
 * <p><b>Lo que se edita a mano se pisa en el siguiente refresco.</b> No es un descuido: la fuente de
 * verdad es el transportista, y una corrección manual es un parche hasta que la medición lo confirme.
 * Para que un valor sobreviva hay que desactivar la fila, no editarla.
 */
@Tag(name = "Admin · Carrier rates", description = "Tarifa por canal y destino, y su refresco")
@RestController
@RequestMapping("/api/admin/carrier-rates")
@RequiredArgsConstructor
public class AdminCarrierRatesController {

    private final CarrierRateRepository repository;
    private final CarrierRateSyncService syncService;
    private final CarrierRateService rateService;

    /** Una fila de la tarifa, con lo que cuesta un bulto de muestra para poder leerla de un vistazo. */
    public record CarrierRateDtoOut(UUID id, String carrier, String channelCode, String countryCode, String countryName,
            String nombreCanal, int hastaGramos, BigDecimal registroRmb, BigDecimal precioRmbKg, int minGramos,
            int diasMin, int diasMax, BigDecimal desvioRmb, boolean activo, Instant medidoEn, BigDecimal ejemplo500gRmb,
            boolean vieja) {

        static CarrierRateDtoOut from(CarrierRateEntity e, boolean oldOne) {
            BigDecimal example = exampleOf(e);
            return new CarrierRateDtoOut(e.getId(), e.getCarrier(), e.getChannelCode(), e.getCountryCode(),
                    CountryName.of(e.getCountryCode(), LocaleHolder.get()), e.getChannelName(), e.getUpToGrams(),
                    e.getRegistrationRmb(), e.getPricePerKgRmb(), e.getMinGrams(), e.getMinDays(), e.getMaxDays(),
                    e.getDeviationRmb(), e.isActive(), e.getMeasuredAt(), example, oldOne);
        }

        /** Lo que costaría medio kilo. Es la columna que hace comprensible una tabla de parámetros. */
        private static BigDecimal exampleOf(CarrierRateEntity e) {
            int grams = Math.max(500, e.getMinGrams());
            return e.getRegistrationRmb().add(e.getPricePerKgRmb().multiply(BigDecimal.valueOf(grams))
                    .divide(BigDecimal.valueOf(1000), 2, java.math.RoundingMode.HALF_UP))
                    .setScale(2, java.math.RoundingMode.HALF_UP);
        }
    }

    /** Alta y edición a mano de una fila. Los importes van en RMB, que es como tarifa el carrier. */
    public record UpsertCarrierRateDtoIn(@NotBlank @Size(max = 32) String carrier,
            @NotBlank @Size(max = 32) String channelCode, @NotBlank @Size(min = 2, max = 2) String countryCode,
            @Min(1) int hastaGramos, @DecimalMin("0.0") BigDecimal registroRmb,
            @DecimalMin("0.0") BigDecimal precioRmbKg, @Min(0) int minGramos, @Min(0) int diasMin, @Min(0) int diasMax,
            @Size(max = 160) String nombreCanal, boolean activo) {
    }

    /** Lo que deja un refresco: cuántas filas se escribieron y en cuántos destinos. */
    public record RefreshDtoOut(int filas, int destinos, String detalle) {
    }

    /**
     * El listado, con los filtros que se usan de verdad al mirar esta pantalla.
     *
     * <p>Todos opcionales y combinables: por destino para comprobar un país concreto, por canal para
     * comparar el mismo canal entre países, {@code soloViejas} para encontrar lo que el cron no está
     * refrescando y {@code soloDesviadas} para lo que dejó de ser una recta.
     */
    @Operation(summary = "Lista la tarifa guardada, con filtros")
    @GetMapping
    public ResponseEntity<List<CarrierRateDtoOut>> list(@RequestParam(required = false) String country,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false, defaultValue = "false") boolean soloViejas,
            @RequestParam(required = false, defaultValue = "false") boolean soloDesviadas,
            @RequestParam(required = false, defaultValue = "false") boolean incluirInactivas,
            @RequestParam(required = false) String carrier) {
        List<UUID> oldOnes = rateService.staleOnes().stream().map(CarrierRateEntity::getId).toList();
        return ResponseEntity.ok(repository.findAllByOrderByCarrierAscCountryCodeAscChannelCodeAscUpToGramsAsc()
                .stream().filter(e -> incluirInactivas || e.isActive())
                .filter(e -> carrier == null || carrier.isBlank() || e.getCarrier().equalsIgnoreCase(carrier.trim()))
                .filter(e -> country == null || country.isBlank()
                        || e.getCountryCode().equalsIgnoreCase(country.trim()))
                .filter(e -> channel == null || channel.isBlank()
                        || e.getChannelCode().equalsIgnoreCase(channel.trim()))
                .filter(e -> !soloViejas || oldOnes.contains(e.getId()))
                .filter(e -> !soloDesviadas || e.getDeviationRmb().compareTo(BigDecimal.ZERO) > 0)
                .map(e -> CarrierRateDtoOut.from(e, oldOnes.contains(e.getId())))
                .sorted(Comparator.comparing(CarrierRateDtoOut::carrier).thenComparing(CarrierRateDtoOut::countryCode)
                        .thenComparing(CarrierRateDtoOut::channelCode))
                .toList());
    }

    /**
     * Fuerza la medición de UN destino, con todos los transportistas que lo sirven.
     *
     * <p>Se mide con todos y no con uno a propósito: quien pulsa esto acaba de ver que un precio no
     * cuadra, y si solo se remidiera un transportista el otro seguiría cotizando con la tarifa vieja sin
     * que nada lo dijera.
     */
    @Operation(summary = "Vuelve a medir la tarifa de un destino")
    @PostMapping("/refresh/{country}")
    public ResponseEntity<RefreshDtoOut> refreshOne(@PathVariable String country) {
        int rows = syncService.refreshDestination(country.trim().toUpperCase(Locale.ROOT));
        rateService.invalidate();
        return ResponseEntity.ok(new RefreshDtoOut(rows, rows > 0 ? 1 : 0,
                rows > 0
                        ? ShippingMessage.RATES_MEASURED.of(LocaleHolder.get())
                        : ShippingMessage.NO_USABLE_CHANNEL.of(LocaleHolder.get())));
    }

    /**
     * Fuerza la medición de TODOS los destinos abiertos.
     *
     * <p>Tarda unos minutos —tres llamadas por destino— y por eso no se llama desde ningún camino de
     * compra. Corre en el hilo de la petición a propósito: quien lo pulsa quiere ver el resultado.
     */
    @Operation(summary = "Vuelve a medir la tarifa de todos los destinos abiertos")
    @PostMapping("/refresh")
    public ResponseEntity<RefreshDtoOut> refreshAll() {
        syncService.refreshAllNow();
        List<CarrierRateEntity> rows = repository.findByActiveTrue();
        long destinations = rows.stream().map(CarrierRateEntity::getCountryCode).distinct().count();
        return ResponseEntity.ok(new RefreshDtoOut(rows.size(), (int) destinations,
                ShippingMessage.RATES_MEASURED.of(LocaleHolder.get())));
    }

    @Operation(summary = "Crea o corrige a mano una fila de tarifa")
    @PutMapping
    public ResponseEntity<CarrierRateDtoOut> upsert(@Valid @RequestBody UpsertCarrierRateDtoIn in) {
        String carrier = in.carrier().trim().toUpperCase(Locale.ROOT);
        String channel = in.channelCode().trim().toUpperCase(Locale.ROOT);
        String country = in.countryCode().trim().toUpperCase(Locale.ROOT);
        CarrierRateEntity fila = repository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndUpToGrams(carrier, channel,
                        country, in.hastaGramos())
                .orElseGet(() -> CarrierRateEntity.builder().carrier(carrier).channelCode(channel).countryCode(country)
                        .upToGrams(in.hastaGramos()).deviationRmb(BigDecimal.ZERO).build());
        fila.setRegistrationRmb(in.registroRmb());
        fila.setPricePerKgRmb(in.precioRmbKg());
        fila.setMinGrams(in.minGramos());
        fila.setMinDays(in.diasMin());
        fila.setMaxDays(in.diasMax());
        fila.setChannelName(in.nombreCanal());
        fila.setActive(in.activo());
        CarrierRateEntity stored = repository.save(fila);
        rateService.invalidate();
        return ResponseEntity.ok(CarrierRateDtoOut.from(stored, false));
    }

    /**
     * Borra una fila.
     *
     * <p>Borrar no deja el destino sin tarifa para siempre: el siguiente refresco la vuelve a medir. Si
     * lo que se quiere es que un canal NO se ofrezca, se desactiva —o se saca de la lista de canales
     * permitidos—, porque borrarlo solo lo quita hasta la próxima pasada del cron.
     */
    @Operation(summary = "Borra una fila de tarifa")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        repository.deleteById(id);
        rateService.invalidate();
        return ResponseEntity.noContent().build();
    }
}
