package com.nx036.dropshipping.catalog.infrastructure.integration.storage;

import com.nx036.dropshipping.catalog.domain.enums.MirrorStatus;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.MirroredSourceImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.MirroredSourceImageRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductImageRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.VariantValueRepository;
import com.nx036.dropshipping.common.infrastructure.integration.storage.ObjectStorageService;
import com.nx036.dropshipping.common.infrastructure.integration.storage.PerOriginDownloadLimiter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Lo que impide que el catálogo tarde meses en espejarse: no bajar dos veces la misma URL, no pedirle
 * al proveedor más de lo que tolera, y no comprimir en el camino crítico.
 *
 * <p>Qué se rompería en producción si estas pruebas fallaran: con 100.000 productos son unos 5,2
 * millones de descargas a ~4.200/hora, es decir 52 días con las fichas enseñando el hueco. El
 * proveedor responde 403 a quien enlaza sus imágenes desde otra web, así que una imagen sin espejar
 * es una imagen rota para el comprador.
 */
@ExtendWith(MockitoExtension.class)
class MirroringSavesDownloadsTest {

    @Mock
    ProductImageRepository imageRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    VariantValueRepository variantValueRepository;
    @Mock
    ObjectStorageService storage;
    @Mock
    MirroredSourceImageRepository mirroredSources;
    @Spy
    PerOriginDownloadLimiter limiter = new PerOriginDownloadLimiter(2, 5);
    @Mock
    private OnDemandMirroring requests;
    @InjectMocks
    ImageMirrorService service;

    private static final String URL = "https://cbu01.alicdn.com/img/ibank/2026/foto_!!123-0-cib.jpg";

    @Test
    void anAlreadyDownloadedUrlIsReusedWithoutTouchingTheNetworkAgain() {
        UUID id = UUID.randomUUID();
        when(mirroredSources.findById(ImageMirrorService.hashDeUrl(URL)))
                .thenReturn(Optional.of(MirroredSourceImageEntity.builder().urlHash(ImageMirrorService.hashDeUrl(URL))
                        .sourceUrl(URL).cdnUrl("https://img.nx036.com/product-images/media/ab/abcd.webp").bytes(1234L)
                        .hash("abcd").width(800).height(600).compressed(true).createdAt(Instant.now())
                        .usedAt(Instant.now()).timesUsed(1).build()));

        boolean mirrored = service.mirrorOne(id, URL);

        assertThat(mirrored).isTrue();
        // La ficha queda apuntando a lo que ya teníamos, sin pasar por el proveedor.
        verify(imageRepository).markMirrored(eq(id), eq("https://img.nx036.com/product-images/media/ab/abcd.webp"),
                eq(1234L), eq("abcd"), eq(800), eq(600), eq(MirrorStatus.MIRRORED), any(Instant.class));
        // Y se anota el reaprovechamiento: es la única forma de saber si esta memoria sirve de algo.
        verify(mirroredSources).anotaUso(eq(ImageMirrorService.hashDeUrl(URL)), any(Instant.class));
        // Venía comprimida, así que la segunda pasada no tiene nada que hacer con ella.
        verify(imageRepository).markUncompressed(eq(id), any(Instant.class));
        // Nada tocó el almacenamiento para subir: no hubo descarga.
        verify(storage, never()).upload(any(), any(), any());
    }

