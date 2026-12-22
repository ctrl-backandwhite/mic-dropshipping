package com.nexaplatform.dropshipping.infrastructure.integration.storage;

import com.nexaplatform.dropshipping.api.exception.ReviewImageException;
import com.nexaplatform.dropshipping.domain.model.StoredReviewImage;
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
class FotoDeResenaTest {

    private ObjectStorageService storage;
    private CompresorDeImagen compresor;
    private FotoDeResena servicio;

    @BeforeEach
    void montar() {
        storage = mock(ObjectStorageService.class);
        compresor = mock(CompresorDeImagen.class);
        servicio = new FotoDeResena(storage, compresor);
        ReflectionTestUtils.setField(servicio, "maximoPixeles", 40_000_000L);
        when(storage.isReady()).thenReturn(true);
    }

    private static byte[] jpegFalso(int bytes) {
        byte[] d = new byte[bytes];
        d[0] = (byte) 0xFF;
        d[1] = (byte) 0xD8;
        d[2] = (byte) 0xFF;
        return d;
    }

    private void nadaTocado() {
        verifyNoInteractions(compresor);
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("cinco ficheros: 422 REVIEW_TOO_MANY_IMAGES sin llamar al compresor ni al almacén")
    void masDeCuatro() {
        List<byte[]> cinco = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            cinco.add(jpegFalso(100));
        }
        assertThatThrownBy(() -> servicio.guardar(cinco)).isInstanceOfSatisfying(ReviewImageException.class, e -> {
            assertThat(e.getCode()).isEqualTo("REVIEW_TOO_MANY_IMAGES");
            assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        });
        nadaTocado();
        verify(storage, never()).isReady();
    }

