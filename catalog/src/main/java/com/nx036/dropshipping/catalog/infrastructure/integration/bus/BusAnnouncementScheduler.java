package com.nx036.dropshipping.catalog.infrastructure.integration.bus;

import com.nx036.dropshipping.catalog.application.service.CustomsDataCheck;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.messaging.infrastructure.integration.bus.AnnouncementBlockedException;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Construye y publica al bus los productos que la petición dejó marcados.
 *
 * <p>Por qué existe: marcar un producto como verificado tardaba varios segundos, y aplicar un recargo
 * a un lote tardaba eso multiplicado por el número de productos. No era la espera a Kafka —el envío ya
 * iba diferido por la bandeja de salida— sino que la petición construía la FICHA ENTERA del evento
 * antes de responder: varias consultas más el mapeo de los ocho idiomas, las variantes, las imágenes y
 * las reseñas, todo serializado a JSON.
 *
 * <p>Ahora la petición solo deja una marca —el cambio de una columna— y este barrido hace el trabajo.
 * La marca se pone dentro de la MISMA transacción que el cambio, que es lo que garantiza que un
 * producto certificado no se quede sin anunciar: publicar después del commit habría sido más simple,
 * pero deja una ventana en la que el proceso se cae y el producto no llega nunca a producción sin que
 * nadie se entere.
 *
 * <p>Lo que no se puede publicar queda en {@link BusAnnouncementStatus#FALLIDO} con su motivo a la vista,
 * porque un producto que no llega a producción tiene que verse; mientras le queden intentos sigue en
 * la cola.
 */
@Slf4j
@Service
public class BusAnnouncementScheduler {

    private final ProductRepository productRepository;
    private final ObjectProvider<CatalogBusPublisher> catalogBus;
    private final CatalogUseCase catalogUseCase;

    /**
     * Se publica dentro de una transacción propia, no en la del barrido, por dos motivos: la ficha y
     * la rama de categorías se leen con relaciones perezosas —fuera de sesión reventarían—, y la
     * marca de anunciado tiene que confirmarse junto con las filas de la bandeja de salida, o un
     * corte a mitad dejaría el producto por anunciado sin haberlo encolado.
     */
    private final TransactionTemplate transaction;

    public BusAnnouncementScheduler(ProductRepository productRepository, ObjectProvider<CatalogBusPublisher> catalogBus,
            CatalogUseCase catalogUseCase, PlatformTransactionManager transactionManager) {
        this.productRepository = productRepository;
        this.catalogBus = catalogBus;
        this.catalogUseCase = catalogUseCase;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Value("${nexadrop.bus.anuncio-enabled:true}")
    private boolean enabled;

    /** Tope de intentos: pasado eso el producto se da por perdido y deja de ocupar sitio en la cola. */
    @Value("${nexadrop.bus.anuncio-max-intentos:5}")
    private int maxAttempts;

    /**
     * Sustituible en pruebas por uno que ejecute en el hilo que llama, para poder comprobar lo que
     * hizo el lote sin esperas ni relojes.
     */
    volatile Executor orchestrator;

    private volatile ExecutorService ownOrchestrator;

    /** Impide que se solapen dos lotes cuando uno tarda más que el intervalo del barrido. */
    private final AtomicBoolean batchRunning = new AtomicBoolean(false);

    private Executor orchestrator() {
        Executor actual = orchestrator;
        if (actual == null) {
            synchronized (this) {
                actual = orchestrator;
                if (actual == null) {
                    ExecutorService created = Executors.newSingleThreadExecutor();
                    ownOrchestrator = created;
                    orchestrator = created;
                    actual = created;
                }
            }
        }
        return actual;
    }

    @PreDestroy
    void turnOff() {
        ExecutorService orq = ownOrchestrator;
        if (orq != null) {
            orq.shutdownNow();
        }
    }

    /**
     * Barrido: encarga el lote y VUELVE.
     *
     * <p>El trabajo no se hace en el hilo del planificador, que es uno solo para todas las tareas
     * programadas —con hilos virtuales, {@code spring.task.scheduling.pool.size} se ignora—: quedarse
     * aquí construyendo fichas dejaría sin ejecutar al despachador de la bandeja de salida, y entonces
     * los productos no llegarían igual. Ya pasó con el espejado de vídeo.
     */
    @Scheduled(fixedDelayString = "${nexadrop.bus.anuncio-interval-ms:5000}")
    /*-
     * Su AtomicBoolean es por JVM: el mismo anuncio sale N veces al bus.
     */
    @SchedulerLock(name = "anunciar-al-bus", lockAtMostFor = "PT2M", lockAtLeastFor = "PT1S")
    public void announcePending() {
        if (!enabled || catalogBus.getIfAvailable() == null) {
            return;
        }
        if (!batchRunning.compareAndSet(false, true)) {
            return;
        }
        orchestrator().execute(() -> {
            try {
                announceBatch();
            } catch (Exception e) {
                log.warn("Anuncio al bus: el lote terminó mal: {}", e.toString());
            } finally {
                batchRunning.set(false);
            }
        });
    }

    /** Anuncia los pendientes que quepan en un lote. Devuelve cuántos se consiguieron. */
    public int announceBatch() {
        CatalogBusPublisher bus = catalogBus.getIfAvailable();
        if (bus == null) {
            return 0;
        }
        List<ProductEntity> pendingOnes = productRepository
                .findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE);
        if (pendingOnes.isEmpty()) {
            return 0;
        }
        int doneCount = 0;
        for (ProductEntity p : pendingOnes) {
            doneCount += announceOne(bus, p) ? 1 : 0;
        }
        if (doneCount > 0) {
            log.info("Anuncio al bus: {} producto(s) anunciados, quedan {} en cola", doneCount,
                    productRepository.countByBusStatus(BusAnnouncementStatus.PENDIENTE));
        }
        return doneCount;
    }

    private boolean announceOne(CatalogBusPublisher bus, ProductEntity pending) {
        UUID id = pending.getId();
        try {
            transaction.executeWithoutResult(status -> publish(bus, id));
            return true;
        } catch (AnnouncementBlockedException e) {
            // Una puerta cerrada no se reintenta: se deja el motivo a la vista y se pasa al siguiente.
            block(pending, e);
            return false;
        } catch (Exception e) {
            recordTheFailure(pending, e);
            return false;
        }
    }

    /**
     * Publica UN producto. Qué evento sale se decide por cómo ha quedado el producto AHORA, no por lo
     * que pasó cuando se marcó: si alguien lo certificó y lo descertificó seguido, al destino llega el
     * estado final, que es justo lo que tiene que llegar.
     *
     * <p>Un producto certificado pero PAUSADO o ARCHIVADO aquí no se vende aquí, así que sale como
     * retirada: antes llegaba como alta y el destino lo dejaba a la venta.
     */
    private void publish(CatalogBusPublisher bus, UUID id) {
        ProductEntity p = productRepository.findById(id).orElse(null);
        if (p == null) {
            return; // lo borraron entre el barrido y ahora: no hay nada que contar
        }
        if (Boolean.TRUE.equals(p.getVerified()) && !isWithdrawn(p)) {
            requireCompleteCustoms(p);
            // La categoría PRIMERO y con toda su rama: el destino puede no haberla visto nunca, y un
            // producto que llega antes que su categoría se queda huérfano y no aparece en el escaparate.
            if (p.getCategory() != null) {
                bus.publishCategoryWithAncestors(p.getCategory());
            }
            bus.publishCertified(catalogUseCase.exportProduct(id));
        } else {
            bus.publishWithdrawn(p,
                    Boolean.TRUE.equals(p.getVerified())
                            ? "retirado del escaparate (" + p.getStatus() + ")"
                            : "descertificado en la edición del catálogo");
        }
        productRepository.markBusAnnounced(id, Instant.now());
    }

    private static boolean isWithdrawn(ProductEntity p) {
        return p.getStatus() == ProductStatus.PAUSED || p.getStatus() == ProductStatus.ARCHIVED;
    }

    /**
     * La puerta de origen: lo que no se puede declarar en aduana no se anuncia.
     *
     * <p>Verificar con huecos SIGUE permitido —es decisión del titular, y a veces el dato se completa
     * después—; lo que se frena es el ANUNCIO. Si saliera, el destino lo daría de alta ACTIVE sin
     * partida o sin peso y el fallo aparecería con el pedido ya cobrado.
     */
    private static void requireCompleteCustoms(ProductEntity p) {
        List<CustomsDataCheck.CustomsField> missingOnes = CustomsDataCheck.missingOf(p);
        if (!missingOnes.isEmpty()) {
            String name = p.getSlug() != null && !p.getSlug().isBlank() ? p.getSlug() : p.getExternalId();
            throw new AnnouncementBlockedException(AnnouncementBlockedException.INCOMPLETE_CUSTOMS + ": "
                    + CustomsDataCheck.describe(String.valueOf(name), missingOnes));
        }
    }

    private void block(ProductEntity pending, AnnouncementBlockedException cause) {
        try {
            productRepository.blockAnnouncement(pending.getId(), trimToLength(cause.getMessage()));
            log.info("Anuncio al bus: {} NO se anuncia: {}", pending.getExternalId(), cause.getMessage());
        } catch (Exception e) {
            log.warn("Anuncio al bus: no se pudo anotar el bloqueo del producto {}: {}", pending.getExternalId(),
                    e.toString());
        }
    }

    /**
     * Deja el motivo escrito. Va en su propia transacción porque la del intento acaba de deshacerse:
     * escribir sobre ella se perdería con el resto.
     */
    private void recordTheFailure(ProductEntity pending, Exception cause) {
        int attempts = (pending.getBusAttempts() == null ? 0 : pending.getBusAttempts()) + 1;
        try {
            productRepository.recordAnnouncementFailure(pending.getId(), trimToLength(cause.toString()));
            if (attempts >= maxAttempts) {
                productRepository.giveUpAnnouncement(pending.getId());
                log.warn("Anuncio al bus: el producto {} se da por perdido tras {} intentos: {}",
                        pending.getExternalId(), attempts, cause.toString());
                return;
            }
        } catch (Exception e) {
            // Si ni siquiera se puede anotar el fallo, la base está caída: el producto sigue en
            // PENDIENTE y se reintentará. Lo grave sería perder el rastro, y el log lo conserva.
            log.warn("Anuncio al bus: no se pudo anotar el fallo del producto {}: {}", pending.getExternalId(),
                    e.toString());
        }
        log.debug("Anuncio al bus: falló el producto {} (intento {} de {}): {}", pending.getExternalId(), attempts,
                maxAttempts, cause.toString());
    }

    /** El motivo se guarda para enseñarlo, no para depurar: una traza entera no cabe en un panel. */
    private static String trimToLength(String message) {
        return message != null && message.length() > 500 ? message.substring(0, 500) : message;
    }
}
