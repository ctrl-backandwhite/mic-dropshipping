package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.integration.search.ProductIndexer;
import com.nx036.dropshipping.catalog.infrastructure.integration.storage.ImageMirrorService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El cerrojo del reindexado, que es lo único que de verdad puede dejar roto este componente.
 *
 * <p>Si una pasada revienta y NO suelta el cerrojo, «Sincronizar» del panel queda inservible para
 * siempre —cada intento posterior ve un reindexado en curso que ya no existe— y solo se arregla
 * reiniciando el backend. Por eso lo que se afirma aquí es que el cerrojo se suelta pase lo que pase.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("El reindexado suelta su cerrojo pase lo que pase")
class CatalogReindexRunnerTest {

    @Mock
    ProductIndexer productIndexer;
    @Mock
    ImageMirrorService imageMirrorService;

    @InjectMocks
    CatalogReindexRunner runner;

    @Test
    @DisplayName("el relleno indexa solo lo que falta y no arrastra el espejado")
    void backfillOnlyIndexesWhatIsMissing() {
        when(productIndexer.completeMissing()).thenReturn(5_234);
        runner.tryAcquire();

        runner.completeAsync();

        verify(productIndexer).completeMissing();
        // Ni reconstruye —eso purga— ni dispara el espejado de imágenes: esto es una reparación del
        // índice, no la sincronización completa del panel.
        verify(productIndexer, never()).reindexAll();
        verify(imageMirrorService, never()).mirrorAllPendingAsync();
        assertThat(runner.isRunning()).isFalse();
    }

    @Test
    @DisplayName("si el relleno revienta, el cerrojo queda libre")
    void ifBackfillCrashesItReleasesTheLock() {
        when(productIndexer.completeMissing()).thenThrow(new IllegalStateException("opensearch caído"));
        runner.tryAcquire();

        runner.completeAsync();

        assertThat(runner.isRunning()).isFalse();
    }

    @Test
    @DisplayName("el reindexado completo arrastra el espejado pendiente")
    void fullReindexAlsoTriggersMirroring() {
        when(productIndexer.reindexAll()).thenReturn(11_968);
        runner.tryAcquire();

        runner.runAsync();

        // Reindexar es lo que hace el botón del panel, y ahí sí se quiere dejar todo el catálogo
        // visible en el escaparate: cada lote reindexa sus productos tras espejar sus imágenes.
        verify(imageMirrorService).mirrorAllPendingAsync();
        assertThat(runner.lastIndexed()).isEqualTo(11_968);
        assertThat(runner.isRunning()).isFalse();
    }

    @Test
    @DisplayName("si el reindexado revienta, el cerrojo queda libre")
    void ifReindexCrashesItReleasesTheLock() {
        when(productIndexer.reindexAll()).thenThrow(new IllegalStateException("opensearch caído"));
        runner.tryAcquire();

        runner.runAsync();

        assertThat(runner.isRunning()).isFalse();
    }

    /** Dos pasadas a la vez se pelearían por el mismo índice; la segunda no debe entrar. */
    @Test
    @DisplayName("solo una pasada puede tomar el cerrojo")
    void onlyOnePassTakesTheLock() {
        assertThat(runner.tryAcquire()).isTrue();
        assertThat(runner.tryAcquire()).isFalse();
    }

    /** Sin pasada terminada todavía, el panel tiene que poder distinguirlo de «cero productos». */
    @Test
    @DisplayName("antes de la primera pasada no dice cero, dice que no hay dato")
    void beforeTheFirstPassItDoesNotReportZero() {
        assertThat(runner.lastIndexed()).isEqualTo(-1);
        assertThat(runner.isRunning()).isFalse();
    }
}
