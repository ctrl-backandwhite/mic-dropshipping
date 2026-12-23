package com.nexaplatform.dropshipping.infrastructure.integration.storage;

import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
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
class EspejadoProgramadoTest {

    private static final Instant T0 = Instant.parse("2026-12-10T00:00:00Z");

    private final ImageMirrorService espejado = mock(ImageMirrorService.class);
    private final InvalidacionDePreciosEntreReplicas invalidacion = mock(InvalidacionDePreciosEntreReplicas.class);
    private final EspejadoProgramado programado = new EspejadoProgramado(espejado, invalidacion);

    private final ApplicationContextRunner contexto = new ApplicationContextRunner()
            .withBean(ImageMirrorService.class, () -> espejado)
            .withBean(InvalidacionDePreciosEntreReplicas.class, () -> invalidacion)
            .withUserConfiguration(EspejadoProgramado.class);

    /** Las réplicas de la tienda tomaban el cerrojo para no hacer nada y dejaban sin turno al trabajador. */
    @Test
    void laTiendaNoPeleaElCerrojo() {
        contexto.withPropertyValues("nexadrop.storage.mirror-enabled=false")
                .run(c -> assertThat(c).doesNotHaveBean(EspejadoProgramado.class));
        contexto.withPropertyValues("nexadrop.storage.mirror-enabled=true")
                .run(c -> assertThat(c).hasSingleBean(EspejadoProgramado.class));
    }

    @Test
    void sinCambiosNoSeVaciaNada() {
        programado.avisaDeLosCambios(T0);

        verifyNoInteractions(invalidacion);
    }

    /** Una foto no cambia un precio: tirarlos todos por cada copia dejaba el catálogo recalculándose sin parar. */
    @Test
    void elFrenoAgrupaLosAvisosYNoPierdeElUltimo() {
        when(espejado.recogeCambios()).thenReturn(true);

        programado.avisaDeLosCambios(T0);
        programado.avisaDeLosCambios(T0.plusSeconds(5));
        programado.avisaDeLosCambios(T0.plusSeconds(10));
        verify(invalidacion, times(1)).invalidarFichas();
        // Frenado no se pregunta: el cambio sigue anotado y sale después.
        verify(espejado, times(1)).recogeCambios();

        programado.avisaDeLosCambios(T0.plusSeconds(15));
        verify(invalidacion, times(2)).invalidarFichas();
        verifyNoMoreInteractions(invalidacion);
    }

    @Test
    void cadaBarridoHaceLoSuyo() {
        programado.espeja();
        programado.reencolaLasFallidas();
        programado.comprime();

        verify(espejado).mirrorPendingScheduled();
        verify(espejado).requeueFailedScheduled();
        verify(espejado).comprimirPendientesScheduled();
    }
}
