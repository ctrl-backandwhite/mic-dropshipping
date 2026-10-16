package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CainiaoZoneEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CainiaoZoneRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierRateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
@RequiredArgsConstructor
public class CarrierRateSyncService {

    /** Pesos con los que se sondea cada destino, en gramos. */
    private static final int[] SONDEOS = {50, 500, 1_500};

    /** Techo del tramo que se mide. Es el tope de bulto del contrato: por encima no se envía. */
    private static final int TRAMO_HASTA_GRAMOS = 2_000;

    /** Un desvío mayor que esto en RMB significa que la tarifa ya no es una recta. */
    private static final BigDecimal DESVIO_QUE_PREOCUPA = BigDecimal.valueOf(1);

    private final YunExpressFulfillmentService transportista;
    private final CainiaoZoneRepository zoneRepository;
    private final CarrierRateRepository rateRepository;
    private final CarrierRateService rateService;

    @Value("${nexadrop.yunexpress.rate-sync-enabled:false}")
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
    @Scheduled(cron = "${nexadrop.yunexpress.rate-sync-cron:0 10 */3 * * *}")
    public void refrescaTodo() {
        if (!habilitado) {
            log.debug("Refresco de tarifas desactivado (nexadrop.yunexpress.rate-sync-enabled)");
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
        List<CainiaoZoneEntity> destinos = zoneRepository.findByEnabledTrueOrderByCountryNameAsc();
        log.info("Refrescando la tarifa del transportista para {} destinos", destinos.size());
        int filas = 0;
        int fallados = 0;
        for (CainiaoZoneEntity destino : destinos) {
            try {
                filas += refrescaDestino(destino.getCountryCode());
            } catch (RuntimeException e) {
                // Un destino que falla no puede llevarse el barrido entero: los demás siguen con su
                // tarifa buena y este se queda con la anterior, que ya es mejor que ninguna.
                fallados++;
                log.warn("No se pudo medir la tarifa de {}: {}", destino.getCountryCode(), e.getMessage());
            }
        }
        rateService.invalida();
        log.info("Tarifa del transportista refrescada: {} filas, {} destinos fallados", filas, fallados);
    }

    /**
     * Mide un destino y deja sus filas al día.
     *
     * @return cuántas filas se escribieron
     */
    @Transactional
    public int refrescaDestino(String pais) {
        Map<String, Medida> porCanal = sondea(pais);
        int escritas = 0;
        for (Map.Entry<String, Medida> e : porCanal.entrySet()) {
            Recta recta = ajusta(e.getValue().puntos());
            if (recta == null) {
                continue;
            }
            guarda(e.getKey(), pais, recta, e.getValue());
            escritas++;
        }
        return escritas;
    }

    /** Lo que cotiza cada canal en cada peso de sondeo, más su nombre y su plazo. */
    private Map<String, Medida> sondea(String pais) {
        Map<String, Medida> porCanal = new LinkedHashMap<>();
        for (int gramos : SONDEOS) {
            transportista.sondeaTarifaRmb(pais, gramos)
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

    /** Los tres parámetros de la recta de un canal, o nulo si no hay puntos suficientes. */
    private Recta ajusta(Map<Integer, BigDecimal> puntos) {
        List<Integer> pesos = new ArrayList<>(puntos.keySet());
        pesos.sort(Integer::compareTo);
        if (pesos.size() < 2) {
            return null;
        }
        // La pendiente se saca de los DOS PESOS MÁS ALTOS, que es donde ya no manda el mínimo
        // facturable: tomarla desde el punto bajo daría una pendiente plana y un registro inflado.
        int bajo = pesos.get(pesos.size() - 2);
        int alto = pesos.get(pesos.size() - 1);
        BigDecimal kgs = BigDecimal.valueOf(alto - bajo).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP);
        if (kgs.signum() == 0) {
            return null;
        }
        BigDecimal precioKg = puntos.get(alto).subtract(puntos.get(bajo)).divide(kgs, 4, RoundingMode.HALF_UP);
        BigDecimal registro = puntos.get(alto).subtract(
                precioKg.multiply(BigDecimal.valueOf(alto).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP)));

        // El mínimo facturable se delata en el punto bajo: si allí se cobró MÁS de lo que predice la
        // recta, es que el canal no baja de cierto peso. Se despeja cuál es.
        int minGramos = 0;
        BigDecimal desvio = BigDecimal.ZERO;
        if (pesos.size() >= 3) {
            int menor = pesos.get(0);
            BigDecimal predicho = predice(registro, precioKg, menor);
            BigDecimal real = puntos.get(menor);
            BigDecimal exceso = real.subtract(predicho);
            if (exceso.compareTo(DESVIO_QUE_PREOCUPA) > 0 && precioKg.signum() > 0) {
                minGramos = real.subtract(registro).divide(precioKg, 6, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(1000)).setScale(0, RoundingMode.HALF_UP).intValue();
            } else {
                desvio = exceso.abs();
            }
        }
        return new Recta(registro.setScale(2, RoundingMode.HALF_UP), precioKg.setScale(2, RoundingMode.HALF_UP),
                Math.max(0, minGramos), desvio.setScale(2, RoundingMode.HALF_UP));
    }

    private static BigDecimal predice(BigDecimal registro, BigDecimal precioKg, int gramos) {
        return registro.add(precioKg
                .multiply(BigDecimal.valueOf(gramos).divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP)));
    }

    private void guarda(String canal, String pais, Recta recta, Medida medida) {
        CarrierRateEntity fila = rateRepository
                .findByChannelCodeIgnoreCaseAndCountryCodeIgnoreCaseAndHastaGramos(canal, pais, TRAMO_HASTA_GRAMOS)
                .orElseGet(() -> CarrierRateEntity.builder().channelCode(canal)
                        .countryCode(pais.toUpperCase(Locale.ROOT)).hastaGramos(TRAMO_HASTA_GRAMOS).build());
        fila.setRegistroRmb(recta.registro());
        fila.setPrecioRmbKg(recta.precioKg());
        fila.setMinGramos(recta.minGramos());
        fila.setDesvioRmb(recta.desvio());
        fila.setNombreCanal(medida.nombre());
        fila.setDiasMin(medida.diasMin());
        fila.setDiasMax(medida.diasMax());
        fila.setActivo(true);
        if (recta.desvio().compareTo(DESVIO_QUE_PREOCUPA) > 0) {
            log.warn("La tarifa de {} a {} no encaja en una recta: desvío {} RMB", canal, pais, recta.desvio());
        }
        rateRepository.save(fila);
    }

    /** Los tres parámetros de la tarifa de un canal, más lo que falló el ajuste. */
    private record Recta(BigDecimal registro, BigDecimal precioKg, int minGramos, BigDecimal desvio) {
    }
}
