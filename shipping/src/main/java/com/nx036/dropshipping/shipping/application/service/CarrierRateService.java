package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierRateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Cuánto cuesta un bulto por un canal a un destino, SIN preguntárselo al transportista.
 *
 * <p>La tarifa de YunExpress es una recta —{@code registro + precio_por_kg x max(peso, mínimo)}—, así
 * que basta guardar sus tres parámetros por canal, país y tramo y calcular aquí. Son unas 260 filas:
 * se tienen enteras en memoria y responder cuesta una multiplicación, lo que permite enseñar el porte
 * en un listado de 24 productos sin 24 llamadas ni 24 consultas. Quien lo refresca es
 * {@link CarrierRateSyncService}.
 *
 * <p><b>La caché se refresca sola al leerla.</b> No hay invalidación por eventos a propósito: el dato
 * cambia tres veces al día y varias réplicas lo refrescan cada una por su cuenta, que es más simple
 * que coordinarlas y cuesta una consulta cada pocos minutos.
 *
 * <p><b>Lo que esta clase NO hace es decidir el peso.</b> El peso facturable —real contra volumétrico,
 * con el divisor de cada canal— lo calcula quien cotiza; aquí llega ya resuelto. Mezclar las dos cosas
 * fue justo lo que hizo que un canal vacío cobrara un 39 % de más.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CarrierRateService {

    /** Cada cuánto se releen las filas. Corto: la tabla es diminuta y la consulta, trivial. */
    private static final Duration CACHE_VALIDITY = Duration.ofMinutes(5);

    /**
     * A partir de cuándo una tarifa se considera vieja.
     *
     * <p>El refresco va cada tres horas. Con diez se han perdido tres pasadas seguidas y eso ya no es
     * un tropiezo puntual: el cron no está corriendo.
     */
    private static final Duration TOO_OLD = Duration.ofHours(10);

    private final CarrierRateRepository repository;

    /** Lo leído, y cuándo se leyó. Una sola referencia para que el cambio sea atómico. */
    private final AtomicReference<Cache> cache = new AtomicReference<>(Cache.clear());

    /**
     * Lo leído, indexado por {@code PAÍS} y dentro por canal, y con los tramos de cada canal YA
     * ORDENADOS por su techo.
     *
     * <p>Se indexa al cargar y no al consultar porque la tabla son casi tres mil filas y se lee miles
     * de veces entre refresco y refresco: ordenar en cada consulta sería repetir el mismo trabajo para
     * responder siempre lo mismo. Así, dar con el tramo de un peso es recorrer los dieciséis de su
     * canal, no filtrar la tabla entera.
     */
    /**
     * A qué transportista y a qué país corresponde un grupo de tarifas.
     *
     * <p>Antes la caché se indexaba solo por país, y con dos transportistas eso mezcla en el mismo
     * cubo los canales de los dos: el checkout podía cotizar un canal de uno con la tarifa del otro sin
     * que nada diera error. El transportista entra en la clave, no al lado.
     */
    private record Destination(String carrier, String country) {

        static Destination de(String carrier, String country) {
            return new Destination(norm(carrier), norm(country));
        }

        private static String norm(String v) {
            return v == null ? "" : v.trim().toUpperCase(Locale.ROOT);
        }
    }

    private record Cache(Map<Destination, Map<String, List<CarrierRateEntity>>> byDestination, Instant leidoEn) {

        static Cache clear() {
            return new Cache(Map.of(), Instant.EPOCH);
        }

        boolean isExpired() {
            return Duration.between(leidoEn, Instant.now()).compareTo(CACHE_VALIDITY) > 0;
        }
    }

    /**
     * Lo que cuesta ese peso facturable por ese canal a ese país, en RMB.
     *
     * <p>Vacío cuando no hay tarifa medida para esa pareja, que es distinto de que cueste cero: el
     * llamante debe tratarlo como «no sé», no como «gratis».
     */
    public Optional<BigDecimal> freightRmb(String carrier, String channel, String country, int billableGrams) {
        return rateFor(carrier, channel, country, billableGrams).map(t -> calcula(t, billableGrams));
    }

    /** Hasta dónde se busca el final de un escalón: los que hay son de 10 y de 100 g. */
    private static final int ESCALON_MAXIMO = 100;

    /**
     * Cuántos gramos más admite el bulto por EXACTAMENTE el mismo precio. Cero donde cada gramo cuenta (España).
     *
     * <p>Solo es positivo donde el transportista tarifa en escalera (Emiratos, de 100 en 100 g) o por debajo de su
     * mínimo facturable. Se pregunta a la propia tarifa en vez de suponer el tamaño del escalón: prometer «sin pagar
     * más» donde no es cierto sería enseñar un importe y cobrar otro.
     */
    public int gramsAtSamePrice(String carrier, String channel, String country, int billableGrams) {
        BigDecimal actual = freightRmb(carrier, channel, country, billableGrams).orElse(null);
        if (actual == null) {
            return 0;
        }
        int freeOnes = 0;
        while (freeOnes < ESCALON_MAXIMO && freightRmb(carrier, channel, country, billableGrams + freeOnes + 1)
                .filter(f -> f.compareTo(actual) == 0).isPresent()) {
            freeOnes++;
        }
        return freeOnes;
    }

    /**
     * La fila que aplica a ese peso: el primer tramo cuyo techo lo alcanza.
     *
     * <p>Vacío si el peso pasa del último tramo medido. Devolver ahí la recta del último extrapolada
     * sería inventarse una tarifa que el transportista no ha dado.
     */
    public Optional<CarrierRateEntity> rateFor(String carrier, String channel, String country, int grams) {
        if (channel == null || channel.isBlank() || country == null || country.isBlank()) {
            return Optional.empty();
        }
        // Los tramos vienen ordenados de la caché, así que el primero que cubre el peso es el suyo.
        return tiersOf(carrier, country, channel).stream().filter(t -> grams <= t.getUpToGrams()).findFirst();
    }

    /** Los canales de ESE transportista con tarifa medida a ese destino. */
    public List<String> channelsOf(String carrier, String country) {
        if (country == null || country.isBlank()) {
            return List.of();
        }
        return List.copyOf(inForce().byDestination().getOrDefault(Destination.de(carrier, country), Map.of()).keySet());
    }

    /** Los tramos de un canal de un transportista en un destino, ordenados por techo. */
    public List<CarrierRateEntity> tiersOf(String carrier, String country, String channel) {
        if (country == null || country.isBlank() || channel == null || channel.isBlank()) {
            return List.of();
        }
        return inForce().byDestination().getOrDefault(Destination.de(carrier, country), Map.of())
                .getOrDefault(channel.trim().toUpperCase(Locale.ROOT), List.of());
    }

    /** Todas las tarifas vigentes de un transportista en un destino, tramos incluidos. */
    public List<CarrierRateEntity> ofDestination(String carrier, String country) {
        if (country == null || country.isBlank()) {
            return List.of();
        }
        return inForce().byDestination().getOrDefault(Destination.de(carrier, country), Map.of()).values().stream()
                .flatMap(List::stream).toList();
    }

    /**
     * El importe de la recta: {@code registro + precio_kg x max(peso redondeado, mínimo)}.
     *
     * <p><b>El redondeo va PRIMERO</b> y no es un detalle. Hay canales que no tarifan en rampa sino
     * en escalera: Emiratos con la línea de ropa cobra 36,60 por cualquier bulto de 110 a 200 g.
     * Aplicar la recta al peso sin redondear cotizaba 3,65 RMB por debajo de lo que pasa el
     * transportista, y la diferencia la ponía el margen.
     *
     * <p>Se redondea a dos decimales HALF_UP, que es lo que devuelve el transportista. Sin redondear
     * aquí, la suma de varios bultos se separaría del importe real por acumulación de decimales.
     */
    private BigDecimal calcula(CarrierRateEntity rate, int grams) {
        int billables = Math.max(Math.max(roundUpToStep(grams, rate.getStepGrams()), 1), rate.getMinGrams());
        BigDecimal kg = BigDecimal.valueOf(billables).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
        return rate.getRegistrationRmb().add(rate.getPricePerKgRmb().multiply(kg)).setScale(2, RoundingMode.HALF_UP);
    }

    /** El peso que de verdad se factura cuando el canal redondea. Escalón 0 = se cobra lo que pesa. */
    private static int roundUpToStep(int grams, int step) {
        if (step <= 0 || grams <= 0) {
            return grams;
        }
        return ((grams + step - 1) / step) * step;
    }

    /** Las tarifas que se consideran demasiado viejas para fiarse. Vacío es la respuesta sana. */
    @Transactional(readOnly = true)
    public List<CarrierRateEntity> staleOnes() {
        Instant limit = Instant.now().minus(TOO_OLD);
        // Por `medidoEn` y no por `updatedAt`: el segundo solo cambia cuando cambia algún campo, y
        // Hibernate no emite UPDATE si la nueva medición sale idéntica. Con el cron corriendo cada
        // tres horas, miles de filas recién medidas salían dadas por caducadas.
        return repository.findByActiveTrue().stream()
                .filter(t -> t.getMeasuredAt() == null || t.getMeasuredAt().isBefore(limit)).toList();
    }

    /** Obliga a releer en la próxima consulta. La usa el sincronizador al terminar. */
    public void invalidate() {
        cache.set(Cache.clear());
    }

    private Cache inForce() {
        Cache actual = cache.get();
        if (!actual.isExpired()) {
            return actual;
        }
        Cache justNow = read();
        cache.set(justNow);
        return justNow;
    }

    @Transactional(readOnly = true)
    protected Cache read() {
        List<CarrierRateEntity> rows;
        try {
            rows = repository.findByActiveTrue();
        } catch (RuntimeException e) {
            // Si la base falla, se conserva lo que hubiera: una tarifa de hace un rato sirve mucho más
            // que ninguna, y el llamante ya sabe caer a la cotización en vivo si no hay nada.
            log.warn("No se pudieron leer las tarifas del transportista: {}", e.getMessage());
            return cache.get();
        }
        Map<Destination, Map<String, List<CarrierRateEntity>>> byDestination = rows.stream()
                .collect(Collectors.groupingBy(t -> Destination.de(t.getCarrier(), t.getCountryCode()),
                        Collectors.groupingBy(t -> t.getChannelCode().toUpperCase(Locale.ROOT),
                                Collectors.collectingAndThen(Collectors.toCollection(ArrayList::new), l -> {
                                    l.sort(Comparator.comparingInt(CarrierRateEntity::getUpToGrams));
                                    return List.copyOf(l);
                                }))));
        log.debug("Tarifas en memoria: {} filas, {} parejas transportista-destino", rows.size(), byDestination.size());
        return new Cache(byDestination, Instant.now());
    }
}
