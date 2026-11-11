package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.application.service.CarrierRateService;
import com.nexaplatform.dropshipping.application.service.CarrierRateSyncService;
import com.nexaplatform.dropshipping.domain.enums.NombreDePais;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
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

        static CarrierRateDtoOut from(CarrierRateEntity e, boolean vieja) {
            BigDecimal ejemplo = ejemploDe(e);
            return new CarrierRateDtoOut(e.getId(), e.getCarrier(), e.getChannelCode(), e.getCountryCode(),
                    NombreDePais.de(e.getCountryCode()), e.getNombreCanal(), e.getHastaGramos(), e.getRegistroRmb(),
                    e.getPrecioRmbKg(), e.getMinGramos(), e.getDiasMin(), e.getDiasMax(), e.getDesvioRmb(),
                    e.isActivo(), e.getMedidoEn(), ejemplo, vieja);
        }

        /** Lo que costaría medio kilo. Es la columna que hace comprensible una tabla de parámetros. */
        private static BigDecimal ejemploDe(CarrierRateEntity e) {
            int gramos = Math.max(500, e.getMinGramos());
            return e.getRegistroRmb().add(e.getPrecioRmbKg().multiply(BigDecimal.valueOf(gramos))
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
    public record RefrescoDtoOut(int filas, int destinos, String detalle) {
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
        List<UUID> viejas = rateService.lasQueEstanViejas().stream().map(CarrierRateEntity::getId).toList();
        return ResponseEntity.ok(repository.findAllByOrderByCarrierAscCountryCodeAscChannelCodeAscHastaGramosAsc()
                .stream().filter(e -> incluirInactivas || e.isActivo())
                .filter(e -> carrier == null || carrier.isBlank() || e.getCarrier().equalsIgnoreCase(carrier.trim()))
                .filter(e -> country == null || country.isBlank()
                        || e.getCountryCode().equalsIgnoreCase(country.trim()))
                .filter(e -> channel == null || channel.isBlank()
                        || e.getChannelCode().equalsIgnoreCase(channel.trim()))
                .filter(e -> !soloViejas || viejas.contains(e.getId()))
                .filter(e -> !soloDesviadas || e.getDesvioRmb().compareTo(BigDecimal.ZERO) > 0)
                .map(e -> CarrierRateDtoOut.from(e, viejas.contains(e.getId())))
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
    public ResponseEntity<RefrescoDtoOut> refreshOne(@PathVariable String country) {
        int filas = syncService.refrescaDestino(country.trim().toUpperCase(Locale.ROOT));
        rateService.invalida();
        return ResponseEntity.ok(new RefrescoDtoOut(filas, filas > 0 ? 1 : 0,
                filas > 0 ? "medido" : "ningún transportista cotizó un canal utilizable para ese destino"));
    }

    /**
     * Fuerza la medición de TODOS los destinos abiertos.
     *
     * <p>Tarda unos minutos —tres llamadas por destino— y por eso no se llama desde ningún camino de
     * compra. Corre en el hilo de la petición a propósito: quien lo pulsa quiere ver el resultado.
     */
    @Operation(summary = "Vuelve a medir la tarifa de todos los destinos abiertos")
    @PostMapping("/refresh")
    public ResponseEntity<RefrescoDtoOut> refreshAll() {
        syncService.refrescaTodoAhora();
        List<CarrierRateEntity> filas = repository.findByActivoTrue();
        long destinos = filas.stream().map(CarrierRateEntity::getCountryCode).distinct().count();
        return ResponseEntity.ok(new RefrescoDtoOut(filas.size(), (int) destinos, "medido"));
    }

    @Operation(summary = "Crea o corrige a mano una fila de tarifa")
    @PutMapping
    public ResponseEntity<CarrierRateDtoOut> upsert(@Valid @RequestBody UpsertCarrierRateDtoIn in) {
        String transportista = in.carrier().trim().toUpperCase(Locale.ROOT);
        String canal = in.channelCode().trim().toUpperCase(Locale.ROOT);
        String pais = in.countryCode().trim().toUpperCase(Locale.ROOT);
        CarrierRateEntity fila = repository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos(transportista,
                        canal, pais, in.hastaGramos())
                .orElseGet(() -> CarrierRateEntity.builder().carrier(transportista).channelCode(canal).countryCode(pais)
                        .hastaGramos(in.hastaGramos()).desvioRmb(BigDecimal.ZERO).build());
        fila.setRegistroRmb(in.registroRmb());
        fila.setPrecioRmbKg(in.precioRmbKg());
        fila.setMinGramos(in.minGramos());
        fila.setDiasMin(in.diasMin());
        fila.setDiasMax(in.diasMax());
        fila.setNombreCanal(in.nombreCanal());
        fila.setActivo(in.activo());
        CarrierRateEntity guardada = repository.save(fila);
        rateService.invalida();
        return ResponseEntity.ok(CarrierRateDtoOut.from(guardada, false));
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
        rateService.invalida();
        return ResponseEntity.noContent().build();
    }
}
