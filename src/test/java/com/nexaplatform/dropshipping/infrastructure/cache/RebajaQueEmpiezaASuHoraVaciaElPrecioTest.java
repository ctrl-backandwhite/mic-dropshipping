package com.nexaplatform.dropshipping.infrastructure.cache;

import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PromotionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Una rebaja que empieza o acaba sola a su hora tiene que cambiar el precio que se enseña.
 *
 * <p>Lo que se rompería en producción: nadie edita nada a las 00:00 en que arranca la campaña, así que ningún
 * {@code @CacheEvict} salta y el catálogo, los favoritos y la ficha siguen con el precio sin rebaja (o con la
 * rebaja ya caducada) hasta que expire la caché, mientras el cobro, que no usa caché, aplica otro importe.
 */
class RebajaQueEmpiezaASuHoraVaciaElPrecioTest {

    private static final Instant ARRANQUE = Instant.parse("2026-12-17T10:00:00Z");

    private PromotionRepository promociones;
    private InvalidacionDePreciosEntreReplicas invalidacion;
    private MutableClock reloj;
    private VigilanteDeRebajas vigilante;

    @BeforeEach
    void setUp() {
        promociones = mock(PromotionRepository.class);
        invalidacion = mock(InvalidacionDePreciosEntreReplicas.class);
        reloj = new MutableClock(ARRANQUE);
        vigilante = new VigilanteDeRebajas(promociones, invalidacion, reloj);
    }

    @Test
    @DisplayName("una promoción que cruza su inicio o fin en el último minuto vacía las cachés de esta réplica")
    void fronteraCruzada() {
        reloj.avanza(60);
        when(promociones.countConCambioDeVigencia(ARRANQUE, ARRANQUE.plusSeconds(60))).thenReturn(1L);

        vigilante.revisa();

        verify(invalidacion).vaciaSoloLasDeAqui();
    }

    @Test
    @DisplayName("sin fronteras cruzadas no se toca nada")
    void sinFrontera() {
        reloj.avanza(60);
        when(promociones.countConCambioDeVigencia(ARRANQUE, ARRANQUE.plusSeconds(60))).thenReturn(0L);

        vigilante.revisa();

        verify(invalidacion, never()).vaciaSoloLasDeAqui();
    }

    @Test
    @DisplayName("la ventana de cada vuelta empieza donde acabó la anterior: ninguna frontera se cuela entre dos")
    void ventanasContiguas() {
        reloj.avanza(60);
        vigilante.revisa();
        reloj.avanza(60);
        when(promociones.countConCambioDeVigencia(ARRANQUE.plusSeconds(60), ARRANQUE.plusSeconds(120))).thenReturn(2L);

        vigilante.revisa();

        verify(invalidacion).vaciaSoloLasDeAqui();
    }

    @Test
    @DisplayName("si la base falla, no revienta el planificador y la ventana se reintenta")
    void fallaLaBase() {
        reloj.avanza(60);
        when(promociones.countConCambioDeVigencia(ARRANQUE, ARRANQUE.plusSeconds(60)))
                .thenThrow(new IllegalStateException("bd caída")).thenReturn(1L);

        vigilante.revisa();
        verifyNoInteractions(invalidacion);

        vigilante.revisa();
        verify(invalidacion).vaciaSoloLasDeAqui();
    }

    /** Reloj que se mueve a mano: la prueba no espera a nadie. */
    private static final class MutableClock extends Clock {
        private Instant ahora;

        MutableClock(Instant ahora) {
            this.ahora = ahora;
        }

        void avanza(long segundos) {
            ahora = ahora.plusSeconds(segundos);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return ahora;
        }
    }
}
