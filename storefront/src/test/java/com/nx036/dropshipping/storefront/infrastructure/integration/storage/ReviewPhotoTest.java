package com.nx036.dropshipping.storefront.infrastructure.integration.storage;

import com.nx036.dropshipping.catalog.infrastructure.integration.storage.ImageCompressor;
import com.nx036.dropshipping.common.infrastructure.integration.storage.ObjectStorageService;
import com.nx036.dropshipping.storefront.api.exception.ReviewImageException;
import com.nx036.dropshipping.storefront.domain.model.StoredReviewImage;
import com.nx036.dropshipping.testsupport.TestPhotos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Fotos que sube un comprador: lo que se rechaza se rechaza ANTES de decodificar nada y sin tocar el
 * almacén. Qué se rompería en producción: un atacante con una cuenta gastaría CPU y memoria del backend
 * (y disco del bucket) con ficheros que ni siquiera son imágenes.
 */
@DisplayName("Fotos de reseña · validar antes de gastar")
class ReviewPhotoTest {

    private ObjectStorageService storage;
    private ImageCompressor compressor;
    private ReviewPhoto service;

    @BeforeEach
    void setUp() {
        storage = mock(ObjectStorageService.class);
        compressor = mock(ImageCompressor.class);
        service = new ReviewPhoto(storage, compressor);
        ReflectionTestUtils.setField(service, "maximoPixeles", 40_000_000L);
        when(storage.isReady()).thenReturn(true);
    }

    private static byte[] fakeJpeg(int bytes) {
        byte[] d = new byte[bytes];
        d[0] = (byte) 0xFF;
        d[1] = (byte) 0xD8;
        d[2] = (byte) 0xFF;
        return d;
    }

    private void nothingTouched() {
        verifyNoInteractions(compressor);
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("cinco ficheros: 422 REVIEW_TOO_MANY_IMAGES sin llamar al compresor ni al almacén")
    void moreThanFour() {
        List<byte[]> five = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            five.add(fakeJpeg(100));
        }
        assertThatThrownBy(() -> service.save(five)).isInstanceOfSatisfying(ReviewImageException.class, e -> {
            assertThat(e.getCode()).isEqualTo("REVIEW_TOO_MANY_IMAGES");
            assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        });
        nothingTouched();
        verify(storage, never()).isReady();
    }

