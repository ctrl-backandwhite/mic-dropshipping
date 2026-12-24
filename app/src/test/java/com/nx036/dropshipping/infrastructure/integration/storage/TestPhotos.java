package com.nx036.dropshipping.infrastructure.integration.storage;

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
public final class TestPhotos {

    private TestPhotos() {
    }

    /** Mitad izquierda roja y mitad derecha azul: con eso se ve si una rotación se aplicó. */
    public static BufferedImage twoColors(int width, int alto) {
        BufferedImage img = new BufferedImage(width, alto, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, width / 2, alto);
        g.setColor(Color.BLUE);
        g.fillRect(width / 2, 0, width - width / 2, alto);
        g.dispose();
        return img;
    }

    public static byte[] jpeg(int width, int alto) throws IOException {
        return encode(twoColors(width, alto), "jpg");
    }

    public static byte[] png(int width, int alto) throws IOException {
        return encode(twoColors(width, alto), "png");
    }

    private static byte[] encode(BufferedImage img, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    /**
     * JPEG con un bloque EXIF de móvil: orientación (6 = hay que girarla 90° a la derecha) y una entrada
     * GPS. Se escribe a mano el APP1 porque ImageIO no escribe EXIF.
     */
    public static byte[] jpegWithExifAndGps(int width, int alto, int orientation) throws IOException {
        byte[] base = jpeg(width, alto);
        ByteBuffer tiff = ByteBuffer.allocate(56).order(ByteOrder.BIG_ENDIAN);
        tiff.put((byte) 'M').put((byte) 'M').putShort((short) 0x002A).putInt(8);
        // IFD0 en el offset 8: orientación y puntero al IFD GPS (offset 38).
        tiff.putShort((short) 2);
        tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0);
        tiff.putShort((short) 0x8825).putShort((short) 4).putInt(1).putInt(38);
        tiff.putInt(0);
        // IFD GPS: GPSLatitudeRef = "N".
        tiff.putShort((short) 1);
        tiff.putShort((short) 1).putShort((short) 2).putInt(2).put((byte) 'N').put((byte) 0).putShort((short) 0);
        tiff.putInt(0);
        byte[] exifHeader = "Exif\0\0".getBytes(StandardCharsets.ISO_8859_1);
        int length = 2 + exifHeader.length + tiff.capacity();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(base, 0, 2); // SOI
        out.write(0xFF);
        out.write(0xE1);
        out.write(length >> 8);
        out.write(length & 0xFF);
        out.write(exifHeader);
        out.write(tiff.array());
        out.write(base, 2, base.length - 2);
        return out.toByteArray();
    }

    public static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** ¿Aparece esta cadena ASCII en los bytes? Sirve para buscar «Exif»/«EXIF» en un WebP. */
    public static boolean contains(byte[] data, String ascii) {
        byte[] needle = ascii.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = 0; i + needle.length <= data.length; i++) {
            int j = 0;
            while (j < needle.length && data[i + j] == needle[j]) {
                j++;
            }
            if (j == needle.length) {
                return true;
            }
        }
        return false;
    }
}
