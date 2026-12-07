package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.Sondeo;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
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
     */
    private static final int[] SONDEOS = {1, 10, 50, 100, 120, 150, 160, 200, 210, 220, 240, 250, 300, 350, 400, 450,
            460, 500, 600, 650, 700, 750, 800, 900, 1_000, 1_100, 1_200, 1_300, 1_400, 1_500, 1_600, 1_700, 1_800,
            1_900, 2_000};

    /**
     * Dos pesos que delatan si el canal redondea: caen en el mismo escalón de 100 g.
     *
     * <p>Si cuestan lo mismo, el transportista no está tarifando el peso real sino el del escalón —
     * medido en Emiratos, donde cualquier bulto de 110 a 200 g cuesta 36,60. Y si cuestan distinto,
     * cotiza de forma continua, que es lo que hacen España, Alemania, Suecia, Francia y EE.UU.
     */
    private static final int ESCALON_SOSPECHA_BAJA = 101;
    private static final int ESCALON_SOSPECHA_ALTA = 200;

    /** El escalón que se asigna al detectarlo. Es el que publica el transportista en su hoja. */
    private static final int ESCALON_DETECTADO = 100;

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
    private static final int ESCALON_FINO = 10;

    /**
     * Los dos puntos de la rejilla con los que se despeja la pendiente cerca del sondeo de los 101 g.
     *
     * <p>Son los que convierten el escalón fino en gratis: con ellos y el 101 que ya se pide para el
     * escalón de 100, se sabe si el 101 cotiza como la recta en 101 o como la recta en 110, sin una
     * sola llamada de más.
     */
    private static final int APOYO_BAJO = 100;
    private static final int APOYO_ALTO = 120;

    /** Cuánto puede separarse el 101 medido de la hipótesis para darla por buena. */
    private static final BigDecimal CLAVA = new BigDecimal("0.02");

    /** Y cuánto tiene que separarse de la otra para que la elección signifique algo. */
    private static final BigDecimal DESCARTA = new BigDecimal("0.05");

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
    private final List<FulfillmentProvider> transportistas;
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
    private final TransactionTemplate transaccion;

    public CarrierRateSyncService(List<FulfillmentProvider> transportistas,
            CarrierShippingZoneRepository zoneRepository, CarrierRateRepository rateRepository,
            CarrierRateService rateService, PlatformTransactionManager gestorDeTransacciones) {
        this.transportistas = List.copyOf(transportistas);
        this.zoneRepository = zoneRepository;
        this.rateRepository = rateRepository;
        this.rateService = rateService;
        this.transaccion = new TransactionTemplate(gestorDeTransacciones);
    }

    /**
     * Interruptor del cron. La clave neutra manda, y la vieja de YunExpress queda como respaldo para no
     * romper los despliegues que ya la tienen puesta ({@code YUNEXPRESS_RATE_SYNC_ENABLED}).
     */
    @Value("${nexadrop.fulfillment.rate-sync-enabled:${nexadrop.yunexpress.rate-sync-enabled:false}}")
    private boolean habilitado;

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
    public void refrescaTodo() {
        if (!habilitado) {
            log.debug("Refresco de tarifas desactivado (nexadrop.fulfillment.rate-sync-enabled)");
            return;
        }
        refrescaTodoAhora();
    }

    /**
     * El barrido, sin mirar si el cron está habilitado.
     *
     * <p>Lo separa del anterior porque el interruptor gobierna la tarea PROGRAMADA, no la capacidad de
     * medir: quien pulsa «refrescar» en el panel quiere medir ahora, y que no pase nada sin decir por
     * qué sería el peor de los comportamientos.
     */
    public void refrescaTodoAhora() {
        int filas = 0;
        int fallados = 0;
        for (FulfillmentProvider t : transportistas) {
            List<CarrierShippingZoneEntity> destinos = zoneRepository
                    .findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(t.nombre());
            log.info("Refrescando la tarifa de {} para {} destinos", t.nombre(), destinos.size());
            for (CarrierShippingZoneEntity destino : destinos) {
                try {
                    filas += mide(t, destino.getCountryCode());
                } catch (RuntimeException e) {
                    // Un destino que falla no puede llevarse el barrido entero: los demás siguen con su
                    // tarifa buena y este se queda con la anterior, que ya es mejor que ninguna. Y un
                    // transportista caído no puede llevarse la tarifa de los otros.
                    fallados++;
                    log.warn("No se pudo medir la tarifa de {} a {}: {}", t.nombre(), destino.getCountryCode(),
                            e.getMessage());
                }
            }
        }
        rateService.invalida();
        log.info("Tarifa refrescada: {} filas, {} destinos fallados", filas, fallados);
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
    public int refrescaDestino(String pais) {
        int filas = 0;
        for (FulfillmentProvider t : transportistas) {
            if (!t.isSupported(pais)) {
                continue;
            }
            filas += mide(t, pais);
        }
        rateService.invalida();
        return filas;
    }

    /**
     * Mide ese destino con ESE transportista y deja sus filas al día.
     *
     * <p>Se mide por transportista y no «por destino» porque un destino lo pueden servir los dos con
     * canales y precios distintos: medirlo una vez y guardar el resultado sin decir de quién es era
     * exactamente lo que hacía que las dos tarifas se pisaran.
     */
    private int mide(FulfillmentProvider t, String pais) {
        Map<String, Medida> porCanal = sondea(t, pais);
        if (porCanal.isEmpty()) {
            // Un transportista que no sabe medirse —o que no cotiza ese destino— no deja filas. No es un
            // fallo: cotizará en vivo o por la tarifa de reserva de su cobertura.
            return 0;
        }
        Map<String, Integer> escalones = detectaEscalones(t, pais, porCanal);
        Integer escritas = transaccion.execute(estado -> persiste(t.nombre(), pais, porCanal, escalones));
        return escritas == null ? 0 : escritas;
    }

    /** Vuelca a la base lo ya medido. Dentro de la transacción, y sin hablar con nadie de fuera. */
    private int persiste(String carrier, String pais, Map<String, Medida> porCanal, Map<String, Integer> escalones) {
        int escritas = 0;
        for (Map.Entry<String, Medida> e : porCanal.entrySet()) {
            int escalon = escalones.getOrDefault(e.getKey(), 0);
            List<Tramo> tramos = ajusta(e.getValue().puntos(), escalon);
            for (Tramo tramo : tramos) {
                guarda(carrier, e.getKey(), pais, tramo, e.getValue(), escalon);
                escritas++;
            }
            retiraLosQueYaNoSalen(carrier, e.getKey(), pais, tramos);
        }
        return escritas;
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
     */
    private void retiraLosQueYaNoSalen(String carrier, String canal, String pais, List<Tramo> tramos) {
        Set<Integer> vigentes = tramos.stream().map(Tramo::hastaGramos).collect(Collectors.toSet());
        List<CarrierRateEntity> sobran = rateRepository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(carrier, canal, pais).stream()
                .filter(f -> !vigentes.contains(f.getHastaGramos())).toList();
        if (!sobran.isEmpty()) {
            log.info("El canal {} de {} a {} deja {} tramos que ya no mide", canal, carrier, pais, sobran.size());
            rateRepository.deleteAll(sobran);
        }
    }

    /**
     * Qué canales de ese destino redondean el peso, y a cuánto.
     *
     * <p>Cuesta UNA llamada por destino, no una por canal: la respuesta ya trae lo que cotizan todos.
     * Y solo una porque el otro extremo de la comparación —los 200 g— ya está en la rejilla de
     * sondeo; pedirlo de nuevo sería pagar dos veces por el mismo dato.
     */
    private Map<String, Integer> detectaEscalones(FulfillmentProvider t, String pais, Map<String, Medida> porCanal) {
        Map<String, Sondeo> baja = t.sondeaTarifaRmb(pais, ESCALON_SOSPECHA_BAJA);
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Medida> e : porCanal.entrySet()) {
            Sondeo b = baja.get(e.getKey());
            Map<Integer, BigDecimal> puntos = e.getValue().puntos();
            int escalon = 0;
            if (b != null) {
                BigDecimal alta = puntos.get(ESCALON_SOSPECHA_ALTA);
                if (alta != null && b.importeRmb().compareTo(alta) == 0) {
                    escalon = ESCALON_DETECTADO;
                } else if (escalonaFino(b.importeRmb(), puntos)) {
                    escalon = ESCALON_FINO;
                }
            }
            if (escalon > 0) {
                log.info("El canal {} de {} a {} tarifa por escalones de {} g", e.getKey(), t.nombre(), pais, escalon);
            }
            out.put(e.getKey(), escalon);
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
    private static boolean escalonaFino(BigDecimal medidoEn101, Map<Integer, BigDecimal> puntos) {
        BigDecimal bajo = puntos.get(APOYO_BAJO);
        BigDecimal alto = puntos.get(APOYO_ALTO);
        if (bajo == null || alto == null || alto.compareTo(bajo) <= 0) {
            return false;
        }
        BigDecimal porGramo = alto.subtract(bajo).divide(BigDecimal.valueOf(APOYO_ALTO - APOYO_BAJO), 8,
                RoundingMode.HALF_UP);
        BigDecimal siNoRedondea = bajo.add(porGramo.multiply(BigDecimal.ONE));
        BigDecimal siRedondeaADiez = bajo.add(porGramo.multiply(BigDecimal.valueOf(ESCALON_FINO)));
        BigDecimal aLaDeRedondear = medidoEn101.subtract(siRedondeaADiez).abs();
        BigDecimal aLaDeNoRedondear = medidoEn101.subtract(siNoRedondea).abs();
        return aLaDeRedondear.compareTo(CLAVA) <= 0 && aLaDeNoRedondear.compareTo(DESCARTA) > 0;
    }

    /** Lo que cotiza cada canal en cada peso de sondeo, más su nombre y su plazo. */
    private Map<String, Medida> sondea(FulfillmentProvider t, String pais) {
        Map<String, Medida> porCanal = new LinkedHashMap<>();
        for (int gramos : SONDEOS) {
            t.sondeaTarifaRmb(pais, gramos)
                    .forEach((canal, s) -> porCanal
                            .computeIfAbsent(canal.toUpperCase(Locale.ROOT),
                                    k -> new Medida(new LinkedHashMap<>(), s.nombre(), s.diasMin(), s.diasMax()))
                            .puntos().put(gramos, s.importeRmb()));
        }
        return porCanal;
    }

    /** Los puntos medidos de un canal, con lo que hay que enseñar junto al precio. */
    private record Medida(Map<Integer, BigDecimal> puntos, String nombre, int diasMin, int diasMax) {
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
    private List<Tramo> ajusta(Map<Integer, BigDecimal> puntos, int escalon) {
        // Un canal que escalona cobra por el peldaño, no por el peso: sondear 1.250 g en uno que
        // redondea a 100 devuelve el precio de 1.300, así que ese punto MIENTE sobre su propio peso.
        // Dejarlo dentro tuerce la recta del tramo y hace que 1.100 salga a 103,76 cuando el carrier
        // pasa 102,30. Se queda solo con los pesos que caen justo en un peldaño.
        List<Integer> pesos = new ArrayList<>(puntos.keySet());
        if (escalon > 0) {
            pesos = new ArrayList<>(pesos.stream().filter(g -> g % escalon == 0).toList());
        }
        pesos.sort(Integer::compareTo);
        if (pesos.size() < 2) {
            return List.of();
        }
        List<Tramo> tramos = new ArrayList<>();
        // De 0 al primer peso medido: lo que cobre ahí es el suelo del canal.
        int primero = pesos.get(0);
        tramos.add(
                new Tramo(primero, puntos.get(primero).setScale(2, RoundingMode.HALF_UP), BigDecimal.ZERO.setScale(2)));
        for (int i = 1; i < pesos.size(); i++) {
            int desde = pesos.get(i - 1);
            int hasta = pesos.get(i);
            BigDecimal kgs = BigDecimal.valueOf(hasta - desde).divide(BigDecimal.valueOf(1000), 6,
                    RoundingMode.HALF_UP);
            if (kgs.signum() == 0) {
                continue;
            }
            BigDecimal precioKg = puntos.get(hasta).subtract(puntos.get(desde)).divide(kgs, 4, RoundingMode.HALF_UP);
            BigDecimal registro = puntos.get(hasta).subtract(precioKg
                    .multiply(BigDecimal.valueOf(hasta).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP)));
            tramos.add(new Tramo(hasta, registro.setScale(2, RoundingMode.HALF_UP),
                    precioKg.setScale(2, RoundingMode.HALF_UP)));
        }
        return tramos;
    }

    private void guarda(String carrier, String canal, String pais, Tramo tramo, Medida medida, int escalonGramos) {
        CarrierRateEntity fila = rateRepository
                .findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos(carrier, canal,
                        pais, tramo.hastaGramos())
                .orElseGet(() -> CarrierRateEntity.builder().carrier(carrier).channelCode(canal)
                        .countryCode(pais.toUpperCase(Locale.ROOT)).hastaGramos(tramo.hastaGramos()).build());
        fila.setRegistroRmb(tramo.registro());
        fila.setPrecioRmbKg(tramo.precioKg());
        // El suelo del canal ya lo representa el primer tramo, con su pendiente a cero.
        fila.setMinGramos(0);
        fila.setEscalonGramos(escalonGramos);
        // Se sella SIEMPRE, cambie o no el precio: es lo que distingue «medido hace un rato» de
        // «lleva dos días sin tocarse», y de paso deja la fila sucia para que el UPDATE se emita.
        fila.setMedidoEn(Instant.now());
        fila.setDesvioRmb(BigDecimal.ZERO);
        fila.setNombreCanal(medida.nombre());
        fila.setDiasMin(medida.diasMin());
        fila.setDiasMax(medida.diasMax());
        fila.setActivo(true);
        rateRepository.save(fila);
    }

    /** Un tramo de la tarifa: hasta qué peso llega y qué recta lo describe. */
    private record Tramo(int hastaGramos, BigDecimal registro, BigDecimal precioKg) {
    }
}