    @Test
    @DisplayName("un SVG o un HTML renombrado a .jpg: 422 REVIEW_IMAGE_INVALID por magic bytes")
    void notAnImage() {
        assertThatThrownBy(() -> service.save(List.of(TestPhotos.text("<svg onload=alert(1)/>"))))
                .isInstanceOfSatisfying(ReviewImageException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_INVALID");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                });
        assertThatThrownBy(() -> service.save(List.of(TestPhotos.text("<html><script>x</script>"))))
                .isInstanceOf(ReviewImageException.class);
        nothingTouched();
    }

    @Test
    @DisplayName("más de 5 MB: 413 REVIEW_IMAGE_TOO_LARGE antes de mirar el contenido")
    void tooHeavy() {
        assertThatThrownBy(() -> service.save(List.of(fakeJpeg(5 * 1024 * 1024 + 1))))
                .isInstanceOfSatisfying(ReviewImageException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_TOO_LARGE");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                });
        nothingTouched();
    }

    @Test
    @DisplayName("una foto con demasiados megapíxeles se rechaza leyendo solo la cabecera")
    void tooManyPixels() {
        when(compressor.dimensiones(any())).thenReturn(new int[]{9000, 9000});
        assertThatThrownBy(() -> service.save(List.of(fakeJpeg(1000)))).isInstanceOfSatisfying(
                ReviewImageException.class, e -> assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_INVALID"));
        verify(compressor, never()).recodificar(any());
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("almacén no listo: 503 REVIEW_IMAGES_UNAVAILABLE y no se decodifica nada")
    void storageDown() {
        when(storage.isReady()).thenReturn(false);
        assertThatThrownBy(() -> service.save(List.of(fakeJpeg(1000))))
                .isInstanceOfSatisfying(ReviewImageException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_IMAGES_UNAVAILABLE");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });
        nothingTouched();
    }

    @Test
    @DisplayName("si la recodificación falla la foto se rechaza y no se sube el original")
    void reencodingFails() {
        when(compressor.dimensiones(any())).thenReturn(new int[]{100, 100});
        when(compressor.recodificar(any())).thenThrow(new IllegalStateException("roto"));
        assertThatThrownBy(() -> service.save(List.of(fakeJpeg(1000)))).isInstanceOfSatisfying(
                ReviewImageException.class, e -> assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_INVALID"));
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("si una de las cuatro es inválida no se sube NINGUNA")
    void allOrNothing() {
        when(compressor.dimensiones(any())).thenReturn(new int[]{100, 100});
        when(compressor.recodificar(any()))
                .thenReturn(new ImageCompressor.CompressedImage(new byte[]{1, 2, 3}, "webp", "image/webp", 100, 100));
        assertThatThrownBy(() -> service.save(List.of(fakeJpeg(500), TestPhotos.text("hola mundo!!"))))
                .isInstanceOf(ReviewImageException.class);
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("cuatro fotos válidas: se recodifican y suben con la clave por hash, en orden")
    void happyPath() {
        when(compressor.dimensiones(any())).thenReturn(new int[]{800, 600});
        when(compressor.recodificar(any()))
                .thenReturn(new ImageCompressor.CompressedImage(new byte[]{1, 2, 3}, "webp", "image/webp", 800, 600));
        when(storage.upload(anyString(), any(), eq("image/webp"))).thenAnswer(i -> "https://cdn/" + i.getArgument(0));

        List<StoredReviewImage> storedOnes = service
                .save(List.of(fakeJpeg(500), fakeJpeg(501), fakeJpeg(502), fakeJpeg(503)));

        assertThat(storedOnes).hasSize(4);
        assertThat(storedOnes.get(0).width()).isEqualTo(800);
        assertThat(storedOnes.get(0).height()).isEqualTo(600);
        ArgumentCaptor<String> clave = ArgumentCaptor.forClass(String.class);
        verify(storage, times(4)).upload(clave.capture(), any(), eq("image/webp"));
        // sha256 de {1,2,3}: el nombre lo manda el CONTENIDO guardado, no el fichero que subió el comprador.
        assertThat(clave.getValue())
                .isEqualTo("media/03/039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81.webp");
        assertThat(storedOnes.get(0).url()).startsWith("https://cdn/media/03/");
    }

    @Test
    @DisplayName("sin ficheros no hace nada, ni siquiera mira el almacén")
    void sinFotos() {
        assertThat(service.save(List.of())).isEmpty();
        verify(storage, never()).isReady();
    }

    @Test
    @DisplayName("el tope por defecto admite una foto de 24 MP y rechaza una de 30 MP")
    void defaultPixelCap() {
        ReviewPhoto withDefaults = new ReviewPhoto(storage, compressor);
        when(compressor.dimensiones(any())).thenReturn(new int[]{6000, 5000});
        assertThatThrownBy(() -> withDefaults.save(List.of(fakeJpeg(1000)))).isInstanceOf(ReviewImageException.class);
        verify(compressor, never()).recodificar(any());
    }

    @Test
    @DisplayName("no se decodifican más de dos fotos a la vez")
    void boundedDecodings() throws InterruptedException {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch releaser = new CountDownLatch(1);
        when(compressor.dimensiones(any())).thenReturn(new int[]{100, 100});
        when(compressor.recodificar(any())).thenAnswer(call -> {
            peak.accumulateAndGet(inside.incrementAndGet(), Math::max);
            releaser.await(5, TimeUnit.SECONDS);
            inside.decrementAndGet();
            return new ImageCompressor.CompressedImage(new byte[]{1}, "webp", "image/webp", 100, 100);
        });
        when(storage.upload(anyString(), any(), anyString())).thenReturn("https://medios/x.webp");
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            threads.add(Thread.ofVirtual().start(() -> service.save(List.of(fakeJpeg(1000)))));
        }
        Thread.sleep(500);
        assertThat(peak.get()).isEqualTo(2);
        releaser.countDown();
        for (Thread thread : threads) {
            thread.join(10_000);
        }
        assertThat(peak.get()).isEqualTo(2);
    }
}