    @Test
    @DisplayName("un SVG o un HTML renombrado a .jpg: 422 REVIEW_IMAGE_INVALID por magic bytes")
    void noEsImagen() {
        assertThatThrownBy(() -> servicio.guardar(List.of(FotosDePrueba.texto("<svg onload=alert(1)/>"))))
                .isInstanceOfSatisfying(ReviewImageException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_INVALID");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                });
        assertThatThrownBy(() -> servicio.guardar(List.of(FotosDePrueba.texto("<html><script>x</script>"))))
                .isInstanceOf(ReviewImageException.class);
        nadaTocado();
    }

    @Test
    @DisplayName("más de 5 MB: 413 REVIEW_IMAGE_TOO_LARGE antes de mirar el contenido")
    void demasiadoPesada() {
        assertThatThrownBy(() -> servicio.guardar(List.of(jpegFalso(5 * 1024 * 1024 + 1))))
                .isInstanceOfSatisfying(ReviewImageException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_TOO_LARGE");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                });
        nadaTocado();
    }

    @Test
    @DisplayName("una foto con demasiados megapíxeles se rechaza leyendo solo la cabecera")
    void demasiadosPixeles() {
        when(compresor.dimensiones(any())).thenReturn(new int[]{9000, 9000});
        assertThatThrownBy(() -> servicio.guardar(List.of(jpegFalso(1000)))).isInstanceOfSatisfying(
                ReviewImageException.class, e -> assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_INVALID"));
        verify(compresor, never()).recodificar(any());
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("almacén no listo: 503 REVIEW_IMAGES_UNAVAILABLE y no se decodifica nada")
    void almacenCaido() {
        when(storage.isReady()).thenReturn(false);
        assertThatThrownBy(() -> servicio.guardar(List.of(jpegFalso(1000))))
                .isInstanceOfSatisfying(ReviewImageException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_IMAGES_UNAVAILABLE");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                });
        nadaTocado();
    }

    @Test
    @DisplayName("si la recodificación falla la foto se rechaza y no se sube el original")
    void recodificarFalla() {
        when(compresor.dimensiones(any())).thenReturn(new int[]{100, 100});
        when(compresor.recodificar(any())).thenThrow(new IllegalStateException("roto"));
        assertThatThrownBy(() -> servicio.guardar(List.of(jpegFalso(1000)))).isInstanceOfSatisfying(
                ReviewImageException.class, e -> assertThat(e.getCode()).isEqualTo("REVIEW_IMAGE_INVALID"));
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("si una de las cuatro es inválida no se sube NINGUNA")
    void todoONada() {
        when(compresor.dimensiones(any())).thenReturn(new int[]{100, 100});
        when(compresor.recodificar(any()))
                .thenReturn(new CompresorDeImagen.Comprimida(new byte[]{1, 2, 3}, "webp", "image/webp", 100, 100));
        assertThatThrownBy(() -> servicio.guardar(List.of(jpegFalso(500), FotosDePrueba.texto("hola mundo!!"))))
                .isInstanceOf(ReviewImageException.class);
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("cuatro fotos válidas: se recodifican y suben con la clave por hash, en orden")
    void caminoFeliz() {
        when(compresor.dimensiones(any())).thenReturn(new int[]{800, 600});
        when(compresor.recodificar(any()))
                .thenReturn(new CompresorDeImagen.Comprimida(new byte[]{1, 2, 3}, "webp", "image/webp", 800, 600));
        when(storage.upload(anyString(), any(), eq("image/webp"))).thenAnswer(i -> "https://cdn/" + i.getArgument(0));

        List<StoredReviewImage> guardadas = servicio
                .guardar(List.of(jpegFalso(500), jpegFalso(501), jpegFalso(502), jpegFalso(503)));

        assertThat(guardadas).hasSize(4);
        assertThat(guardadas.get(0).width()).isEqualTo(800);
        assertThat(guardadas.get(0).height()).isEqualTo(600);
        ArgumentCaptor<String> clave = ArgumentCaptor.forClass(String.class);
        verify(storage, times(4)).upload(clave.capture(), any(), eq("image/webp"));
        // sha256 de {1,2,3}: el nombre lo manda el CONTENIDO guardado, no el fichero que subió el comprador.
        assertThat(clave.getValue())
                .isEqualTo("media/03/039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81.webp");
        assertThat(guardadas.get(0).url()).startsWith("https://cdn/media/03/");
    }

    @Test
    @DisplayName("sin ficheros no hace nada, ni siquiera mira el almacén")
    void sinFotos() {
        assertThat(servicio.guardar(List.of())).isEmpty();
        verify(storage, never()).isReady();
    }

    @Test
    @DisplayName("el tope por defecto admite una foto de 24 MP y rechaza una de 30 MP")
    void topeDePixelesPorDefecto() {
        FotoDeResena deSerie = new FotoDeResena(storage, compresor);
        when(compresor.dimensiones(any())).thenReturn(new int[]{6000, 5000});
        assertThatThrownBy(() -> deSerie.guardar(List.of(jpegFalso(1000)))).isInstanceOf(ReviewImageException.class);
        verify(compresor, never()).recodificar(any());
    }

    @Test
    @DisplayName("no se decodifican más de dos fotos a la vez")
    void decodificacionesAcotadas() throws InterruptedException {
        AtomicInteger dentro = new AtomicInteger();
        AtomicInteger pico = new AtomicInteger();
        CountDownLatch suelta = new CountDownLatch(1);
        when(compresor.dimensiones(any())).thenReturn(new int[]{100, 100});
        when(compresor.recodificar(any())).thenAnswer(llamada -> {
            pico.accumulateAndGet(dentro.incrementAndGet(), Math::max);
            suelta.await(5, TimeUnit.SECONDS);
            dentro.decrementAndGet();
            return new CompresorDeImagen.Comprimida(new byte[]{1}, "webp", "image/webp", 100, 100);
        });
        when(storage.upload(anyString(), any(), anyString())).thenReturn("https://medios/x.webp");
        List<Thread> hilos = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            hilos.add(Thread.ofVirtual().start(() -> servicio.guardar(List.of(jpegFalso(1000)))));
        }
        Thread.sleep(500);
        assertThat(pico.get()).isEqualTo(2);
        suelta.countDown();
        for (Thread hilo : hilos) {
            hilo.join(10_000);
        }
        assertThat(pico.get()).isEqualTo(2);
    }
}
