package com.nx036.dropshipping.pricing.infrastructure.cache;

import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PromotionRepository;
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
class DiscountStartingOnTimeClearsThePriceTest {

    private static final Instant STARTUP = Instant.parse("2026-12-17T10:00:00Z");

    private PromotionRepository promotions;
    private CrossReplicaPriceInvalidation invalidation;
    private MutableClock clock;
    private PromotionWatcher vigilante;

    @BeforeEach
    void setUp() {
        promotions = mock(PromotionRepository.class);
        invalidation = mock(CrossReplicaPriceInvalidation.class);
        clock = new MutableClock(STARTUP);
        vigilante = new PromotionWatcher(promotions, invalidation, clock);
    }

    @Test
    @DisplayName("una promoción que cruza su inicio o fin en el último minuto vacía las cachés de esta réplica")
    void boundaryCrossed() {
        clock.advances(60);
        when(promotions.countWithValidityChange(STARTUP, STARTUP.plusSeconds(60))).thenReturn(1L);

        vigilante.check();

        verify(invalidation).clearOnlyLocalOnes();
    }

    @Test
    @DisplayName("sin fronteras cruzadas no se toca nada")
    void withoutBoundary() {
        clock.advances(60);
        when(promotions.countWithValidityChange(STARTUP, STARTUP.plusSeconds(60))).thenReturn(0L);

        vigilante.check();

        verify(invalidation, never()).clearOnlyLocalOnes();
    }

    @Test
    @DisplayName("la ventana de cada vuelta empieza donde acabó la anterior: ninguna frontera se cuela entre dos")
    void adjacentWindows() {
        clock.advances(60);
        vigilante.check();
        clock.advances(60);
        when(promotions.countWithValidityChange(STARTUP.plusSeconds(60), STARTUP.plusSeconds(120))).thenReturn(2L);

        vigilante.check();

        verify(invalidation).clearOnlyLocalOnes();
    }

    @Test
    @DisplayName("si la base falla, no revienta el planificador y la ventana se reintenta")
    void fallaLaBase() {
        clock.advances(60);
        when(promotions.countWithValidityChange(STARTUP, STARTUP.plusSeconds(60)))
                .thenThrow(new IllegalStateException("bd caída")).thenReturn(1L);

        vigilante.check();
        verifyNoInteractions(invalidation);

        vigilante.check();
        verify(invalidation).clearOnlyLocalOnes();
    }

    /** Reloj que se mueve a mano: la prueba no espera a nadie. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advances(long seconds) {
            now = now.plusSeconds(seconds);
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
            return now;
        }
    }
}
