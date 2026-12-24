package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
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
    private static final Duration VIGENCIA_CACHE = Duration.ofMinutes(5);

    /**
     * A partir de cuándo una tarifa se considera vieja.
     *
     * <p>El refresco va cada tres horas. Con diez se han perdido tres pasadas seguidas y eso ya no es
     * un tropiezo puntual: el cron no está corriendo.
     */
    private static final Duration DEMASIADO_VIEJA = Duration.ofHours(10);

    private final CarrierRateRepository repository;

    /** Lo leído, y cuándo se leyó. Una sola referencia para que el cambio sea atómico. */
    private final AtomicReference<Cache> cache = new AtomicReference<>(Cache.vacia());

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
    private record Destino(String carrier, String pais) {

        static Destino de(String carrier, String pais) {
            return new Destino(norm(carrier), norm(pais));
        }

        private static String norm(String v) {
            return v == null ? "" : v.trim().toUpperCase(Locale.ROOT);
        }
    }

    private record Cache(Map<Destino, Map<String, List<CarrierRateEntity>>> porDestino, Instant leidoEn) {

        static Cache vacia() {
            return new Cache(Map.of(), Instant.EPOCH);
        }

        boolean caducada() {
            return Duration.between(leidoEn, Instant.now()).compareTo(VIGENCIA_CACHE) > 0;
        }
    }

    /**
     * Lo que cuesta ese peso facturable por ese canal a ese país, en RMB.
     *
     * <p>Vacío cuando no hay tarifa medida para esa pareja, que es distinto de que cueste cero: el
     * llamante debe tratarlo como «no sé», no como «gratis».
     */
    public Optional<BigDecimal> fleteRmb(String carrier, String canal, String pais, int gramosFacturables) {
        return tarifaPara(carrier, canal, pais, gramosFacturables).map(t -> calcula(t, gramosFacturables));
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
    public int gramosAlMismoPrecio(String carrier, String canal, String pais, int gramosFacturables) {
        BigDecimal actual = fleteRmb(carrier, canal, pais, gramosFacturables).orElse(null);
        if (actual == null) {
            return 0;
        }
        int libres = 0;
        while (libres < ESCALON_MAXIMO && fleteRmb(carrier, canal, pais, gramosFacturables + libres + 1)
                .filter(f -> f.compareTo(actual) == 0).isPresent()) {
            libres++;
        }
        return libres;
    }

    /**
     * La fila que aplica a ese peso: el primer tramo cuyo techo lo alcanza.
     *
     * <p>Vacío si el peso pasa del último tramo medido. Devolver ahí la recta del último extrapolada
     * sería inventarse una tarifa que el transportista no ha dado.
     */
    public Optional<CarrierRateEntity> tarifaPara(String carrier, String canal, String pais, int gramos) {
        if (canal == null || canal.isBlank() || pais == null || pais.isBlank()) {
            return Optional.empty();
        }
        // Los tramos vienen ordenados de la caché, así que el primero que cubre el peso es el suyo.
        return tramosDe(carrier, pais, canal).stream().filter(t -> gramos <= t.getHastaGramos()).findFirst();
    }

    /** Los canales de ESE transportista con tarifa medida a ese destino. */
    public List<String> canalesDe(String carrier, String pais) {
        if (pais == null || pais.isBlank()) {
            return List.of();
        }
        return List.copyOf(vigente().porDestino().getOrDefault(Destino.de(carrier, pais), Map.of()).keySet());
    }

    /** Los tramos de un canal de un transportista en un destino, ordenados por techo. */
    public List<CarrierRateEntity> tramosDe(String carrier, String pais, String canal) {
        if (pais == null || pais.isBlank() || canal == null || canal.isBlank()) {
            return List.of();
        }
        return vigente().porDestino().getOrDefault(Destino.de(carrier, pais), Map.of())
                .getOrDefault(canal.trim().toUpperCase(Locale.ROOT), List.of());
    }

    /** Todas las tarifas vigentes de un transportista en un destino, tramos incluidos. */
    public List<CarrierRateEntity> deDestino(String carrier, String pais) {
        if (pais == null || pais.isBlank()) {
            return List.of();
        }
        return vigente().porDestino().getOrDefault(Destino.de(carrier, pais), Map.of()).values().stream()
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
    private BigDecimal calcula(CarrierRateEntity tarifa, int gramos) {
        int facturables = Math.max(Math.max(subeAlEscalon(gramos, tarifa.getEscalonGramos()), 1),
                tarifa.getMinGramos());
        BigDecimal kg = BigDecimal.valueOf(facturables).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
        return tarifa.getRegistroRmb().add(tarifa.getPrecioRmbKg().multiply(kg)).setScale(2, RoundingMode.HALF_UP);
    }

    /** El peso que de verdad se factura cuando el canal redondea. Escalón 0 = se cobra lo que pesa. */
    private static int subeAlEscalon(int gramos, int escalon) {
        if (escalon <= 0 || gramos <= 0) {
            return gramos;
        }
        return ((gramos + escalon - 1) / escalon) * escalon;
    }

    /** Las tarifas que se consideran demasiado viejas para fiarse. Vacío es la respuesta sana. */
    @Transactional(readOnly = true)
    public List<CarrierRateEntity> lasQueEstanViejas() {
        Instant limite = Instant.now().minus(DEMASIADO_VIEJA);
        // Por `medidoEn` y no por `updatedAt`: el segundo solo cambia cuando cambia algún campo, y
        // Hibernate no emite UPDATE si la nueva medición sale idéntica. Con el cron corriendo cada
        // tres horas, miles de filas recién medidas salían dadas por caducadas.
        return repository.findByActivoTrue().stream()
                .filter(t -> t.getMedidoEn() == null || t.getMedidoEn().isBefore(limite)).toList();
    }

    /** Obliga a releer en la próxima consulta. La usa el sincronizador al terminar. */
    public void invalida() {
        cache.set(Cache.vacia());
    }

    private Cache vigente() {
        Cache actual = cache.get();
        if (!actual.caducada()) {
            return actual;
        }
        Cache recien = lee();
        cache.set(recien);
        return recien;
    }

    @Transactional(readOnly = true)
    protected Cache lee() {
        List<CarrierRateEntity> filas;
        try {
            filas = repository.findByActivoTrue();
        } catch (RuntimeException e) {
            // Si la base falla, se conserva lo que hubiera: una tarifa de hace un rato sirve mucho más
            // que ninguna, y el llamante ya sabe caer a la cotización en vivo si no hay nada.
            log.warn("No se pudieron leer las tarifas del transportista: {}", e.getMessage());
            return cache.get();
        }
        Map<Destino, Map<String, List<CarrierRateEntity>>> porDestino = filas.stream()
                .collect(Collectors.groupingBy(t -> Destino.de(t.getCarrier(), t.getCountryCode()),
                        Collectors.groupingBy(t -> t.getChannelCode().toUpperCase(Locale.ROOT),
                                Collectors.collectingAndThen(Collectors.toCollection(ArrayList::new), l -> {
                                    l.sort(Comparator.comparingInt(CarrierRateEntity::getHastaGramos));
                                    return List.copyOf(l);
                                }))));
        log.debug("Tarifas en memoria: {} filas, {} parejas transportista-destino", filas.size(), porDestino.size());
        return new Cache(porDestino, Instant.now());
    }
}
