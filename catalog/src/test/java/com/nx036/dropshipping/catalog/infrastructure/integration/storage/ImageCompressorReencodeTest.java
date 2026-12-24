package com.nx036.dropshipping.catalog.infrastructure.integration.storage;

import com.nx036.dropshipping.testsupport.TestPhotos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Las fotos que sube un comprador se RECODIFICAN siempre, aunque sean pequeñas.
 *
 * <p>Qué se rompería en producción: {@code comprimir} deja intacta una foto de menos de 120 kB. Un JPEG de
 * móvil reducido por el navegador pesa justo eso, y con él viajaría el EXIF, que lleva las coordenadas GPS
 * de la casa del comprador, a un bucket de lectura pública.
 */
@DisplayName("Recodificar fotos de comprador · sin EXIF y derechas")
class ImageCompressorReencodeTest {

    private ImageCompressor compressor;

    @BeforeEach
    void setUp() {
        compressor = new ImageCompressor();
        ReflectionTestUtils.setField(compressor, "maxSide", 1600);
        ReflectionTestUtils.setField(compressor, "quality", 0.82f);
        ReflectionTestUtils.setField(compressor, "minimumToTouch", 120_000);
    }

    @Test
    @DisplayName("un JPEG pequeño con EXIF y GPS sale como WebP sin ningún metadato")
    void stripsExifEvenIfSmall() throws Exception {
        byte[] withExif = TestPhotos.jpegWithExifAndGps(200, 100, 1);
        assertThat(TestPhotos.contains(withExif, "Exif")).isTrue();
        assertThat(withExif.length).isLessThan(120_000);

        ImageCompressor.CompressedImage output = compressor.recodificar(withExif);

        assertThat(output.kind()).isEqualTo("webp");
        assertThat(output.contentType()).isEqualTo("image/webp");
        assertThat(output.data()[0]).isEqualTo((byte) 'R');
        assertThat(TestPhotos.contains(output.data(), "EXIF")).isFalse();
        assertThat(TestPhotos.contains(output.data(), "Exif")).isFalse();
        assertThat(TestPhotos.contains(output.data(), "XMP")).isFalse();
    }

    @Test
    @DisplayName("la orientación EXIF se aplica antes de perderla: la foto sale derecha")
    void appliesTheOrientation() throws Exception {
        // 200x100, rojo a la izquierda y azul a la derecha, marcada «girar 90° a la derecha» (6).
        byte[] photo = TestPhotos.jpegWithExifAndGps(200, 100, 6);

        ImageCompressor.CompressedImage output = compressor.recodificar(photo);

        // Girada: 100 de ancho por 200 de alto, y el rojo —que estaba a la izquierda— queda ARRIBA.
        assertThat(output.width()).isEqualTo(100);
        assertThat(output.alto()).isEqualTo(200);
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(output.data()));
        assertThat(read.getWidth()).isEqualTo(100);
        assertThat(read.getHeight()).isEqualTo(200);
        int top = read.getRGB(50, 25);
        int bottom = read.getRGB(50, 175);
        assertThat((top >> 16) & 0xFF).isGreaterThan(180);
        assertThat(top & 0xFF).isLessThan(80);
        assertThat(bottom & 0xFF).isGreaterThan(180);
        assertThat((bottom >> 16) & 0xFF).isLessThan(80);
    }

    @Test
    @DisplayName("una foto mayor de 1600 se reduce y una pequeña NO se agranda")
    void shrinksLargeOnesAndDoesNotEnlargeSmallOnes() throws Exception {
        ImageCompressor.CompressedImage large = compressor.recodificar(TestPhotos.jpeg(2400, 1200));
        assertThat(large.width()).isEqualTo(1600);
        assertThat(large.alto()).isEqualTo(800);

        ImageCompressor.CompressedImage small = compressor.recodificar(TestPhotos.png(120, 80));
        assertThat(small.width()).isEqualTo(120);
        assertThat(small.alto()).isEqualTo(80);
        assertThat(small.kind()).isEqualTo("webp");
    }

    @Test
    @DisplayName("las dimensiones salen de la cabecera y no de bytes que no son imagen")
    void headerDimensions() throws Exception {
        assertThat(compressor.dimensiones(TestPhotos.jpeg(300, 200))).containsExactly(300, 200);
        assertThat(compressor.dimensiones(TestPhotos.text("<svg/>"))).isNull();
    }

    @Test
    @DisplayName("lo que no se puede recodificar se rechaza: nunca se devuelve el original con metadatos")
    void ifItFailsItIsRejected() {
        byte[] broken = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 0, 0};
        assertThatThrownBy(() -> compressor.recodificar(broken)).isInstanceOf(IllegalStateException.class);
    }
}
