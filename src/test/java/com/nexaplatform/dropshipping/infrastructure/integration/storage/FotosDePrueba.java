package com.nexaplatform.dropshipping.infrastructure.integration.storage;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import javax.imageio.ImageIO;

/** Fotos sintéticas para las pruebas de las fotos de reseña: JPEG con EXIF, PNG y ficheros que mienten. */
public final class FotosDePrueba {

    private FotosDePrueba() {
    }

    /** Mitad izquierda roja y mitad derecha azul: con eso se ve si una rotación se aplicó. */
    public static BufferedImage dosColores(int ancho, int alto) {
        BufferedImage img = new BufferedImage(ancho, alto, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, ancho / 2, alto);
        g.setColor(Color.BLUE);
        g.fillRect(ancho / 2, 0, ancho - ancho / 2, alto);
        g.dispose();
        return img;
    }

    public static byte[] jpeg(int ancho, int alto) throws IOException {
        return codifica(dosColores(ancho, alto), "jpg");
    }

    public static byte[] png(int ancho, int alto) throws IOException {
        return codifica(dosColores(ancho, alto), "png");
    }

    private static byte[] codifica(BufferedImage img, String formato) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, formato, out);
        return out.toByteArray();
    }

    /**
     * JPEG con un bloque EXIF de móvil: orientación (6 = hay que girarla 90° a la derecha) y una entrada
     * GPS. Se escribe a mano el APP1 porque ImageIO no escribe EXIF.
     */
    public static byte[] jpegConExifYGps(int ancho, int alto, int orientacion) throws IOException {
        byte[] base = jpeg(ancho, alto);
        ByteBuffer tiff = ByteBuffer.allocate(56).order(ByteOrder.BIG_ENDIAN);
        tiff.put((byte) 'M').put((byte) 'M').putShort((short) 0x002A).putInt(8);
        // IFD0 en el offset 8: orientación y puntero al IFD GPS (offset 38).
        tiff.putShort((short) 2);
        tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) orientacion).putShort((short) 0);
        tiff.putShort((short) 0x8825).putShort((short) 4).putInt(1).putInt(38);
        tiff.putInt(0);
        // IFD GPS: GPSLatitudeRef = "N".
        tiff.putShort((short) 1);
        tiff.putShort((short) 1).putShort((short) 2).putInt(2).put((byte) 'N').put((byte) 0).putShort((short) 0);
        tiff.putInt(0);
        byte[] exifCabecera = "Exif\0\0".getBytes(StandardCharsets.ISO_8859_1);
        int longitud = 2 + exifCabecera.length + tiff.capacity();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(base, 0, 2); // SOI
        out.write(0xFF);
        out.write(0xE1);
        out.write(longitud >> 8);
        out.write(longitud & 0xFF);
        out.write(exifCabecera);
        out.write(tiff.array());
        out.write(base, 2, base.length - 2);
        return out.toByteArray();
    }

    public static byte[] texto(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** ¿Aparece esta cadena ASCII en los bytes? Sirve para buscar «Exif»/«EXIF» en un WebP. */
    public static boolean contiene(byte[] datos, String ascii) {
        byte[] aguja = ascii.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = 0; i + aguja.length <= datos.length; i++) {
            int j = 0;
            while (j < aguja.length && datos[i + j] == aguja[j]) {
                j++;
            }
            if (j == aguja.length) {
                return true;
            }
        }
        return false;
    }
}
