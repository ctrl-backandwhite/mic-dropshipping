package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.Poll;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierRateRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Mide la tarifa del transportista y la guarda como la recta que es.
 *
 * <p>Por cada destino basta <b>una llamada por peso de sondeo</b>, no una por canal: {@code
 * price-trial} devuelve de golpe lo que cotizan todos. Con tres pesos se despeja la recta de cada
 * canal y sobra un punto para comprobar que de verdad lo es.
 *
 * <p>Los pesos de sondeo no son arbitrarios:
 * <ul>
 *   <li><b>50 g</b> cae por debajo del mínimo facturable de los canales que lo tienen, que es como se
 *       detecta que existe;</li>
 *   <li><b>500 g y 1.500 g</b> van los dos dentro del primer tramo —el contrato limita el bulto a
 *       2 kg— y son los que dan la pendiente y el registro.</li>
 * </ul>
 *
 * <p><b>Se sondea sin dimensiones a propósito.</b> Lo que se busca es la tarifa por peso limpia; el
 * volumétrico lo aplica después quien cotiza, con el divisor de cada canal. Mandar una caja aquí
 * mezclaría las dos cosas y la recta saldría torcida.
 *
 * <p>Si los tres puntos no encajan en una recta, la fila se guarda igual con el desvío anotado: es
 * preferible una tarifa aproximada y marcada a no tener ninguna, porque el llamante siempre puede
 * contrastar en vivo. Lo que no se puede es no enterarse.
 */
@Slf4j
@Service
public class CarrierRateSyncService {

    /**
     * Pesos con los que se sondea cada destino, en gramos.
     *
     * <p>No es una rejilla redonda: son <b>los pesos que de verdad tiene el catálogo</b>, más los
     * extremos del tramo. En los pesos medidos la tarifa sale exacta y entre ellos se interpola, así
     * que medir donde están los productos es lo que hace que un pedido real no pague un céntimo de
     * más ni de menos. Los veinticinco más repetidos cubren el 75,7 % de las 38.326 variantes
     * activas, y de ahí salen el 120, el 150, el 210 o el 460 que a primera vista sobran.
     *
     * <p>Esto nació de medir: con una rejilla redonda quedaban 22 desvíos, todos en pesos
     * intermedios, de hasta 1,75 RMB por envío.
     *
     * <p>Los que pasan de 2 kg son para el peso VOLUMÉTRICO (30-dic-2026): un bulto lleva 2 kg reales como mucho, pero
     * puede facturar más. 10.500 g es lo que factura la caja máxima, 60 × 40 × 35 cm entre 8000.
     *
     * <p>El precio por kilo de algunas líneas salta al pasar de 2 kg y de 5 kg (España, 86 → 89 RMB/kg): los pesos
     * pegados al salto evitan que la recta lo reparta por todo el tramo y se cobre hasta 6 RMB de menos.
     */
    private static final int[] POLLS = {1, 10, 50, 100, 120, 150, 160, 200, 210, 220, 240, 250, 300, 350, 400, 450, 460,
            500, 600, 650, 700, 750, 800, 900, 1_000, 1_100, 1_200, 1_300, 1_400, 1_500, 1_600, 1_700, 1_800, 1_900,
            2_000, 2_010, 2_100, 2_500, 3_000, 4_000, 5_000, 5_010, 5_100, 7_500, 10_500};

    /**
     * Dos pesos que delatan si el canal redondea: caen en el mismo escalón de 100 g.
     *
     * <p>Si cuestan lo mismo, el transportista no está tarifando el peso real sino el del escalón —
     * medido en Emiratos, donde cualquier bulto de 110 a 200 g cuesta 36,60. Y si cuestan distinto,
     * cotiza de forma continua, que es lo que hacen España, Alemania, Suecia, Francia y EE.UU.
     */
    private static final int LOW_SUSPICION_STEP = 101;
    private static final int HIGH_SUSPICION_STEP = 200;

