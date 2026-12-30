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
        if (!tooTall()) {
            return longestMm;
        }
        return grown(longestMm, widthMm(), MAX_LENGTH_MM);
    }

    int widthMm() {
        return tooTall() ? grown(widestMm, longestMm, MAX_WIDTH_MM) : widestMm;
    }

    int heightMm() {
        return volumeMm3 == 0 ? 0 : heightOver(lengthMm(), widthMm());
    }

    /** El peso volumétrico en gramos con ese divisor (mm³ por gramo); 0 si no se aplica. */
    long volumetricGrams(int divisor) {
        return divisor <= 0 ? 0 : Math.ceilDiv((long) lengthMm() * widthMm() * heightMm(), divisor);
    }

    /** Sobre la base del artículo mayor quedaría más alto de lo admitido: hay que ensanchar la base. */
    private boolean tooTall() {
        return volumeMm3 > 0 && tallestMm <= MAX_HEIGHT_MM && heightOver(longestMm, widestMm) > MAX_HEIGHT_MM;
    }

    /**
     * Ese lado, crecido SOLO lo que hace falta para no pasar de la altura máxima. Crecer más de la cuenta inventa aire:
     * cinco relojes de 60 g sobre la base máxima contaban como 2.400 g.
     */
    private int grown(int side, int otherSide, int maxSide) {
        long needed = Math.ceilDiv(volumeMm3, (long) otherSide * MAX_HEIGHT_MM);
        return (int) Math.max(side, Math.min(maxSide, needed));
    }

    private int heightOver(int length, int width) {
        long byVolume = Math.ceilDiv(volumeMm3, (long) length * width);
        return (int) Math.min(Integer.MAX_VALUE, Math.max(tallestMm, byVolume));
    }
}