    @Test
    void anUnknownUrlIsNotTakenAsMirroredWithoutDownloadingIt() {
        UUID id = UUID.randomUUID();
        when(mirroredSources.findById(any())).thenReturn(Optional.empty());

        // Sin red, la descarga falla y la imagen se marca como fallida. Lo que importa aquí es que NO
        // se inventa un espejado: una URL desconocida tiene que intentar bajarse de verdad.
        boolean mirrored = service.mirrorOne(id, "https://ejemplo.invalido/no-existe.jpg");

        assertThat(mirrored).isFalse();
        verify(imageRepository).markFailed(id);
        verify(imageRepository, never()).markMirrored(any(), any(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void theUrlHashIsStableAndTellsSimilarUrlsApart() {
        // La clave de la memoria de orígenes. Si dejara de ser estable, cada arranque volvería a bajar
        // el catálogo entero; si no distinguiera, una ficha acabaría con la foto de otra.
        assertThat(ImageMirrorService.hashDeUrl(URL)).isEqualTo(ImageMirrorService.hashDeUrl(URL));
        assertThat(ImageMirrorService.hashDeUrl(URL)).hasSize(64);
        assertThat(ImageMirrorService.hashDeUrl(URL))
                .isNotEqualTo(ImageMirrorService.hashDeUrl(URL.replace("123", "124")));
        // Los espacios de sobra no cuentan: la misma URL con un salto de línea pegado es la misma URL.
        assertThat(ImageMirrorService.hashDeUrl("  " + URL + "\n")).isEqualTo(ImageMirrorService.hashDeUrl(URL));
    }

    @Test
    void theSupplierNeverGetsMoreSimultaneousDownloadsThanAllowed() throws Exception {
        // Dos permisos por host: por muchas que se lancen, el proveedor nunca ve más de dos a la vez.
        // Sin este techo, escalar el espejado deja de ser un problema de rendimiento y pasa a ser uno
        // de acceso — 1688 corta a quien insiste, y entonces no hay catálogo que espejar.
        //
        // Se coordina con cerrojos y no con esperas de reloj: las seis tareas entran y se quedan
        // retenidas hasta que la prueba las suelta, así el recuento es exacto y no depende del tiempo.
        PerOriginDownloadLimiter limite = new PerOriginDownloadLimiter(2, 30);
        CountDownLatch twoInside = new CountDownLatch(2);
        CountDownLatch releaser = new CountDownLatch(1);
        AtomicInteger entered = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();

        for (int i = 0; i < 6; i++) {
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    limite.withPermission(URL, () -> {
                        entered.incrementAndGet();
                        twoInside.countDown();
                        releaser.await();
                        return null;
                    });
                } catch (Exception e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        assertThat(twoInside.await(30, TimeUnit.SECONDS)).isTrue();
        // Con dos retenidas dentro, las otras cuatro están esperando turno: ni una más ha pasado.
        assertThat(limite.inFlight().get("cbu01.alicdn.com")).isEqualTo(2);
        assertThat(entered.get()).isEqualTo(2);

        releaser.countDown();
        for (Thread h : threads) {
            h.join();
        }
        // Al soltar, todas acaban pasando: el techo regula el ritmo, no descarta trabajo.
        assertThat(entered.get()).isEqualTo(6);
    }

    @Test
    void eachSupplierHasItsOwnCeilingAndASlowOneDoesNotHoldBackTheOther() throws Exception {
        PerOriginDownloadLimiter limite = new PerOriginDownloadLimiter(1, 5);
        // Con el único permiso de alicdn cogido, otro host tiene que poder pasar igualmente.
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch releaser = new CountDownLatch(1);
        Thread occupier = Thread.ofVirtual().start(() -> {
            try {
                limite.withPermission(URL, () -> {
                    inside.countDown();
                    releaser.await();
                    return null;
                });
            } catch (Exception e) {
                Thread.currentThread().interrupt();
            }
        });

        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();
        String otherSupplier = limite.withPermission("https://otro-proveedor.example/foto.jpg", () -> "pasó");
        assertThat(otherSupplier).isEqualTo("pasó");
        releaser.countDown();
        occupier.join();
    }

    @Test
    void theSecondPassKeepsTheOriginalIfCompressingDoesNotLightenIt() {
        // Las fotos ya optimizadas en origen no mejoran al recomprimir. Reescribirlas costaría una
        // subida y cambiaría su URL sin ganar nada — y una URL que cambia invalida lo que el borde
        // tuviera guardado.
        ProductImageEntity img = ProductImageEntity.builder().build();
        img.setId(UUID.randomUUID());
        img.setCdnUrl("https://img.nx036.com/product-images/media/ab/abcd.webp");
        when(imageRepository.findPendingCompression(any())).thenReturn(List.of(img));
        when(storage.bytesFromPublicUrl(img.getCdnUrl())).thenReturn(new byte[0]);

        int aligeradas = service.compressPendingBatch(10);

        assertThat(aligeradas).isZero();
        verify(imageRepository).markUncompressed(eq(img.getId()), any(Instant.class));
        verify(storage, never()).upload(any(), any(), any());
    }

    @Test
    void withNothingPendingTheSecondPassDoesNothing() {
        when(imageRepository.findPendingCompression(any())).thenReturn(List.of());

        assertThat(service.compressPendingBatch(10)).isZero();

        verify(storage, never()).bytesFromPublicUrl(any());
        verify(imageRepository, never()).markUncompressed(any(), any());
    }

    @Test
    void theUrlMemoryAlsoSavesInTheVARIANTS() throws Exception {
        // Aquí está el grueso del ahorro y es donde faltaba: de las 449.035 URLs del catálogo,
        // 272.758 son de variante —el 61%—, porque una variante de color usa la misma foto en todas
        // sus tallas. Si esta prueba falla, volvemos a bajar de 1688 imágenes que ya tenemos.
        UUID variant = UUID.randomUUID();
        ProductVariantEntity fila = ProductVariantEntity.builder().build();
        fila.setId(variant);
        fila.setImageSourceUrl(URL);
        when(mirroredSources.findById(ImageMirrorService.hashDeUrl(URL)))
                .thenReturn(Optional.of(MirroredSourceImageEntity.builder().urlHash(ImageMirrorService.hashDeUrl(URL))
                        .sourceUrl(URL).cdnUrl("https://img.nx036.com/product-images/media/ab/abcd.webp").bytes(1234L)
                        .hash("abcd").width(800).height(600).compressed(true).createdAt(Instant.now())
                        .usedAt(Instant.now()).timesUsed(1).build()));
        when(variantRepository.findNeedingImageMirrorByProducts(any(), any())).thenReturn(List.of(fila));
        when(variantValueRepository.findNeedingImageMirrorByProducts(any(), any())).thenReturn(List.of());
        when(storage.isReady()).thenReturn(true);
        when(storage.publicUrl()).thenReturn("https://img.nx036.com/product-images");

        service.mirrorVariantImagesOf(List.of(UUID.randomUUID()));

        // La variante queda apuntando a lo que ya teníamos, sin descargar ni subir nada.
        verify(variantRepository).markImageCdn(variant, "https://img.nx036.com/product-images/media/ab/abcd.webp");
        verify(mirroredSources).anotaUso(eq(ImageMirrorService.hashDeUrl(URL)), any(Instant.class));
        verify(storage, never()).upload(any(), any(), any());
    }
}
