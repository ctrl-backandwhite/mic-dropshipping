package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.EjeDeVariante;

import java.util.Map;
import java.util.TreeMap;

/**
 * La FIRMA de una variante: el conjunto de sus opciones, independiente del orden y del idioma del eje.
 *
 * <p>Existe porque desde el 8-oct-2026 la mayoría de las variantes no traen {@code sku}, y lo único que
 * las identifica de verdad es la combinación de sus opciones (Color=Rojo, Talla=M). Emparejarlas por
 * posición ({@code externalId-1}, {@code -2}…) rompe en cuanto el orden cambia entre un export y el
 * siguiente: los pesos y los estados de una variante se escriben en OTRA, y las que sobran se
 * desactivan. Medido el 19-nov-2026: 60 productos con distinto número de variantes entre preproducción
 * y producción.
 *
 * <p>Las CLAVES se normalizan a su término canónico (el mismo que se guarda en la base) para que
 * «颜色» y «Color» firmen igual; los valores solo se recortan, porque son lo que distingue.
 */
public final class FirmaDeVariante {

    private FirmaDeVariante() {
    }

    /** La firma de un mapa de opciones; vacía ({@code ""}) si no hay ninguna. */
    public static String de(Map<String, String> opciones) {
        if (opciones == null || opciones.isEmpty()) {
            return "";
        }
        // TreeMap: el orden de las claves no puede cambiar la firma.
        Map<String, String> ordenadas = new TreeMap<>();
        for (Map.Entry<String, String> e : opciones.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            String clave = EjeDeVariante.canonicoDe(e.getKey()).orElse(e.getKey().trim());
            ordenadas.put(clave, e.getValue().trim());
        }
        StringBuilder firma = new StringBuilder();
        ordenadas.forEach((k, v) -> firma.append(k).append('=').append(v).append('\u0001'));
        return firma.toString();
    }

    /**
     * Un identificador corto y estable derivado de la firma, para variantes sin {@code sku}.
     *
     * <p>No se usa {@link String#hashCode()} porque su valor está especificado pero es de 32 bits y colisiona
     * con facilidad; aquí van 8 hexadecimales de un hash de 64 bits (FNV-1a), suficiente para las pocas
     * decenas de variantes de un producto, y el llamante además comprueba que no se repita.
     */
    public static String identificadorCorto(String firma) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < firma.length(); i++) {
            hash ^= firma.charAt(i);
            hash *= 0x100000001b3L;
        }
        return String.format("%08x", (int) (hash ^ (hash >>> 32)));
    }
}
