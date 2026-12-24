package com.nx036.dropshipping.infrastructure.integration.storage;

import com.nx036.dropshipping.infrastructure.cache.CrossReplicaPriceInvalidation;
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
public class ScheduledMirroring {

    /** Con una carga masiva cambian direcciones sin parar: no se vacía la caché de la tienda más a menudo. */
    static final Duration BETWEEN_NOTICES = Duration.ofSeconds(15);

    private final ImageMirrorService mirroring;
    private final CrossReplicaPriceInvalidation invalidation;

    private Instant lastNotice = Instant.EPOCH;

    /** Espeja un lote de imágenes PENDING. El cerrojo evita gastar N veces el ancho de banda hacia 1688. */
    @Scheduled(fixedDelayString = "${nexadrop.storage.mirror-interval-ms:8000}")
    @SchedulerLock(name = "espejar-imagenes", lockAtMostFor = "PT10M", lockAtLeastFor = "PT2S")
    public void espeja() {
        mirroring.mirrorPendingScheduled();
    }

    @Scheduled(fixedDelayString = "${nexadrop.storage.mirror-retry-interval-ms:300000}")
    @SchedulerLock(name = "reencolar-imagenes-fallidas", lockAtMostFor = "PT5M", lockAtLeastFor = "PT5S")
    public void requeueFailed() {
        mirroring.requeueFailedScheduled();
    }

    /** Comprimir es caro en CPU: varias réplicas comprimiendo lo mismo saturan el nodo. */
    @Scheduled(fixedDelayString = "${nexadrop.storage.compresion-interval-ms:30000}")
    @SchedulerLock(name = "comprimir-imagenes", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    public void comprime() {
        mirroring.compressPendingScheduled();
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
    public void notifyChanges() {
        notifyChanges(Instant.now());
    }

    void notifyChanges(Instant now) {
        if (Duration.between(lastNotice, now).compareTo(BETWEEN_NOTICES) < 0) {
            return; // el cambio sigue anotado: sale en una vuelta posterior
        }
        if (mirroring.collectChanges()) {
            lastNotice = now;
            invalidation.invalidateProductSheets();
        }
    }
}
