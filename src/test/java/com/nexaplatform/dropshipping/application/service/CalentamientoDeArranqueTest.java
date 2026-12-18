package com.nexaplatform.dropshipping.application.service;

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
class CalentamientoDeArranqueTest {

    private static final Instant ARRANQUE = Instant.parse("2026-12-18T00:00:00Z");

    private final PrecalentadorDeCatalogo precalentador = mock(PrecalentadorDeCatalogo.class);

    private static Clock a(Instant instante) {
        return Clock.fixed(instante, ZoneOffset.UTC);
    }

    @Test
    @DisplayName("recién arrancado y sin calentar, NO acepta tráfico")
    void sinCalentarNoAcepta() {
        CalentamientoDeArranque calentamiento = new CalentamientoDeArranque(precalentador, true,
                Duration.ofSeconds(120), a(ARRANQUE));
        calentamiento.marcaElArranque();

        assertThat(calentamiento.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
    }

    @Test
    @DisplayName("calienta el precio de esta JVM y luego la portada, y entonces acepta tráfico")
    void calientaYAcepta() {
        CalentamientoDeArranque calentamiento = new CalentamientoDeArranque(precalentador, true,
                Duration.ofSeconds(120), a(ARRANQUE));
        calentamiento.marcaElArranque();

        calentamiento.calienta();

        // El precio primero: es la caché que vive en la memoria de ESTE pod y la que hace lenta la primera
        // petición. La portada vive en Redis y suele estar ya caliente por las otras réplicas.
        InOrder orden = inOrder(precalentador);
        orden.verify(precalentador).precalientaElPrecio();
        orden.verify(precalentador).precalienta();
        assertThat(calentamiento.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    @DisplayName("si el calentamiento falla, acepta tráfico igual: un pod frío es mejor que uno que nunca entra")
    void unFalloNoLoDejaFuera() {
        doThrow(new IllegalStateException("base ocupada")).when(precalentador).precalientaElPrecio();
        CalentamientoDeArranque calentamiento = new CalentamientoDeArranque(precalentador, true,
                Duration.ofSeconds(120), a(ARRANQUE));
        calentamiento.marcaElArranque();

        calentamiento.calienta();

        assertThat(calentamiento.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    @DisplayName("pasado el tope sin terminar, acepta tráfico: el despliegue no puede quedarse esperando")
    void elTopeLoDejaEntrar() {
        CalentamientoDeArranque calentamiento = new CalentamientoDeArranque(precalentador, true,
                Duration.ofSeconds(120), a(ARRANQUE));
        calentamiento.marcaElArranque();

        CalentamientoDeArranque mirandoAlTope = calentamiento.conReloj(a(ARRANQUE.plusSeconds(120)));
        CalentamientoDeArranque antesDelTope = calentamiento.conReloj(a(ARRANQUE.plusSeconds(119)));

        assertThat(antesDelTope.health().getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(mirandoAlTope.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    @DisplayName("apagado, acepta tráfico desde el principio y no calienta nada")
    void apagadoNoRetiene() {
        CalentamientoDeArranque calentamiento = new CalentamientoDeArranque(precalentador, false,
                Duration.ofSeconds(120), a(ARRANQUE));

        calentamiento.alArrancar();

        Health salud = calentamiento.health();
        assertThat(salud.getStatus()).isEqualTo(Status.UP);
        verifyNoInteractions(precalentador);
    }
}
