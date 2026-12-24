package com.nx036.dropshipping.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Un pod recién arrancado no entra en el balanceo hasta tener calientes los precios.
 *
 * <p>Qué se rompía en producción sin esto (17-dic-2026): la sonda de preparación solo miraba la base, así que el
 * pod nuevo recibía tráfico a los ~80 s con la caché de precios —que vive en la memoria de cada JVM— vacía. Al
 * terminar de cambiar las dos réplicas, todo el tráfico caía en pods fríos y la portada y el catálogo tardaban
 * de 3 a 26 s durante minutos: «las APIs no responden hasta que termina el despliegue».
 */
class StartupWarmupTest {

    private static final Instant STARTUP = Instant.parse("2026-12-18T00:00:00Z");

    private final CatalogWarmer precalentador = mock(CatalogWarmer.class);

    private static Clock a(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    @Test
    @DisplayName("recién arrancado y sin calentar, NO acepta tráfico")
    void withoutWarmingItDoesNotAccept() {
        StartupWarmup warmup = new StartupWarmup(precalentador, true,
                Duration.ofSeconds(120), a(STARTUP));
        warmup.markStartup();

        assertThat(warmup.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
    }

    @Test
    @DisplayName("calienta el precio de esta JVM y luego la portada, y entonces acepta tráfico")
    void warmsUpAndAccepts() {
        StartupWarmup warmup = new StartupWarmup(precalentador, true,
                Duration.ofSeconds(120), a(STARTUP));
        warmup.markStartup();

        warmup.calienta();

        // El precio primero: es la caché que vive en la memoria de ESTE pod y la que hace lenta la primera
        // petición. La portada vive en Redis y suele estar ya caliente por las otras réplicas.
        InOrder order = inOrder(precalentador);
        order.verify(precalentador).warmPrice();
        order.verify(precalentador).precalienta();
        assertThat(warmup.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    @DisplayName("si el calentamiento falla, acepta tráfico igual: un pod frío es mejor que uno que nunca entra")
    void aFailureDoesNotKeepItOut() {
        doThrow(new IllegalStateException("base ocupada")).when(precalentador).warmPrice();
        StartupWarmup warmup = new StartupWarmup(precalentador, true,
                Duration.ofSeconds(120), a(STARTUP));
        warmup.markStartup();

        warmup.calienta();

        assertThat(warmup.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    @DisplayName("pasado el tope sin terminar, acepta tráfico: el despliegue no puede quedarse esperando")
    void theTimeoutCapLetsItIn() {
        StartupWarmup warmup = new StartupWarmup(precalentador, true,
                Duration.ofSeconds(120), a(STARTUP));
        warmup.markStartup();

        StartupWarmup watchingTheCap = warmup.withClock(a(STARTUP.plusSeconds(120)));
        StartupWarmup beforeTheCap = warmup.withClock(a(STARTUP.plusSeconds(119)));

        assertThat(beforeTheCap.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(watchingTheCap.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    @DisplayName("apagado, acepta tráfico desde el principio y no calienta nada")
    void whenOffItDoesNotHoldBack() {
        StartupWarmup warmup = new StartupWarmup(precalentador, false,
                Duration.ofSeconds(120), a(STARTUP));

        warmup.onStartup();

        Health health = warmup.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        verifyNoInteractions(precalentador);
    }
}
