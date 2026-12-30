package com.nx036.dropshipping.shipping.application.service;

/**
 * Las medidas del paquete que forman varios artículos reempaquetados juntos. Es la ÚNICA cuenta: con ella se reparte el
 * pedido, se cotiza cada paquete y se le declara al transportista.
 *
 * <p>El almacén quita las cajas y mete los artículos en una bolsa, unos al lado de otros. El volumen del paquete es por
 * eso la SUMA de los volúmenes. Hasta el 30-dic-2026 se apilaban todos sobre la base del mayor: unas zapatillas y dos
 * relojes (932 g) contaban como 2.112 g, y el pedido salía en dos paquetes.
 *
 * <p>Con artículos iguales el resultado es el de apilarlos. Los que no tienen las tres medidas no cuentan.
 */
final class ParcelBox {

    /** La caja máxima publicada por las líneas de ropa y de carga general (carrier_channel_limit). */
    static final int MAX_LENGTH_MM = 600;
    static final int MAX_WIDTH_MM = 400;
    static final int MAX_HEIGHT_MM = 350;

    private int longestMm;
    private int widestMm;
    private int tallestMm;
    private long volumeMm3;

    void add(int length, int width, int height, long quantity) {
        if (length <= 0 || width <= 0 || height <= 0 || quantity <= 0) {
            return;
        }
        longestMm = Math.max(longestMm, length);
        widestMm = Math.max(widestMm, width);
        tallestMm = Math.max(tallestMm, height);
        volumeMm3 = Math.addExact(volumeMm3, Math.multiplyExact((long) length * width * height, quantity));
    }

    void add(ParcelSplitter.Unit unit) {
        add(unit.lengthMm(), unit.widthMm(), unit.heightMm(), 1);
    }

    int lengthMm() {
        return sides().length;
    }

    int widthMm() {
        return sides().width;
    }

    int heightMm() {
        return sides().height;
    }

    /** El peso volumétrico en gramos con ese divisor (mm³ por gramo); 0 si no se aplica. */
    long volumetricGrams(int divisor) {
        return divisor <= 0 ? 0 : Math.ceilDiv(sides().volumeMm3(), divisor);
    }

    /**
     * Las medidas cuyo volumen es la suma de los artículos. Se parte de la base del mayor y se corrige lo que inventa aire:
     * si queda más alto de lo admitido, la base crece lo justo; si el alto lo manda un artículo suelto (una prenda plana y
     * la caja de un reloj), el lado largo encoge, porque la prenda se dobla.
     */
    private Sides sides() {
        if (volumeMm3 == 0) {
            return new Sides(longestMm, widestMm, 0);
        }
        int length = longestMm;
        int width = widestMm;
        if (tallestMm <= MAX_HEIGHT_MM && heightOver(length, width) > MAX_HEIGHT_MM) {
            width = grown(width, length, MAX_WIDTH_MM);
            length = grown(length, width, MAX_LENGTH_MM);
        }
        int height = heightOver(length, width);
        if ((long) length * width * (height - 1L) >= volumeMm3) {
            int shortSide = Math.min(length, width);
            int longSide = (int) Math.ceilDiv(volumeMm3, (long) shortSide * height);
            length = Math.max(shortSide, longSide);
            width = Math.min(shortSide, longSide);
        }
        return new Sides(length, width, height);
    }

    /** Ese lado, crecido SOLO lo que hace falta para no pasar de la altura máxima. */
    private int grown(int side, int otherSide, int maxSide) {
        long needed = Math.ceilDiv(volumeMm3, (long) otherSide * MAX_HEIGHT_MM);
        return (int) Math.max(side, Math.min(maxSide, needed));
    }

    private int heightOver(int length, int width) {
        long byVolume = Math.ceilDiv(volumeMm3, (long) length * width);
        return (int) Math.min(Integer.MAX_VALUE, Math.max(tallestMm, byVolume));
    }

    private record Sides(int length, int width, int height) {

        long volumeMm3() {
            return (long) length * width * height;
        }
    }
}