    /** El escalón que se asigna al detectarlo. Es el que publica el transportista en su hoja. */
    private static final int DETECTED_STEP = 100;

    /**
     * El otro escalón que existe: diez gramos.
     *
     * <p>Jordania lo delató. Su tarifa salía 0,60 RMB por debajo de la real en TODOS los pesos de
     * comprobación y en los tres canales — 135, 175, 275, 375, 475, 675 y 875 g—, y un desvío que no
     * crece con el peso no es una pendiente mal ajustada. Su pendiente son 119 RMB/kg, o sea 0,119 por
     * gramo, y 0,60 / 0,119 son exactamente <b>cinco gramos</b>: los que le faltan a cada uno de esos
     * pesos para llegar a su decena. Se cobraba de MENOS en todo bulto cuyo peso no fuera múltiplo
     * de diez.
     */
    private static final int FINE_STEP = 10;

    /**
     * Los dos puntos de la rejilla con los que se despeja la pendiente cerca del sondeo de los 101 g.
     *
     * <p>Son los que convierten el escalón fino en gratis: con ellos y el 101 que ya se pide para el
     * escalón de 100, se sabe si el 101 cotiza como la recta en 101 o como la recta en 110, sin una
     * sola llamada de más.
     */
    private static final int LOW_SUPPORT = 100;
    private static final int HIGH_SUPPORT = 120;

    /** Cuánto puede separarse el 101 medido de la hipótesis para darla por buena. */
    private static final BigDecimal KEY_PREFIX = new BigDecimal("0.02");

    /** Y cuánto tiene que separarse de la otra para que la elección signifique algo. */
    private static final BigDecimal DISCARD = new BigDecimal("0.05");

    /**
     * TODOS los transportistas, no «el» transportista.
     *
     * <p>Antes esto recibía la clase concreta de YunExpress, porque el método que mide
     * ({@code sondeaTarifaRmb}) solo existía allí. Eso tenía dos consecuencias: un segundo
     * transportista no podía tener tarifa guardada —cotizaría en vivo siempre, que es la latencia que
     * esta tabla vino a quitar—, y doblar el servicio en una prueba con la interfaz dejaba este
     * refresco sin arrancar. El sondeo está ahora en el puerto, con valor por defecto vacío para quien
     * no sepa medirse.
     */
    private final List<ShippingCarrier> carriers;
    private final CarrierShippingZoneRepository zoneRepository;
    private final CarrierRateRepository rateRepository;
    private final CarrierRateService rateService;

    /**
     * La transacción de ESCRITURA, abierta a mano y lo más tarde posible.
     *
     * <p>Antes el método entero iba anotado, y eso mantenía una conexión de la base tomada durante los
     * treinta y seis sondeos al transportista — entre treinta y sesenta segundos por destino sin
     * ejecutar una sola consulta. Hikari lo denunciaba en producción como fuga («Apparent connection
     * leak detected», umbral de 30 s) y tenía razón: no es una fuga, pero es una conexión del pool
     * retenida durante entrada y salida de red ajena. Con 52 destinos por pasada y una pasada cada tres
     * horas, eso es media hora larga de conexión ocupada para nada.
     */
    private final TransactionTemplate transaction;

