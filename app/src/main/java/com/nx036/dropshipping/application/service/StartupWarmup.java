package com.nx036.dropshipping.application.service;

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
 * precios VACÍA —vive en la memoria de cada JVM, no en Redis— y el {@link CatalogWarmer} no empieza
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
public class StartupWarmup implements HealthIndicator {

    private final CatalogWarmer precalentador;
    private final boolean active;
    private final Duration tope;
    private final Clock clock;
    private final AtomicReference<Instant> startup;
    private final AtomicBoolean terminado;

    @Autowired
    public StartupWarmup(CatalogWarmer precalentador,
            @Value("${nexadrop.arranque.calentar:true}") boolean active,
            @Value("${nexadrop.arranque.calentar-max-segundos:120}") long capSeconds) {
        this(precalentador, active, Duration.ofSeconds(capSeconds), Clock.systemUTC());
    }

    StartupWarmup(CatalogWarmer precalentador, boolean active, Duration tope, Clock clock) {
        this(precalentador, active, tope, clock, new AtomicReference<>(), new AtomicBoolean(!active));
    }

    private StartupWarmup(CatalogWarmer precalentador, boolean active, Duration tope, Clock clock,
            AtomicReference<Instant> startup, AtomicBoolean terminado) {
        this.precalentador = precalentador;
        this.active = active;
        this.tope = tope;
        this.clock = clock;
        this.startup = startup;
        this.terminado = terminado;
    }

    /** La misma instancia vista con otro reloj: comparte el estado. Solo para probar el tope. */
    StartupWarmup withClock(Clock other) {
        return new StartupWarmup(precalentador, active, tope, other, startup, terminado);
    }

    /**
     * Arranca el calentamiento en un hilo propio, para no retener el arranque de Spring: la aplicación tiene que
     * levantar el actuador para que la sonda pueda preguntar.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!active) {
            return;
        }
        markStartup();
        Thread.ofVirtual().name("calentamiento-de-arranque").start(this::calienta);
    }

    void markStartup() {
        startup.compareAndSet(null, clock.instant());
    }

    /** El precio primero: es la caché de ESTE pod. La portada vive en Redis y la comparten las réplicas. */
    void calienta() {
        long start = System.nanoTime();
        try {
            precalentador.warmPrice();
            precalentador.precalienta();
            log.info("::> [ARRANQUE] Precios y portada calientes en {} ms; el pod acepta tráfico",
                    (System.nanoTime() - start) / 1_000_000);
        } catch (RuntimeException e) {
            log.warn("::> [ARRANQUE] El calentamiento falló tras {} ms ({}); el pod acepta tráfico en frío",
                    (System.nanoTime() - start) / 1_000_000, e.toString());
        } finally {
            terminado.set(true);
        }
    }

    @Override
    public Health health() {
        if (terminado.get()) {
            return Health.up().build();
        }
        Instant from = startup.get();
        if (from != null && !clock.instant().isBefore(from.plus(tope))) {
            // Se registra una vez por sondeo, no importa: solo pasa si el calentamiento se ha atascado.
            log.warn("::> [ARRANQUE] Calentamiento sin terminar a los {} s; el pod entra en frío", tope.toSeconds());
            return Health.up().withDetail("calentamiento", "tope superado").build();
        }
        return Health.outOfService().withDetail("calentamiento", "en curso").build();
    }
}
