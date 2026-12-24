package com.nx036.dropshipping.catalog.infrastructure.integration.bus;

import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.BusAnnouncementStatus;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Anuncio diferido de productos al bus del catálogo.
 *
 * <p>Por qué existe: hasta el 4-sep-2026 la petición que marcaba un producto como certificado
 * construía la ficha ENTERA del evento antes de responder —varias consultas más el mapeo de los ocho
 * idiomas, las variantes, las imágenes y las reseñas, serializado a JSON—. Marcar tardaba segundos, y
 * aplicar un recargo a un lote tardaba eso multiplicado por el número de productos: el admin tenía que
 * recargar la página para ver su propio cambio.
 *
 * <p>Ahora la petición solo deja la marca y este barrido hace el trabajo. Lo que se fija aquí es lo
 * que hace falta para que el cambio no rompa la garantía anterior: que nada se pierda, que el fallo se
 * VEA y que el planificador no se quede bloqueado.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BusAnnouncementSchedulerTest {

    @Mock
    ProductRepository productRepository;
    @Mock
    CatalogoBusService bus;
    @Mock
    CatalogUseCase catalogUseCase;
    @Mock
    ObjectProvider<CatalogoBusService> proveedorDelBus;
    @Mock
    PlatformTransactionManager gestorDeTransacciones;

    BusAnnouncementScheduler scheduler;

    @BeforeEach
    void setUpTheSweep() throws Exception {
        when(proveedorDelBus.getIfAvailable()).thenReturn(bus);
        TransactionStatus status = new SimpleTransactionStatus();
        when(gestorDeTransacciones.getTransaction(any())).thenReturn(status);
        scheduler = new BusAnnouncementScheduler(productRepository, proveedorDelBus, catalogUseCase,
                gestorDeTransacciones);
        set("enabled", true);
        set("maxAttempts", 5);
        // El lote se ejecuta en el hilo de la prueba: así se comprueba el resultado sin esperas ni relojes.
        scheduler.orquestador = Runnable::run;
    }

    // ────────────────────────────────────────────── lo que se publica

    /**
     * Un producto certificado sale con su categoría DELANTE y con la ficha completa.
     *
     * <p>La categoría no es un extra: el entorno de destino puede no haberla visto nunca, y un producto
     * que llega antes que su categoría se queda huérfano y no aparece en el escaparate. Pasó de verdad
     * —producción tenía cero categorías frente a las 1.963 de preproducción— y el importador rechazaba
     * el producto una y otra vez.
     */
    @Test
    void aCertifiedProductGoesOutWithItsCategoryFirst() {
        ProductEntity p = pendiente(true);
        CategoryEntity category = new CategoryEntity();
        category.setSlug("moda-camisetas");
        p.setCategory(category);
        whenSearchingPending(p);
        BulkProductDtoIn sheet = new BulkProductDtoIn();
        when(catalogUseCase.exportProduct(p.getId())).thenReturn(sheet);

        assertThat(scheduler.announceBatch()).isEqualTo(1);

        verify(bus).publishCategoryWithAncestors(category);
        verify(bus).publishCertified(sheet);
        verify(productRepository).markBusAnnounced(eq(p.getId()), any(Instant.class));
    }

    /**
     * Descertificar también viaja. Si solo se anunciara el alta, un producto retirado aquí seguiría a la
     * venta en el entorno de destino: por eso la marca se pone igual al desmarcar.
     */
    @Test
    void aDecertifiedProductIsAnnouncedAsWithdrawn() {
        ProductEntity p = pendiente(false);
        whenSearchingPending(p);

        assertThat(scheduler.announceBatch()).isEqualTo(1);

        verify(bus).publishWithdrawn(eq(p), anyString());
        verify(bus, never()).publishCertified(any());
        verify(productRepository).markBusAnnounced(eq(p.getId()), any(Instant.class));
    }

    /**
     * Qué evento sale se decide por cómo está el producto AHORA, no por cómo estaba al marcarlo. Si el
     * admin certifica y descertifica seguido, al destino tiene que llegar el estado final: publicar lo
     * que se leyó en el barrido dejaría el destino contando lo contrario de lo que el catálogo dice.
     */
    @Test
    void theEventGoesOutWithTheStateAtPublishTime() {
        ProductEntity enLaCola = pendiente(true);
        ProductEntity alreadyDecertified = pendiente(false);
        alreadyDecertified.setId(enLaCola.getId());
        when(productRepository.findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE))
                .thenReturn(List.of(enLaCola));
        when(productRepository.findById(enLaCola.getId())).thenReturn(Optional.of(alreadyDecertified));

        scheduler.announceBatch();

        verify(bus).publishWithdrawn(eq(alreadyDecertified), anyString());
        verify(bus, never()).publishCertified(any());
    }

    /** Lo borraron entre el barrido y la publicación: no hay nada que contar y tampoco es un fallo. */
    @Test
    void aProductDeletedMeanwhileDoesNotBlowUpTheBatch() {
        ProductEntity p = pendiente(true);
        when(productRepository.findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE))
                .thenReturn(List.of(p));
        when(productRepository.findById(p.getId())).thenReturn(Optional.empty());

        assertThat(scheduler.announceBatch()).isEqualTo(1);

        verify(bus, never()).publishCertified(any());
        verify(productRepository, never()).recordAnnouncementFailure(any(), anyString());
    }

    // ────────────────────────────────────────────── la puerta de origen

    /**
     * Un producto verificado con la aduana incompleta NO se anuncia, y se dice por qué.
     *
     * <p>Qué se rompería: el destino lo daría de alta ACTIVE sin partida y el fallo aparecería con el
     * pedido ya cobrado. Verificar sigue permitido (es decisión del titular); lo que se frena es el
     * anuncio, y el motivo queda en {@code bus_error} para el panel de anuncios fallidos.
     */
    @Test
    void aVerifiedProductWithoutHsCodeIsNotAnnouncedAndKeepsReason() {
        ProductEntity p = pendiente(true);
        p.setHsCode(null);
        whenSearchingPending(p);

        assertThat(scheduler.announceBatch()).isZero();

        verify(bus, never()).publishCertified(any());
        verify(bus, never()).publishCategoryWithAncestors(any());
        verify(productRepository, never()).markBusAnnounced(any(), any());
        verify(productRepository).blockAnnouncement(eq(p.getId()),
                org.mockito.ArgumentMatchers.argThat(m -> m.startsWith("ADUANA_INCOMPLETA") && m.contains("HSCode")));
        // No es un fallo pasajero: no se gastan intentos reintentando lo que no se arregla esperando.
        verify(productRepository, never()).recordAnnouncementFailure(any(), anyString());
    }

    /** Un producto sin peso en producto NI en variantes tampoco sale: es lo que la guía exige. */
    @Test
    void aProductWithoutWeightIsNotAnnounced() {
        ProductEntity p = pendiente(true);
        p.setWeightGrams(null);
        p.setPackageWeightGrams(null);
        whenSearchingPending(p);

        scheduler.announceBatch();

        verify(bus, never()).publishCertified(any());
        verify(productRepository).blockAnnouncement(eq(p.getId()),
                org.mockito.ArgumentMatchers.argThat(m -> m.contains("UnitWeight")));
    }

    /** La puerta no frena lo que sale como retirada: retirar un producto defectuoso debe poder hacerse siempre. */
    @Test
    void withdrawingADecertifiedProductRequiresNoCustomsData() {
        ProductEntity p = pendiente(false);
        p.setHsCode(null);
        whenSearchingPending(p);

        assertThat(scheduler.announceBatch()).isEqualTo(1);

        verify(bus).publishWithdrawn(eq(p), anyString());
    }

    /**
     * PAUSADO o ARCHIVADO en origen equivale a RETIRADA en destino, aunque siga verificado.
     *
     * <p>Qué se rompería: el producto llegaba como alta y el destino lo dejaba ACTIVE (el writer publica
     * siempre ACTIVE), vendiendo en producción lo que aquí se había retirado.
     */
    @Test
    void aVerifiedButPausedProductIsAnnouncedAsWithdrawn() {
        ProductEntity paused = pendiente(true);
        paused.setStatus(ProductStatus.PAUSED);
        ProductEntity archived = pendiente(true);
        archived.setStatus(ProductStatus.ARCHIVED);
        when(productRepository.findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE))
                .thenReturn(List.of(paused, archived));
        when(productRepository.findById(paused.getId())).thenReturn(Optional.of(paused));
        when(productRepository.findById(archived.getId())).thenReturn(Optional.of(archived));

        assertThat(scheduler.announceBatch()).isEqualTo(2);

        verify(bus).publishWithdrawn(eq(paused), anyString());
        verify(bus).publishWithdrawn(eq(archived), anyString());
        verify(bus, never()).publishCertified(any());
    }

    // ────────────────────────────────────────────── qué pasa cuando falla

    /**
     * El fallo se ANOTA con su motivo. Es lo único que hace visible un producto que no llegó a destino:
     * la petición ya respondió 200 hace rato, así que sin esta anotación el admin se quedaría creyendo
     * que su producto está en producción.
     */
    @Test
    void aFailureRecordsTheReasonAndKeepsTheProductQueued() {
        ProductEntity p = pendiente(true);
        whenSearchingPending(p);
        when(catalogUseCase.exportProduct(p.getId())).thenThrow(new IllegalStateException("el bus no responde"));

        assertThat(scheduler.announceBatch()).isZero();

        verify(productRepository).recordAnnouncementFailure(eq(p.getId()), anyString());
        // Le quedan intentos: sigue PENDIENTE, no se da por perdido todavía.
        verify(productRepository, never()).giveUpAnnouncement(p.getId());
        verify(productRepository, never()).markBusAnnounced(any(), any());
    }

    /**
     * Agotados los intentos se da por perdido. No es rendirse: es sacarlo de la cola para que un producto
     * roto no consuma el lote de todos los ciclos y frene a los que sí pueden publicarse. Queda a la
     * vista en el panel con su motivo.
     */
    @Test
    void afterExhaustingAttemptsTheProductIsGivenUp() {
        ProductEntity p = pendiente(true);
        p.setBusAttempts(4); // con este intento llega a 5, el tope
        whenSearchingPending(p);
        when(catalogUseCase.exportProduct(p.getId())).thenThrow(new IllegalStateException("categoría inexistente"));

        scheduler.announceBatch();

        verify(productRepository).giveUpAnnouncement(p.getId());
    }

    /** Un producto que falla no puede llevarse por delante a los demás del lote. */
    @Test
    void aFailingProductDoesNotStopTheRest() {
        ProductEntity bad = pendiente(true);
        ProductEntity bueno = pendiente(true);
        when(productRepository.findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE))
                .thenReturn(List.of(bad, bueno));
        when(productRepository.findById(bad.getId())).thenReturn(Optional.of(bad));
        when(productRepository.findById(bueno.getId())).thenReturn(Optional.of(bueno));
        when(catalogUseCase.exportProduct(bad.getId())).thenThrow(new IllegalStateException("roto"));
        when(catalogUseCase.exportProduct(bueno.getId())).thenReturn(new BulkProductDtoIn());

        assertThat(scheduler.announceBatch()).isEqualTo(1);

        verify(productRepository).markBusAnnounced(eq(bueno.getId()), any(Instant.class));
        verify(productRepository).recordAnnouncementFailure(eq(bad.getId()), anyString());
    }

    /** Si la base tampoco deja anotar el fallo, el barrido aguanta: el producto sigue en la cola. */
    @Test
    void ifEvenTheFailureCannotBeRecordedTheSweepSurvives() {
        ProductEntity p = pendiente(true);
        whenSearchingPending(p);
        when(catalogUseCase.exportProduct(p.getId())).thenThrow(new IllegalStateException("roto"));
        doThrow(new IllegalStateException("base caída")).when(productRepository).recordAnnouncementFailure(any(),
                anyString());

        assertThat(scheduler.announceBatch()).isZero();
    }

    /** El motivo se guarda para enseñarlo en el panel: una traza entera no cabe ahí. */
    @Test
    void theReasonIsTrimmedToFitThePanel() {
        ProductEntity p = pendiente(true);
        whenSearchingPending(p);
        when(catalogUseCase.exportProduct(p.getId())).thenThrow(new IllegalStateException("x".repeat(2000)));

        scheduler.announceBatch();

        verify(productRepository).recordAnnouncementFailure(eq(p.getId()),
                org.mockito.ArgumentMatchers.argThat(m -> m.length() <= 500));
    }

    // ────────────────────────────────────────────── el planificador no se bloquea

    /**
     * El barrido ENCARGA el lote y vuelve; no lo ejecuta en el hilo del planificador.
     *
     * <p>No es un detalle de estilo. Con hilos virtuales {@code spring.task.scheduling.pool.size} se
     * ignora y solo hay UN hilo para todas las tareas programadas: en septiembre de 2026 el espejado de
     * vídeo se quedó cuatro horas en ese hilo y paró la bandeja de salida entera, así que los productos
     * dejaron de llegar a producción por una tarea que no tenía nada que ver.
     */
    @Test
    void theBatchDoesNotRunOnTheSchedulerThread() {
        AtomicInteger requests = new AtomicInteger();
        scheduler.orquestador = task -> requests.incrementAndGet(); // se encarga y NO se ejecuta
        whenSearchingPending(pendiente(true));

        scheduler.announcePending();

        assertThat(requests.get()).isEqualTo(1);
        verify(productRepository, never()).findTop50ByBusStatusOrderByUpdatedAtAsc(any());
    }

    /**
     * Dos lotes no se solapan. El barrido salta cada pocos segundos y un lote puede tardar más: sin el
     * candado, cada ciclo apilaría otro lote sobre los mismos productos y el destino recibiría el mismo
     * evento repetido tantas veces como ciclos cupieran.
     */
    @Test
    void noBatchStartsWhileThePreviousOneIsRunning() {
        AtomicInteger requests = new AtomicInteger();
        scheduler.orquestador = task -> requests.incrementAndGet(); // el lote queda «en marcha» para siempre

        scheduler.announcePending();
        scheduler.announcePending();

        assertThat(requests.get()).isEqualTo(1);
    }

    /** Apagado el anuncio, el barrido no toca nada: es la vía para pararlo en un entorno sin bus. */
    @Test
    void withAnnouncementOffTheSweepDoesNothing() throws Exception {
        set("enabled", false);
        AtomicInteger requests = new AtomicInteger();
        scheduler.orquestador = task -> requests.incrementAndGet();

        scheduler.announcePending();

        assertThat(requests.get()).isZero();
    }

    /** Sin bus configurado no hay nada que anunciar, y tampoco hay que marcar nada como fallido. */
    @Test
    void withoutConfiguredBusNothingIsAnnouncedNorRecorded() {
        when(proveedorDelBus.getIfAvailable()).thenReturn(null);

        assertThat(scheduler.announceBatch()).isZero();

        verify(productRepository, never()).findTop50ByBusStatusOrderByUpdatedAtAsc(any());
        verify(productRepository, never()).recordAnnouncementFailure(any(), anyString());
    }

    /** Sin pendientes no se consulta el contador: el barrido salta cada pocos segundos todo el día. */
    @Test
    void withNoPendingTheSweepDoesNoExtraQueries() {
        when(productRepository.findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE))
                .thenReturn(List.of());

        assertThat(scheduler.announceBatch()).isZero();

        verify(productRepository, never()).countByBusStatus(any());
    }

    private void whenSearchingPending(ProductEntity p) {
        when(productRepository.findTop50ByBusStatusOrderByUpdatedAtAsc(BusAnnouncementStatus.PENDIENTE))
                .thenReturn(List.of(p));
        when(productRepository.findById(p.getId())).thenReturn(Optional.of(p));
    }

    private static ProductEntity pendiente(boolean certified) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setExternalId("1688-" + UUID.randomUUID());
        p.setSlug("un-producto");
        p.setVerified(certified);
        p.setStatus(ProductStatus.ACTIVE);
        // Los cinco datos que exige la aduana, para que la puerta de origen deje pasar al producto base.
        p.setHsCode("611241");
        p.setWeightGrams(300);
        p.setBasePrice(new BigDecimal("12.50"));
        p.setTitleZh("连衣裙");
        p.setTranslations(new java.util.ArrayList<>(
                List.of(ProductTranslationEntity.builder().product(p).language("en").title("Dress").build())));
        p.setBusStatus(BusAnnouncementStatus.PENDIENTE);
        p.setBusAttempts(0);
        return p;
    }

    private void set(String campo, Object valor) throws Exception {
        Field f = BusAnnouncementScheduler.class.getDeclaredField(campo);
        f.setAccessible(true);
        f.set(scheduler, valor);
    }
}
