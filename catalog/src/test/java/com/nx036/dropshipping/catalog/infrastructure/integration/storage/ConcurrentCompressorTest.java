package com.nx036.dropshipping.catalog.infrastructure.integration.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El codificador WebP nativo, a prueba de varios hilos.
 *
 * <p>Por qué existe esta prueba: el 5-sep-2026 las DOS réplicas de PRE se cayeron a la vez. No fue una
 * excepción ni un error de negocio — fue la JVM entera muriendo por SIGSEGV dentro de la biblioteca
 * nativa mientras cuatro hilos comprimían imágenes en paralelo:
 *
 * <pre>
 *   SIGSEGV (0xb) ... Problematic frame:
 *   C  [libwebp-imageio.so+0x4a15]  encode+0x55
 * </pre>
 *
 * <p>Un fallo de segmento en código nativo no se puede capturar: no hay excepción, el proceso
 * desaparece y con él todas las peticiones que estuviera atendiendo. Producción, que corría con un solo
 * hilo, no reinició ni una vez — y esa fue la pista.
 *
 * <p>Lo que se fija aquí es que la llamada nativa siga serializada. Si alguien quita el cerrojo para
 * «ganar velocidad», estas pruebas se ponen rojas antes de que lo descubra un entorno cayéndose.
 */
@DisplayName("Compresión · el codificador nativo, uno cada vez")
class ConcurrentCompressorTest {

    private ImageCompressor compressor;

    @BeforeEach
    void setUp() throws Exception {
        compressor = new ImageCompressor();
        set("maxSide", 1600);
        set("quality", 0.82f);
    }

    @Test
    @DisplayName("el cerrojo del codificador nativo sigue ahí")
    void the_lock_is_still_there() throws Exception {
        Field f = ImageCompressor.class.getDeclaredField("NATIVE_LOCK");
        assertThat(Modifier.isStatic(f.getModifiers()))
                .as("el cerrojo tiene que ser estático: si fuera por instancia, dos compresores "
                        + "distintos podrían entrar a la vez en la biblioteca nativa")
                .isTrue();
        assertThat(f.getType()).isEqualTo(ReentrantLock.class);
    }

    @Test
    @DisplayName("ocho hilos comprimiendo a la vez no rompen nada y todos devuelven imagen válida")
    void eight_threads_at_once() throws Exception {
        int threads = 8;
        byte[] original = jpegOf(900, 700);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<byte[]>> tasks = new ArrayList<>();
            for (int i = 0; i < threads * 3; i++) {
                tasks.add(() -> compressor.compress(original, "jpg").data());
            }
            List<Future<byte[]>> results = pool.invokeAll(tasks);
            for (Future<byte[]> r : results) {
                byte[] output = r.get();
                assertThat(output).isNotEmpty();
                // Que se pueda volver a leer prueba que la codificación no se pisó con otra.
                assertThat(ImageIO.read(new java.io.ByteArrayInputStream(output)))
                        .as("cada resultado tiene que ser una imagen entera, no un trozo de otra").isNotNull();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static byte[] jpegOf(int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int v = (x * 255 / width + y * 255 / height) / 2;
                pixels[y * width + x] = (v << 16) | (v << 8) | (255 - v);
            }
        }
        img.setRGB(0, 0, width, height, pixels, 0, width);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private void set(String field, Object value) throws Exception {
        Field f = ImageCompressor.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(compressor, value);
    }
}
