package com.nexaplatform.dropshipping.application.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Retiene un pod recién arrancado FUERA del balanceo hasta que ha calentado sus precios.
 *
 * <h2>El problema</h2>
 *
 * <p>Un despliegue cambia los pods uno a uno y no baja ninguno viejo hasta que el nuevo pasa la sonda de
 * preparación. Pero esa sonda solo miraba la base de datos: el pod nuevo entraba a los ~80 s con la caché de
 * precios VACÍA —vive en la memoria de cada JVM, no en Redis— y el {@link PrecalentadorDeCatalogo} no empieza
 * hasta minutos después. Cuando ya habían cambiado las dos réplicas, todo el tráfico caía en pods fríos y la
 * portada y el catálogo tardaban de 3 a 26 s. Visto en PRO el 17-dic-2026: «las APIs no responden hasta que
 * termina el despliegue».
 *
 * <h2>Cómo lo resuelve</h2>
 *
 * <p>Es un indicador de salud del grupo {@code readiness} (ver {@code application.yml}): responde
 * {@code OUT_OF_SERVICE} hasta que termina el calentamiento, y Kubernetes no le manda tráfico ni da el
 * despliegue por bueno mientras tanto. Los pods viejos siguen atendiendo.
 *
 * <p>No se hace publicando {@code ReadinessState.REFUSING_TRAFFIC}: Spring publica {@code ACCEPTING_TRAFFIC}
 * justo DESPUÉS de {@link ApplicationReadyEvent} y pisaría el rechazo.
 *
 * <p>Nunca deja un pod fuera para siempre: si el calentamiento falla o pasa del tope, acepta tráfico igual.
 * Un pod frío es lento; uno que no entra nunca bloquea el despliegue entero.
 */
@Slf4j
@Component
public class CalentamientoDeArranque implements HealthIndicator {

    private final PrecalentadorDeCatalogo precalentador;
    private final boolean activo;
    private final Duration tope;
    private final Clock reloj;
    private final AtomicReference<Instant> arranque;
    private final AtomicBoolean terminado;

    @Autowired
    public CalentamientoDeArranque(PrecalentadorDeCatalogo precalentador,
            @Value("${nexadrop.arranque.calentar:true}") boolean activo,
            @Value("${nexadrop.arranque.calentar-max-segundos:120}") long topeSegundos) {
        this(precalentador, activo, Duration.ofSeconds(topeSegundos), Clock.systemUTC());
    }

    CalentamientoDeArranque(PrecalentadorDeCatalogo precalentador, boolean activo, Duration tope, Clock reloj) {
        this(precalentador, activo, tope, reloj, new AtomicReference<>(), new AtomicBoolean(!activo));
    }

    private CalentamientoDeArranque(PrecalentadorDeCatalogo precalentador, boolean activo, Duration tope, Clock reloj,
            AtomicReference<Instant> arranque, AtomicBoolean terminado) {
        this.precalentador = precalentador;
        this.activo = activo;
        this.tope = tope;
        this.reloj = reloj;
        this.arranque = arranque;
        this.terminado = terminado;
    }

    /** La misma instancia vista con otro reloj: comparte el estado. Solo para probar el tope. */
    CalentamientoDeArranque conReloj(Clock otro) {
        return new CalentamientoDeArranque(precalentador, activo, tope, otro, arranque, terminado);
    }

    /**
     * Arranca el calentamiento en un hilo propio, para no retener el arranque de Spring: la aplicación tiene que
     * levantar el actuador para que la sonda pueda preguntar.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void alArrancar() {
        if (!activo) {
            return;
        }
        marcaElArranque();
        Thread.ofVirtual().name("calentamiento-de-arranque").start(this::calienta);
    }

    void marcaElArranque() {
        arranque.compareAndSet(null, reloj.instant());
    }

    /** El precio primero: es la caché de ESTE pod. La portada vive en Redis y la comparten las réplicas. */
    void calienta() {
        long inicio = System.nanoTime();
        try {
            precalentador.precalientaElPrecio();
            precalentador.precalienta();
            log.info("::> [ARRANQUE] Precios y portada calientes en {} ms; el pod acepta tráfico",
                    (System.nanoTime() - inicio) / 1_000_000);
        } catch (RuntimeException e) {
            log.warn("::> [ARRANQUE] El calentamiento falló tras {} ms ({}); el pod acepta tráfico en frío",
                    (System.nanoTime() - inicio) / 1_000_000, e.toString());
        } finally {
            terminado.set(true);
        }
    }

    @Override
    public Health health() {
        if (terminado.get()) {
            return Health.up().build();
        }
        Instant desde = arranque.get();
        if (desde != null && !reloj.instant().isBefore(desde.plus(tope))) {
            // Se registra una vez por sondeo, no importa: solo pasa si el calentamiento se ha atascado.
            log.warn("::> [ARRANQUE] Calentamiento sin terminar a los {} s; el pod entra en frío", tope.toSeconds());
            return Health.up().withDetail("calentamiento", "tope superado").build();
        }
        return Health.outOfService().withDetail("calentamiento", "en curso").build();
    }
}
