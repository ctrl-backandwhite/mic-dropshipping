package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Los identificadores de producto (PID) que la aduana de la UE exige desde el 1-nov-2026 en los envíos B2C
 * de hasta 150 EUR: {@code mpid}, {@code nspid} y {@code spid} de YunExpress.
 *
 * <ul>
 *   <li><b>M-PID</b> (el del comerciante): {@code NX036-<externalId del producto>[-<externalId de la
 *       variante>]}. Es único y se puede buscar en la tienda, porque el slug termina en el externalId.</li>
 *   <li><b>NS-PID</b> (el del proveedor): {@code 1688-<offer id>[-<supplierSkuId>]}; si el producto no viene
 *       de 1688 se usa su origen en mayúsculas.</li>
 *   <li><b>S-PID</b> (el del fabricante): el {@code barcode} de la variante, solo si es un GTIN válido
 *       (8, 12, 13 o 14 cifras con dígito de control módulo 10). Un código inventado es peor que ninguno.</li>
 * </ul>
 *
 * <p>Cada valor sale en ASCII {@code [A-Za-z0-9._-]}, con 70 caracteres como máximo, y sin valores de
 * relleno (un solo carácter, N/A, solo ceros, el mismo carácter repetido): el transportista los rechaza y
 * la aduana trata un identificador de relleno como si faltara. Una pieza de relleno se descarta; si lo que
 * se descarta es el identificador base, el PID entero queda vacío ({@code null}).
 *
 * <p>Es una clase pura, sin Spring ni repositorios.
 */
public final class IdentificadoresDeProducto {

    /** Longitud máxima de cada valor, según la especificación de YunExpress. */
    public static final int MAX_VALOR = 70;

    /** Longitud máxima de un campo entero (varios valores separados por coma). */
    public static final int MAX_CAMPO = 2350;

    private static final String PREFIJO_TIENDA = "NX036";
    private static final String ORIGEN_POR_DEFECTO = "1688";
    private static final Set<String> MARCADORES = Set.of("NA", "N-A", "N.A", "NULL", "NONE", "NIL", "UNKNOWN",
            "UNDEFINED", "TBD", "TEST");

    /** Los tres identificadores; un valor ausente es {@code null}, nunca cadena vacía. */
    public record Ids(String mpid, String nspid, String spid) {
    }

    private IdentificadoresDeProducto() {
    }

    /** Calcula los tres PID de un artículo comprado (la variante puede ser nula). */
    public static Ids de(ProductEntity product, ProductVariantEntity variante) {
        if (product == null) {
            return new Ids(null, null, null);
        }
        String externalId = limpiaPieza(product.getExternalId());
        String mpid = null;
        String nspid = null;
        if (externalId != null) {
            mpid = compone(PREFIJO_TIENDA, externalId, variante == null ? null : variante.getExternalId());
            nspid = compone(origenDe(product.getSource()), externalId,
                    variante == null ? null : variante.getSupplierSkuId());
        }
        return new Ids(mpid, nspid, variante == null ? null : gtinValido(variante.getBarcode()));
    }

    /**
     * El barcode saneado si es un GTIN válido; {@code null} si no lo es.
     *
     * <p>Se acepta GTIN-8, UPC-A (12), EAN-13 y GTIN-14 con el dígito de control módulo 10 correcto.
     */
    public static String gtinValido(String barcode) {
        if (barcode == null) {
            return null;
        }
        String codigo = barcode.trim();
        int n = codigo.length();
        if ((n != 8 && n != 12 && n != 13 && n != 14) || !codigo.chars().allMatch(c -> c >= '0' && c <= '9')
                || esRelleno(codigo)) {
            return null;
        }
        int suma = 0;
        // De derecha a izquierda, sin contar el dígito de control: pesos 3, 1, 3, 1…
        for (int i = n - 2, peso = 3; i >= 0; i--, peso = 4 - peso) {
            suma += (codigo.charAt(i) - '0') * peso;
        }
        int control = (10 - suma % 10) % 10;
        return control == codigo.charAt(n - 1) - '0' ? codigo : null;
    }

    /**
     * Une valores distintos, en orden y sin repetir, con coma ASCII; {@code null} si no queda ninguno.
     */
    public static String une(List<String> valores) {
        List<String> distintos = valores.stream().filter(v -> v != null && !v.isBlank()).distinct().toList();
        return distintos.isEmpty() ? null : String.join(",", distintos);
    }

    /** Longitud que ocuparía el campo con este valor añadido a los que ya hay (comas incluidas). */
    public static int longitudUnida(List<String> valores) {
        String unidos = une(valores);
        return unidos == null ? 0 : unidos.length();
    }

    private static String origenDe(String source) {
        if (source == null || source.isBlank() || ORIGEN_POR_DEFECTO.equals(source.trim())) {
            return ORIGEN_POR_DEFECTO;
        }
        String limpio = saneaAscii(source).toUpperCase(Locale.ROOT);
        return limpio.isEmpty() ? ORIGEN_POR_DEFECTO : limpio;
    }

    /** {@code <prefijo>-<base>[-<extra>]}, recortado a 70; la pieza extra de relleno se omite. */
    private static String compone(String prefijo, String base, String extra) {
        String extraLimpio = limpiaPieza(extra);
        String valor = prefijo + "-" + base + (extraLimpio == null ? "" : "-" + extraLimpio);
        return valor.length() > MAX_VALOR ? valor.substring(0, MAX_VALOR) : valor;
    }

    /** Pieza ya saneada, o {@code null} si queda vacía o es un valor de relleno. */
    private static String limpiaPieza(String valor) {
        if (valor == null) {
            return null;
        }
        String limpio = saneaAscii(valor);
        return limpio.isEmpty() || esRelleno(limpio) ? null : limpio;
    }

    /** Quita acentos y descarta todo lo que no sea {@code [A-Za-z0-9._-]}. */
    private static String saneaAscii(String valor) {
        String sinAcentos = Normalizer.normalize(valor.trim(), Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(sinAcentos.length());
        for (int i = 0; i < sinAcentos.length(); i++) {
            char c = sinAcentos.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_'
                    || c == '-') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Un solo carácter, un marcador tipo N/A, solo ceros o el mismo carácter repetido. */
    private static boolean esRelleno(String valor) {
        if (valor.length() <= 1) {
            return true;
        }
        if (MARCADORES.contains(valor.toUpperCase(Locale.ROOT))) {
            return true;
        }
        if (valor.chars().allMatch(c -> c == '0' || c == '.' || c == '-' || c == '_')) {
            return true;
        }
        char primero = valor.charAt(0);
        return valor.chars().allMatch(c -> c == primero);
    }
}
