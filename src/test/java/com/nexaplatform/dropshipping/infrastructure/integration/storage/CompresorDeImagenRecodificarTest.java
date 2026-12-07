package com.nexaplatform.dropshipping.infrastructure.integration.storage;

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
class CompresorDeImagenRecodificarTest {

    private CompresorDeImagen compresor;

    @BeforeEach
    void montar() {
        compresor = new CompresorDeImagen();
        ReflectionTestUtils.setField(compresor, "ladoMaximo", 1600);
        ReflectionTestUtils.setField(compresor, "calidad", 0.82f);
        ReflectionTestUtils.setField(compresor, "minimoParaTocar", 120_000);
    }

    @Test
    @DisplayName("un JPEG pequeño con EXIF y GPS sale como WebP sin ningún metadato")
    void quitaElExifAunqueSeaPequena() throws Exception {
        byte[] conExif = FotosDePrueba.jpegConExifYGps(200, 100, 1);
        assertThat(FotosDePrueba.contiene(conExif, "Exif")).isTrue();
        assertThat(conExif.length).isLessThan(120_000);

        CompresorDeImagen.Comprimida salida = compresor.recodificar(conExif);

        assertThat(salida.tipo()).isEqualTo("webp");
        assertThat(salida.contentType()).isEqualTo("image/webp");
        assertThat(salida.datos()[0]).isEqualTo((byte) 'R');
        assertThat(FotosDePrueba.contiene(salida.datos(), "EXIF")).isFalse();
        assertThat(FotosDePrueba.contiene(salida.datos(), "Exif")).isFalse();
        assertThat(FotosDePrueba.contiene(salida.datos(), "XMP")).isFalse();
    }

    @Test
    @DisplayName("la orientación EXIF se aplica antes de perderla: la foto sale derecha")
    void aplicaLaOrientacion() throws Exception {
        // 200x100, rojo a la izquierda y azul a la derecha, marcada «girar 90° a la derecha» (6).
        byte[] foto = FotosDePrueba.jpegConExifYGps(200, 100, 6);

        CompresorDeImagen.Comprimida salida = compresor.recodificar(foto);

        // Girada: 100 de ancho por 200 de alto, y el rojo —que estaba a la izquierda— queda ARRIBA.
        assertThat(salida.ancho()).isEqualTo(100);
        assertThat(salida.alto()).isEqualTo(200);
        BufferedImage leida = ImageIO.read(new ByteArrayInputStream(salida.datos()));
        assertThat(leida.getWidth()).isEqualTo(100);
        assertThat(leida.getHeight()).isEqualTo(200);
        int arriba = leida.getRGB(50, 25);
        int abajo = leida.getRGB(50, 175);
        assertThat((arriba >> 16) & 0xFF).isGreaterThan(180);
        assertThat(arriba & 0xFF).isLessThan(80);
        assertThat(abajo & 0xFF).isGreaterThan(180);
        assertThat((abajo >> 16) & 0xFF).isLessThan(80);
    }

    @Test
    @DisplayName("una foto mayor de 1600 se reduce y una pequeña NO se agranda")
    void reduceLasGrandesYNoAgrandaLasPequenas() throws Exception {
        CompresorDeImagen.Comprimida grande = compresor.recodificar(FotosDePrueba.jpeg(2400, 1200));
        assertThat(grande.ancho()).isEqualTo(1600);
        assertThat(grande.alto()).isEqualTo(800);

        CompresorDeImagen.Comprimida pequena = compresor.recodificar(FotosDePrueba.png(120, 80));
        assertThat(pequena.ancho()).isEqualTo(120);
        assertThat(pequena.alto()).isEqualTo(80);
        assertThat(pequena.tipo()).isEqualTo("webp");
    }

    @Test
    @DisplayName("las dimensiones salen de la cabecera y no de bytes que no son imagen")
    void dimensionesDeLaCabecera() throws Exception {
        assertThat(compresor.dimensiones(FotosDePrueba.jpeg(300, 200))).containsExactly(300, 200);
        assertThat(compresor.dimensiones(FotosDePrueba.texto("<svg/>"))).isNull();
    }

    @Test
    @DisplayName("lo que no se puede recodificar se rechaza: nunca se devuelve el original con metadatos")
    void siFallaSeRechaza() {
        byte[] roto = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 0, 0};
        assertThatThrownBy(() -> compresor.recodificar(roto)).isInstanceOf(IllegalStateException.class);
    }
}
