package com.nx036.dropshipping.infrastructure.integration.storage;

import com.nx036.dropshipping.infrastructure.cache.CrossReplicaPriceInvalidation;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Los barridos solo los pelea quien espeja, y la tienda se entera de las imágenes que cambian de dirección. */
class ScheduledMirroringTest {

    private static final Instant T0 = Instant.parse("2026-12-10T00:00:00Z");

    private final ImageMirrorService mirroring = mock(ImageMirrorService.class);
    private final CrossReplicaPriceInvalidation invalidation = mock(CrossReplicaPriceInvalidation.class);
    private final ScheduledMirroring scheduled = new ScheduledMirroring(mirroring, invalidation);

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(ImageMirrorService.class, () -> mirroring)
            .withBean(CrossReplicaPriceInvalidation.class, () -> invalidation)
            .withUserConfiguration(ScheduledMirroring.class);

    /** Las réplicas de la tienda tomaban el cerrojo para no hacer nada y dejaban sin turno al trabajador. */
    @Test
    void theStoreDoesNotFightForTheLock() {
        context.withPropertyValues("nexadrop.storage.mirror-enabled=false")
                .run(c -> assertThat(c).doesNotHaveBean(ScheduledMirroring.class));
        context.withPropertyValues("nexadrop.storage.mirror-enabled=true")
                .run(c -> assertThat(c).hasSingleBean(ScheduledMirroring.class));
    }

    @Test
    void withoutChangesNothingIsEvicted() {
        scheduled.notifyChanges(T0);

        verifyNoInteractions(invalidation);
    }

    /** Una foto no cambia un precio: tirarlos todos por cada copia dejaba el catálogo recalculándose sin parar. */
    @Test
    void theThrottleGroupsNoticesAndDoesNotLoseTheLast() {
        when(mirroring.collectChanges()).thenReturn(true);

        scheduled.notifyChanges(T0);
        scheduled.notifyChanges(T0.plusSeconds(5));
        scheduled.notifyChanges(T0.plusSeconds(10));
        verify(invalidation, times(1)).invalidateProductSheets();
        // Frenado no se pregunta: el cambio sigue anotado y sale después.
        verify(mirroring, times(1)).collectChanges();

        scheduled.notifyChanges(T0.plusSeconds(15));
        verify(invalidation, times(2)).invalidateProductSheets();
        verifyNoMoreInteractions(invalidation);
    }

    @Test
    void eachSweepDoesItsJob() {
        scheduled.espeja();
        scheduled.requeueFailed();
        scheduled.comprime();

        verify(mirroring).mirrorPendingScheduled();
        verify(mirroring).requeueFailedScheduled();
        verify(mirroring).compressPendingScheduled();
    }
}