    public CarrierRateSyncService(List<ShippingCarrier> carriers, CarrierShippingZoneRepository zoneRepository,
            CarrierRateRepository rateRepository, CarrierRateService rateService,
            PlatformTransactionManager transactionManager) {
        this.carriers = List.copyOf(carriers);
        this.zoneRepository = zoneRepository;
        this.rateRepository = rateRepository;
        this.rateService = rateService;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Interruptor del cron. La clave neutra manda, y la vieja de YunExpress queda como respaldo para no
     * romper los despliegues que ya la tienen puesta ({@code YUNEXPRESS_RATE_SYNC_ENABLED}).
     */
    @Value("${nexadrop.fulfillment.rate-sync-enabled:${nexadrop.yunexpress.rate-sync-enabled:false}}")
    private boolean enabled;

    /**
     * Refresca la tarifa de todos los destinos abiertos.
     *
     * <p>La cadencia vive en configuración y por defecto es <b>cada tres horas</b>, al minuto 10:
     * ocho pasadas al día, decididas con el dueño. Son unas 156 llamadas por pasada —tres por destino,
     * porque cada una devuelve ya todos los canales—, así que el día sale por 1.250 largas.
     *
     * <p>Lo que compra esa frecuencia es el desfase máximo: una subida de tarifas se cobra con la
     * anterior como mucho durante tres horas. El contenedor va en UTC, sin {@code TZ}.
     */
    @Scheduled(cron = "${nexadrop.fulfillment.rate-sync-cron:${nexadrop.yunexpress.rate-sync-cron:0 10 */3 * * *}}")
    /*-
     * Son 36 llamadas por destino y 52 destinos. Multiplicarlo por el número de réplicas es gastar la
     * cuota del transportista otras tantas veces. Y tarda de 30 a 60 s por destino, de ahí la hora de
     * margen.
     */
    @SchedulerLock(name = "refrescar-tarifa-del-transportista", lockAtMostFor = "PT60M", lockAtLeastFor = "PT1M")
    public void refreshAll() {
        if (!enabled) {
            log.debug("Refresco de tarifas desactivado (nexadrop.fulfillment.rate-sync-enabled)");
            return;
        }
        refreshAllNow();
    }

    /**
     * El barrido, sin mirar si el cron está habilitado.
     *
     * <p>Lo separa del anterior porque el interruptor gobierna la tarea PROGRAMADA, no la capacidad de
     * medir: quien pulsa «refrescar» en el panel quiere medir ahora, y que no pase nada sin decir por
     * qué sería el peor de los comportamientos.
     */
    public void refreshAllNow() {
        int rows = 0;
        int failed = 0;
        for (ShippingCarrier t : carriers) {
            List<CarrierShippingZoneEntity> destinations = zoneRepository
                    .findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(t.name());
            log.info("Refrescando la tarifa de {} para {} destinos", t.name(), destinations.size());
            for (CarrierShippingZoneEntity destination : destinations) {
                try {
                    rows += measure(t, destination.getCountryCode());
                } catch (RuntimeException e) {
                    // Un destino que falla no puede llevarse el barrido entero: los demás siguen con su
                    // tarifa buena y este se queda con la anterior, que ya es mejor que ninguna. Y un
                    // transportista caído no puede llevarse la tarifa de los otros.
                    failed++;
                    log.warn("No se pudo medir la tarifa de {} a {}: {}", t.name(), destination.getCountryCode(),
                            e.getMessage());
                }
            }
        }
        rateService.invalidate();
        log.info("Tarifa refrescada: {} filas, {} destinos fallados", rows, failed);
    }

    /**
     * Mide un destino y deja sus filas al día.
     *
     * <p><b>Primero se mide y después se escribe, y no al revés.</b> La medición son treinta y seis
     * llamadas al transportista y no toca la base ni una vez; la escritura son unas pocas decenas de
     * filas y no sale de la máquina. Mezclarlas en una sola transacción —como estaba— ataba una
     * conexión del pool al tiempo de respuesta de YunExpress.
     *
     * <p>La transacción sigue envolviendo el destino ENTERO porque sus tramos se leen juntos: un corte
     * a mitad dejaría los primeros cien gramos con la tarifa nueva y el resto con la vieja, que es
     * justo la mezcla que hace cotizar un importe plausible y falso.
     *
     * @return cuántas filas se escribieron
     */
    public int refreshDestination(String country) {
        int rows = 0;
        for (ShippingCarrier t : carriers) {
            if (!t.isSupported(country)) {
                continue;
            }
            rows += measure(t, country);
        }
        rateService.invalidate();
        return rows;
    }

    /**
     * Mide ese destino con ESE transportista y deja sus filas al día.
     *
     * <p>Se mide por transportista y no «por destino» porque un destino lo pueden servir los dos con
     * canales y precios distintos: medirlo una vez y guardar el resultado sin decir de quién es era
     * exactamente lo que hacía que las dos tarifas se pisaran.
     */
    private int measure(ShippingCarrier t, String country) {
        Map<String, Measure> byChannel = probe(t, country);
        if (byChannel.isEmpty()) {
            // Un transportista que no sabe medirse —o que no cotiza ese destino— no deja filas. No es un
            // fallo: cotizará en vivo o por la tarifa de reserva de su cobertura.
            return 0;
        }
        Map<String, Integer> steps = detectSteps(t, country, byChannel);
        Integer writtenOnes = transaction.execute(status -> persist(t.name(), country, byChannel, steps));
        return writtenOnes == null ? 0 : writtenOnes;
    }

    /** Vuelca a la base lo ya medido. Dentro de la transacción, y sin hablar con nadie de fuera. */
    private int persist(String carrier, String country, Map<String, Measure> byChannel, Map<String, Integer> steps) {
        int writtenOnes = 0;
        for (Map.Entry<String, Measure> e : byChannel.entrySet()) {
            int step = steps.getOrDefault(e.getKey(), 0);
            List<Tier> tiers = fit(e.getValue().points(), step);
            for (Tier tier : tiers) {
                store(carrier, e.getKey(), country, tier, e.getValue(), step);
                writtenOnes++;
            }
            withdrawNoLongerPresent(carrier, e.getKey(), country, tiers);
        }
        return writtenOnes;
    }

    /**
     * Borra los tramos de ese canal que esta medición NO ha producido.
     *
     * <p>Sin esto, guardar era solo un upsert y un tramo viejo sobrevivía para siempre. Y no es
     * teórico: el 19-oct-2026 un sondeo de 120 g no devolvió FZZXR para Alemania, así que {@code
     * ajusta} emparejó el 100 con el 150 —saltándose el hueco— y escribió ahí una recta distinta,
     * mientras el tramo de 120 de una pasada anterior seguía en la tabla. El resultado era una
     * escalera hecha de dos mediciones que no encajan: 135 g se cobraba a 31,02 cuando el
     * transportista pasa 30,72. Había tres marcas de tiempo distintas en 35 tramos del mismo canal.
     *
     * <p>Se borra <b>solo de los canales que esta pasada SÍ ha medido</b>. Un canal que no haya
     * contestado conserva lo suyo: una tarifa de hace tres horas sirve, y ninguna no.
     *
     * <p>Y nunca por encima del último peso medido: ahí no hay dos rectas que se mezclen, y si fallan los sondeos altos
     * de una pasada los paquetes voluminosos se quedarían sin envío hasta la siguiente.
     */
    private void withdrawNoLongerPresent(String carrier, String channel, String country, List<Tier> tiers) {
        Set<Integer> inForceOnes = tiers.stream().map(Tier::upToGrams).collect(Collectors.toSet());
        int heaviest = tiers.stream().mapToInt(Tier::upToGrams).max().orElse(0);
        List<CarrierRateEntity> leftover = rateRepository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, channel, country)
                .stream().filter(f -> f.getUpToGrams() <= heaviest && !inForceOnes.contains(f.getUpToGrams())).toList();
        if (!leftover.isEmpty()) {
            log.info("El canal {} de {} a {} deja {} tramos que ya no mide", channel, carrier, country,
                    leftover.size());
            rateRepository.deleteAll(leftover);
        }
    }

