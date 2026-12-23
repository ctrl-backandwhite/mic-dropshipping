package com.nexaplatform.dropshipping.infrastructure.integration.storage;

import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Los barridos del espejado, SOLO en el proceso que espeja.
 *
 * <p>Estaban en {@link ImageMirrorService}, que existe en todos los procesos: las réplicas de la tienda, con
 * el espejado apagado, tomaban el cerrojo, veían que no les tocaba y se iban sin hacer nada —dejando sin turno
 * al trabajador, que se lo encontraba ocupado—. Un cerrojo solo puede pelearlo quien va a trabajar.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "nexadrop.storage", name = "mirror-enabled", havingValue = "true", matchIfMissing = true)
public class EspejadoProgramado {

    /** Con una carga masiva cambian direcciones sin parar: no se vacía la caché de la tienda más a menudo. */
    static final Duration ENTRE_AVISOS = Duration.ofSeconds(15);

    private final ImageMirrorService espejado;
    private final InvalidacionDePreciosEntreReplicas invalidacion;

    private Instant ultimoAviso = Instant.EPOCH;

    /** Espeja un lote de imágenes PENDING. El cerrojo evita gastar N veces el ancho de banda hacia 1688. */
    @Scheduled(fixedDelayString = "${nexadrop.storage.mirror-interval-ms:8000}")
    @SchedulerLock(name = "espejar-imagenes", lockAtMostFor = "PT10M", lockAtLeastFor = "PT2S")
    public void espeja() {
        espejado.mirrorPendingScheduled();
    }

    @Scheduled(fixedDelayString = "${nexadrop.storage.mirror-retry-interval-ms:300000}")
    @SchedulerLock(name = "reencolar-imagenes-fallidas", lockAtMostFor = "PT5M", lockAtLeastFor = "PT5S")
    public void reencolaLasFallidas() {
        espejado.requeueFailedScheduled();
    }

    /** Comprimir es caro en CPU: varias réplicas comprimiendo lo mismo saturan el nodo. */
    @Scheduled(fixedDelayString = "${nexadrop.storage.compresion-interval-ms:30000}")
    @SchedulerLock(name = "comprimir-imagenes", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    public void comprime() {
        espejado.comprimirPendientesScheduled();
    }

    /**
     * Si alguna imagen cambió de dirección, la tienda tira las fichas que tenga guardadas.
     *
     * <p>Los precios no se tocan: una foto no los cambia, y rehacerlos cuesta minutos.
     *
     * <p>Sin esto, quien abría una ficha recién importada la dejaba congelada en la caché con la dirección del
     * proveedor (403) o con la del original que la compresión acaba de borrar (404).
     */
    @Scheduled(fixedDelayString = "${nexadrop.storage.aviso-cambios-interval-ms:5000}")
    @SchedulerLock(name = "avisar-imagenes-cambiadas", lockAtMostFor = "PT1M")
    public void avisaDeLosCambios() {
        avisaDeLosCambios(Instant.now());
    }

    void avisaDeLosCambios(Instant ahora) {
        if (Duration.between(ultimoAviso, ahora).compareTo(ENTRE_AVISOS) < 0) {
            return; // el cambio sigue anotado: sale en una vuelta posterior
        }
        if (espejado.recogeCambios()) {
            ultimoAviso = ahora;
            invalidacion.invalidarFichas();
        }
    }
}
