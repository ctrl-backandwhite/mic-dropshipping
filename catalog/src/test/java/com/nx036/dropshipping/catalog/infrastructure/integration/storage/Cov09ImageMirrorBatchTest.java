package com.nx036.dropshipping.catalog.infrastructure.integration.storage;

import com.nx036.dropshipping.catalog.domain.enums.MirrorStatus;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.ProductIndexer;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.MirroredSourceImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductImageRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.VariantValueRepository;
import com.nx036.dropshipping.common.infrastructure.integration.storage.ObjectStorageService;
import com.nx036.dropshipping.common.infrastructure.integration.storage.PerOriginDownloadLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Espejado de imágenes: pases en background (import y reindex) y barrido de variantes/valores.
 *
 * <p>Todos los orígenes de estos tests apuntan a {@code 127.0.0.1}, así que el guard anti-SSRF los
 * rechaza ANTES de abrir ninguna conexión: la descarga real nunca ocurre y el test no depende de la red.
 * Lo que se fija aquí es qué pasa cuando una imagen no se puede espejar — que se marque el fallo y que
 * el resto del lote siga— y que los pases en background respeten el interruptor y no se disparen en vacío.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov09ImageMirrorBatchTest {

    @Mock
    ProductImageRepository imageRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    VariantValueRepository variantValueRepository;
    @Mock
    ObjectStorageService storage;
    @Mock
    ProductIndexer productIndexer;
    @Mock
    com.nx036.dropshipping.catalog.infrastructure.persistence.repository.MirroredSourceImageRepository mirroredSources;
    /**
     * El limitador va de verdad, no simulado: es una clase sin dependencias y lo que hace —dar turno y
     * devolverlo— tiene que ocurrir para que la descarga se intente. Un simulacro devolvería nulo y la
     * prueba mediría otra cosa.
     */
    @org.mockito.Spy
    PerOriginDownloadLimiter limiter = new PerOriginDownloadLimiter(6, 120);
    @Mock
    private OnDemandMirroring requests;
    @InjectMocks
    ImageMirrorService service;

    /**
     * El barrido encarga el lote a otro hilo para no dejar bloqueado al planificador —que es uno solo
     * para las 18 tareas programadas—. En las pruebas se sustituye por uno que ejecuta en el hilo que
     * llama, y así se comprueba el resultado del lote sin esperas ni relojes.
     */
    @BeforeEach
    void runTheBatchOnThisSameThread() {
        service.orchestrator = Runnable::run;
    }

    /** URL sintácticamente válida pero interna: el guard anti-SSRF la rechaza sin salir a la red. */
    private static final String UNREACHABLE_SOURCE = "http://127.0.0.1/foto.jpg";

    private void setField(String name, Object value) throws Exception {
        Field f = ImageMirrorService.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(service, value);
    }

    private static ProductImageEntity image(UUID id, String sourceUrl) {
        ProductImageEntity img = ProductImageEntity.builder().sourceUrl(sourceUrl).mirrorStatus(MirrorStatus.PENDING)
                .build();
        img.setId(id); // el id lo hereda de BaseEntity, no lo cubre el @Builder
        return img;
    }

    // ---------------------------------------------------------- pase al importar productos

    @Test
    void thePassOnImportDoesNotRunWithMirroringOff() throws Exception {
        setField("mirrorEnabled", false);

        service.mirrorProductsAsync(List.of(UUID.randomUUID()));

        verifyNoInteractions(imageRepository, productIndexer);
    }

    @Test
    void thePassOnImportWithoutProductsQueriesNothing() throws Exception {
        setField("mirrorEnabled", true);

        service.mirrorProductsAsync(List.of());
        service.mirrorProductsAsync(null);

        verifyNoInteractions(imageRepository, productIndexer);
    }

    @Test
    void thePassOnImportWithoutPendingImagesReindexesNothing() throws Exception {
        // Reindexar sin haber espejado nada solo genera trabajo inútil en OpenSearch.
        setField("mirrorEnabled", true);
        List<UUID> products = List.of(UUID.randomUUID());
        when(imageRepository.findByProductIdInAndMirrorStatus(products, MirrorStatus.PENDING)).thenReturn(List.of());

        service.mirrorProductsAsync(products);

        verify(imageRepository, never()).findProductIdsByImageIds(anyList());
        verifyNoInteractions(productIndexer);
    }

    @Test
    void anImageUndownloadableOnImportStaysFailedAndIsNotReindexed() throws Exception {
        setField("mirrorEnabled", true);
        List<UUID> products = List.of(UUID.randomUUID());
        UUID imageId = UUID.randomUUID();
        when(imageRepository.findByProductIdInAndMirrorStatus(products, MirrorStatus.PENDING))
                .thenReturn(List.of(image(imageId, UNREACHABLE_SOURCE)));

        service.mirrorProductsAsync(products);

        // Desde el 26-ago-2026 el fallo no solo marca estado: suma un intento, que es lo que espacia
        // el siguiente y evita repetir la avalancha que dejó 415 productos fuera del escaparate.
        //
        // Desde el 5-sep-2026 ese intento se anota ANTES de tocar la imagen, no después. El motivo:
        // una imagen mató el proceso entero con un SIGSEGV dentro del codificador WebP, y como el
        // conteo iba al final, esa imagen volvía intacta al siguiente lote y tumbaba las réplicas en
        // bucle. Anotándolo antes, la cuenta sobrevive aunque el proceso no.
        verify(imageRepository).recordAttemptBeforeProcessing(imageId);
        verify(imageRepository).markFailed(imageId);

        verify(imageRepository, never()).markMirrored(any(), any(), any(), any(), any(), any(), any(), any());
        verifyNoInteractions(productIndexer);
    }

    // ---------------------------------------------------------- pase completo tras reindexar

    @Test
    void theFullPassDoesNotRunWithMirroringOff() throws Exception {
        setField("mirrorEnabled", false);

        service.mirrorAllPendingAsync();

        verify(imageRepository, never()).countByMirrorStatus(any());
    }

    @Test
    void theFullPassStopsAsSoonAsNothingIsPending() throws Exception {
        // Sin esta condición de parada el pase daría sus 500 vueltas en vacío en cada reindex del admin.
        setField("mirrorEnabled", true);
        setField("mirrorBatch", 50);
        when(imageRepository.countByMirrorStatus(MirrorStatus.PENDING)).thenReturn(1L, 0L);
        when(imageRepository.findTop100ByMirrorStatusOrderByCreatedAtDesc(MirrorStatus.PENDING)).thenReturn(List.of());

        service.mirrorAllPendingAsync();

        verify(imageRepository, times(1)).findTop100ByMirrorStatusOrderByCreatedAtDesc(MirrorStatus.PENDING);
    }

    @Test
    void theFullPassWithZeroPendingDoesNotEvenRequestABatch() throws Exception {
        setField("mirrorEnabled", true);
        when(imageRepository.countByMirrorStatus(MirrorStatus.PENDING)).thenReturn(0L);

        service.mirrorAllPendingAsync();

        verify(imageRepository, never()).findTop100ByMirrorStatusOrderByCreatedAtDesc(any());
    }

    // ---------------------------------------------------------- variantes y valores de eje

    @Test
    void anUndownloadableVariantPhotoIsMarkedFailedAndDoesNotCutTheBatch() {
        // El barrido no puede pararse en la primera foto muerta: el resto de colores se quedaría sin espejar.
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://cdn.example.com/");
        UUID variantA = UUID.randomUUID();
        UUID variantB = UUID.randomUUID();
        ProductVariantEntity a = ProductVariantEntity.builder().imageSourceUrl(UNREACHABLE_SOURCE).build();
        a.setId(variantA);
        ProductVariantEntity b = ProductVariantEntity.builder().imageSourceUrl(UNREACHABLE_SOURCE).build();
        b.setId(variantB);
        when(variantRepository.findNeedingImageMirror(eq("https://cdn.example.com%"), any())).thenReturn(List.of(a, b));
        UUID valueId = UUID.randomUUID();
        VariantValueEntity vv = VariantValueEntity.builder().imageSourceUrl(UNREACHABLE_SOURCE).build();
        vv.setId(valueId);
        when(variantValueRepository.findNeedingImageMirror(eq("https://cdn.example.com%"), any()))
                .thenReturn(List.of(vv));

        service.mirrorVariantImagesBatch(10);

        verify(variantRepository).markImageFailed(eq(variantA), any(Instant.class));
        verify(variantRepository).markImageFailed(eq(variantB), any(Instant.class));
        // El fallo de las variantes no impide seguir con los valores de eje (la foto de cada color).
        verify(variantValueRepository).markImageFailed(eq(valueId), any(Instant.class));
        verify(variantRepository, never()).markImageCdn(any(), any());
        verify(variantValueRepository, never()).markImageCdn(any(), any());
    }

    @Test
    void aNullVariantSourceDoesNotBreakTheSweep() {
        // Una variante sin URL de origen debe caer en el mismo camino de fallo, no reventar el job.
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://cdn.example.com");
        UUID variantId = UUID.randomUUID();
        ProductVariantEntity v = ProductVariantEntity.builder().imageSourceUrl(null).build();
        v.setId(variantId);
        when(variantRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of(v));
        when(variantValueRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of());

        assertThatCode(() -> service.mirrorVariantImagesBatch(5)).doesNotThrowAnyException();

        verify(variantRepository).markImageFailed(eq(variantId), any(Instant.class));
    }

    /**
     * LAS MUESTRAS DE COLOR SE DESCARGAN EN PARALELO, como las fotos de producto.
     *
     * <p>Iban de UNA EN UNA, y el ajuste de concurrencia ni las rozaba: el pool solo lo usaba el barrido
     * de fotos de producto. Medido en PRE el 18-sep-2026: 93.448 muestras con origen y 9.351 espejadas,
     * avanzando a ~510/hora. Casi SIETE DÍAS para las que faltaban, y no por falta de máquina —el nodo
     * al 16% de CPU y el pod sin límite—, sino porque se esperaba a cada descarga antes de pedir la
     * siguiente. El trabajo es espera de red, que es justo lo que se paraleliza bien.
     *
     * <p>Se comprueba que se PIDE el trabajo al pool, que es lo que decide si hay paralelismo; que cada
     * imagen acabe marcada ya lo cubren las pruebas de al lado.
     */
    @Test
    void variantAndSwatchImagesAreDownloadedInParallel() throws Exception {
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://cdn.example.com/");
        ProductVariantEntity v = ProductVariantEntity.builder().imageSourceUrl(UNREACHABLE_SOURCE).build();
        v.setId(UUID.randomUUID());
        VariantValueEntity vv = VariantValueEntity.builder().imageSourceUrl(UNREACHABLE_SOURCE).build();
        vv.setId(UUID.randomUUID());
        when(variantRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of(v));
        when(variantValueRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of(vv));
        ExecutorService spy = Mockito.spy(Executors.newFixedThreadPool(2));
        ReflectionTestUtils.setField(service, "pool", spy);

        service.mirrorVariantImagesBatch(10);

        // Dos trabajos encargados al pool: la variante y la muestra de color. Con el bucle en serie
        // este contador se queda en cero porque nunca se le pide nada.
        verify(spy, times(2)).submit(any(Callable.class));
        spy.shutdownNow();
    }

    /** Con el espejado en su propio despliegue, la tienda no descarga: se lo pide al trabajador. */
    @Test
    void withMirroringOffItTakesOwnershipAndDoesNotDownload() throws Exception {
        setField("mirrorEnabled", false);
        List<UUID> ids = List.of(UUID.randomUUID());

        service.mirrorProductsAsync(ids);

        verify(requests).request(ids);
        verifyNoInteractions(imageRepository, variantRepository, variantValueRepository);
    }

    @Test
    void aBatchThatChangesNothingDoesNotNotify() {
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://cdn.example.com");
        when(variantRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of());
        when(variantValueRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of());

        service.mirrorVariantImagesBatch(10);

        assertThat(service.collectChanges()).isFalse();
    }

    @Test
    void aBatchThatCopiesSomethingNotifiesOnce() {
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://cdn.example.com");
        VariantValueEntity vv = VariantValueEntity.builder().imageSourceUrl(UNREACHABLE_SOURCE).build();
        vv.setId(UUID.randomUUID());
        when(variantRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of());
        when(variantValueRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of(vv));
        when(mirroredSources.findById(any())).thenReturn(Optional
                .of(MirroredSourceImageEntity.builder().urlHash("h").cdnUrl("https://cdn.example.com/a.webp").build()));

        service.mirrorVariantImagesBatch(10);

        assertThat(service.collectChanges()).isTrue();
        assertThat(service.collectChanges()).isFalse();
    }

    // ---------------------------------------------------------- gating y saneo del job programado

    @Test
    void withStorageDownTheJobDoesNotTouchTheDatabase() throws Exception {
        setField("mirrorEnabled", true);
        when(storage.isReady()).thenReturn(false);

        service.mirrorPendingScheduled();

        verifyNoInteractions(imageRepository, variantRepository, variantValueRepository);
    }

    @Test
    void ifTheInitialCleanupFailsTheJobCarriesOnAndDoesNotRepeatItNextCycle() throws Exception {
        // El auto-heal es oportunista: que falle no puede dejar el espejado parado ni repetirse en bucle.
        setField("mirrorEnabled", true);
        setField("mirrorBatch", 50);
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://cdn.example.com");
        when(storage.listKeys()).thenReturn(Set.of());
        when(imageRepository.requeueNotMirrored(any())).thenThrow(new IllegalStateException("BD caída"));
        when(imageRepository.findTop100ByMirrorStatusOrderByCreatedAtDesc(MirrorStatus.PENDING)).thenReturn(List.of());
        when(variantRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of());
        when(variantValueRepository.findNeedingImageMirror(any(), any())).thenReturn(List.of());

        service.mirrorPendingScheduled();
        service.mirrorPendingScheduled();

        verify(imageRepository, times(1)).requeueNotMirrored(any());
        verify(imageRepository, times(2)).findTop100ByMirrorStatusOrderByCreatedAtDesc(MirrorStatus.PENDING);
    }

    /**
     * Las anotaciones están donde deben, y ningún método asíncrono devuelve algo que Spring no admita.
     *
     * <p>Esta prueba existe por un fallo concreto: al añadir {@code reencolarParaComprimir} se coló entre
     * el {@code @Async} y el método al que pertenecía. El resultado fue doble y ninguna prueba con dobles
     * lo veía —el proxy de Spring no participa ahí—: el método nuevo pasó a ser asíncrono devolviendo un
     * record, que Spring rechaza en tiempo de ejecución con «Invalid return type for async method»; y
     * {@code mirrorAllPendingAsync}, que es el pase completo que dispara «reindexar» desde el panel, se
     * quedó SIN anotación y habría bloqueado la petición HTTP hasta drenar 500 rondas de lotes.
     */
    @Test
    @DisplayName("ningún método @Async devuelve algo distinto de void o Future")
    void noAsyncMethodReturnsAnUnsupportedValue() {
        for (java.lang.reflect.Method m : ImageMirrorService.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(org.springframework.scheduling.annotation.Async.class)) {
                assertThat(m.getReturnType()).as("El método @Async %s debe devolver void o Future", m.getName())
                        .satisfiesAnyOf(kind -> assertThat(kind).isEqualTo(void.class),
                                kind -> assertThat(java.util.concurrent.Future.class).isAssignableFrom(kind));
            }
        }
    }

    /** El pase completo que dispara «reindexar» TIENE que ser asíncrono: si no, la petición se cuelga. */
    @Test
    @DisplayName("el pase completo tras reindexar sigue siendo asíncrono")
    void theFullPassIsStillAsynchronous() throws Exception {
        assertThat(ImageMirrorService.class.getDeclaredMethod("mirrorAllPendingAsync")
                .isAnnotationPresent(org.springframework.scheduling.annotation.Async.class)).isTrue();
    }
}