    /**
     * Qué canales de ese destino redondean el peso, y a cuánto.
     *
     * <p>Cuesta UNA llamada por destino, no una por canal: la respuesta ya trae lo que cotizan todos.
     * Y solo una porque el otro extremo de la comparación —los 200 g— ya está en la rejilla de
     * sondeo; pedirlo de nuevo sería pagar dos veces por el mismo dato.
     */
    private Map<String, Integer> detectSteps(ShippingCarrier t, String country, Map<String, Measure> byChannel) {
        Map<String, Poll> unsubscribed = t.probeRateRmb(country, LOW_SUSPICION_STEP);
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Measure> e : byChannel.entrySet()) {
            Poll b = unsubscribed.get(e.getKey());
            Map<Integer, BigDecimal> points = e.getValue().points();
            int step = 0;
            if (b != null) {
                BigDecimal signUp = points.get(HIGH_SUSPICION_STEP);
                if (signUp != null && b.amountRmb().compareTo(signUp) == 0) {
                    step = DETECTED_STEP;
                } else if (stepFinely(b.amountRmb(), points)) {
                    step = FINE_STEP;
                }
            }
            if (step > 0) {
                log.info("El canal {} de {} a {} tarifa por escalones de {} g", e.getKey(), t.name(), country, step);
            }
            out.put(e.getKey(), step);
        }
        return out;
    }

    /**
     * ¿Redondea este canal a decenas de gramo?
     *
     * <p>Se pregunta al único punto que lo distingue: los 101 g. Si el canal no redondea, cuestan lo
     * que dice la recta en 101; si redondea a diez, cuestan lo que la recta dice en 110. Entre las dos
     * hipótesis hay nueve gramos de pendiente —más de un yuan en el canal más barato—, así que la
     * elección no es un empate que haya que desempatar con un umbral fino.
     *
     * <p>Se exige <b>las dos cosas</b>: que clave con la hipótesis del escalón y que se aleje de la
     * otra. Con solo lo primero, un canal cuya pendiente fuese casi plana daría escalón siempre —y
     * ponerle escalón a quien no lo tiene cobra de MÁS, que es el error que no se puede permitir.
     */
    private static boolean stepFinely(BigDecimal measuredAt101, Map<Integer, BigDecimal> points) {
        BigDecimal low = points.get(LOW_SUPPORT);
        BigDecimal height = points.get(HIGH_SUPPORT);
        if (low == null || height == null || height.compareTo(low) <= 0) {
            return false;
        }
        BigDecimal perGram = height.subtract(low).divide(BigDecimal.valueOf(HIGH_SUPPORT - LOW_SUPPORT), 8,
                RoundingMode.HALF_UP);
        BigDecimal ifNotRounded = low.add(perGram.multiply(BigDecimal.ONE));
        BigDecimal ifRoundsToTen = low.add(perGram.multiply(BigDecimal.valueOf(FINE_STEP)));
        BigDecimal roundedShare = measuredAt101.subtract(ifRoundsToTen).abs();
        BigDecimal unroundedShare = measuredAt101.subtract(ifNotRounded).abs();
        return roundedShare.compareTo(KEY_PREFIX) <= 0 && unroundedShare.compareTo(DISCARD) > 0;
    }

    /** Lo que cotiza cada canal en cada peso de sondeo, más su nombre y su plazo. */
    private Map<String, Measure> probe(ShippingCarrier t, String country) {
        Map<String, Measure> byChannel = new LinkedHashMap<>();
        for (int grams : POLLS) {
            t.probeRateRmb(country, grams)
                    .forEach((channel, s) -> byChannel
                            .computeIfAbsent(channel.toUpperCase(Locale.ROOT),
                                    k -> new Measure(new LinkedHashMap<>(), s.name(), s.diasMin(), s.diasMax()))
                            .points().put(grams, s.amountRmb()));
        }
        return byChannel;
    }

    /** Los puntos medidos de un canal, con lo que hay que enseñar junto al precio. */
    private record Measure(Map<Integer, BigDecimal> points, String name, int diasMin, int diasMax) {
    }

    /**
     * La tarifa de un canal partida en TRAMOS, uno entre cada dos pesos medidos.
     *
     * <p>Se hace así porque <b>la tarifa no es una sola recta en todos los destinos</b>: medido el
     * 16-oct-2026, España y Alemania sí lo son, pero Suecia, Polonia, Israel, Francia, Países Bajos y
     * Suiza cambian de precio por kilo en los primeros cientos de gramos. Una sola recta dejaba
     * desvíos de hasta 4,85 RMB por envío, y siempre cobrando de menos.
     *
     * <p>Con un tramo entre cada par de puntos medidos, la recta de cada tramo pasa <b>exactamente</b>
     * por sus dos extremos, así que dentro de él la interpolación no puede equivocarse mientras la
     * tarifa sea lineal a tramos — que es como la publica el transportista en su hoja.
     *
     * <p>El primer tramo, de cero al peso más bajo, va con pendiente cero: ahí lo que cobra el canal
     * es su mínimo facturable, y modelarlo como una recta que arranca en cero cobraría de menos los
     * bultos muy ligeros.
     */
    private List<Tier> fit(Map<Integer, BigDecimal> points, int step) {
        // Un canal que escalona cobra por el peldaño, no por el peso: sondear 1.250 g en uno que
        // redondea a 100 devuelve el precio de 1.300, así que ese punto MIENTE sobre su propio peso.
        // Dejarlo dentro tuerce la recta del tramo y hace que 1.100 salga a 103,76 cuando el carrier
        // pasa 102,30. Se queda solo con los pesos que caen justo en un peldaño.
        List<Integer> weights = new ArrayList<>(points.keySet());
        if (step > 0) {
            weights = new ArrayList<>(weights.stream().filter(g -> g % step == 0).toList());
        }
        weights.sort(Integer::compareTo);
        if (weights.size() < 2) {
            return List.of();
        }
        List<Tier> tiers = new ArrayList<>();
        // De 0 al primer peso medido: lo que cobre ahí es el suelo del canal.
        int first = weights.get(0);
        tiers.add(new Tier(first, points.get(first).setScale(2, RoundingMode.HALF_UP), BigDecimal.ZERO.setScale(2)));
        for (int i = 1; i < weights.size(); i++) {
            int from = weights.get(i - 1);
            int until = weights.get(i);
            BigDecimal kgs = BigDecimal.valueOf(until - from).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
            if (kgs.signum() == 0) {
                continue;
            }
            BigDecimal pricePerKg = points.get(until).subtract(points.get(from)).divide(kgs, 4, RoundingMode.HALF_UP);
            BigDecimal record = points.get(until).subtract(pricePerKg
                    .multiply(BigDecimal.valueOf(until).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP)));
            tiers.add(new Tier(until, record.setScale(2, RoundingMode.HALF_UP),
                    pricePerKg.setScale(2, RoundingMode.HALF_UP)));
        }
        return tiers;
    }

    private void store(String carrier, String channel, String country, Tier tier, Measure measure, int stepGrams) {
        CarrierRateEntity row = rateRepository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndUpToGrams(carrier, channel,
                        country, tier.upToGrams())
                .orElseGet(() -> CarrierRateEntity.builder().carrier(carrier).channelCode(channel)
                        .countryCode(country.toUpperCase(Locale.ROOT)).upToGrams(tier.upToGrams()).build());
        row.setRegistrationRmb(tier.record());
        row.setPricePerKgRmb(tier.pricePerKg());
        // El suelo del canal ya lo representa el primer tramo, con su pendiente a cero.
        row.setMinGrams(0);
        row.setStepGrams(stepGrams);
        // Se sella SIEMPRE, cambie o no el precio: es lo que distingue «medido hace un rato» de
        // «lleva dos días sin tocarse», y de paso deja la fila sucia para que el UPDATE se emita.
        row.setMeasuredAt(Instant.now());
        row.setDeviationRmb(BigDecimal.ZERO);
        row.setChannelName(measure.name());
        row.setMinDays(measure.diasMin());
        row.setMaxDays(measure.diasMax());
        row.setActive(true);
        rateRepository.save(row);
    }

    /** Un tramo de la tarifa: hasta qué peso llega y qué recta lo describe. */
    private record Tier(int upToGrams, BigDecimal record, BigDecimal pricePerKg) {
    }
}
