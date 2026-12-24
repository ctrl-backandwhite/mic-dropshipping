package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;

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
public final class ProductIdentifiers {

    /** Longitud máxima de cada valor, según la especificación de YunExpress. */
    public static final int MAX_VALOR = 70;

    /** Longitud máxima de un campo entero (varios valores separados por coma). */
    public static final int MAX_CAMPO = 2350;

    private static final String SHOP_PREFIX = "NX036";
    private static final String DEFAULT_ORIGIN = "1688";
    private static final Set<String> MARCADORES = Set.of("NA", "N-A", "N.A", "NULL", "NONE", "NIL", "UNKNOWN",
            "UNDEFINED", "TBD", "TEST");

    /** Los tres identificadores; un valor ausente es {@code null}, nunca cadena vacía. */
    public record Ids(String mpid, String nspid, String spid) {
    }

    private ProductIdentifiers() {
    }

    /** Calcula los tres PID de un artículo comprado (la variante puede ser nula). */
    public static Ids de(ProductEntity product, ProductVariantEntity variant) {
        if (product == null) {
            return new Ids(null, null, null);
        }
        String externalId = cleanPiece(product.getExternalId());
        String mpid = null;
        String nspid = null;
        if (externalId != null) {
            mpid = compose(SHOP_PREFIX, externalId, variant == null ? null : variant.getExternalId());
            nspid = compose(originOf(product.getSource()), externalId,
                    variant == null ? null : variant.getSupplierSkuId());
        }
        return new Ids(mpid, nspid, variant == null ? null : isValidGtin(variant.getBarcode()));
    }

    /**
     * El barcode saneado si es un GTIN válido; {@code null} si no lo es.
     *
     * <p>Se acepta GTIN-8, UPC-A (12), EAN-13 y GTIN-14 con el dígito de control módulo 10 correcto.
     */
    public static String isValidGtin(String barcode) {
        if (barcode == null) {
            return null;
        }
        String codeText = barcode.trim();
        int n = codeText.length();
        if ((n != 8 && n != 12 && n != 13 && n != 14) || !codeText.chars().allMatch(c -> c >= '0' && c <= '9')
                || isPlaceholder(codeText)) {
            return null;
        }
        int sum = 0;
        // De derecha a izquierda, sin contar el dígito de control: pesos 3, 1, 3, 1…
        for (int i = n - 2, measuredWeight = 3; i >= 0; i--, measuredWeight = 4 - measuredWeight) {
            sum += (codeText.charAt(i) - '0') * measuredWeight;
        }
        int control = (10 - sum % 10) % 10;
        return control == codeText.charAt(n - 1) - '0' ? codeText : null;
    }

    /**
     * Une valores distintos, en orden y sin repetir, con coma ASCII; {@code null} si no queda ninguno.
     */
    public static String une(List<String> values) {
        List<String> distinctOnes = values.stream().filter(v -> v != null && !v.isBlank()).distinct().toList();
        return distinctOnes.isEmpty() ? null : String.join(",", distinctOnes);
    }

    /** Longitud que ocuparía el campo con este valor añadido a los que ya hay (comas incluidas). */
    public static int joinedLength(List<String> values) {
        String joined = une(values);
        return joined == null ? 0 : joined.length();
    }

    private static String originOf(String source) {
        if (source == null || source.isBlank() || DEFAULT_ORIGIN.equals(source.trim())) {
            return DEFAULT_ORIGIN;
        }
        String cleaned = sanitizeAscii(source).toUpperCase(Locale.ROOT);
        return cleaned.isEmpty() ? DEFAULT_ORIGIN : cleaned;
    }

    /** {@code <prefijo>-<base>[-<extra>]}, recortado a 70; la pieza extra de relleno se omite. */
    private static String compose(String prefix, String base, String extra) {
        String cleanExtra = cleanPiece(extra);
        String valor = prefix + "-" + base + (cleanExtra == null ? "" : "-" + cleanExtra);
        return valor.length() > MAX_VALOR ? valor.substring(0, MAX_VALOR) : valor;
    }

    /** Pieza ya saneada, o {@code null} si queda vacía o es un valor de relleno. */
    private static String cleanPiece(String valor) {
        if (valor == null) {
            return null;
        }
        String cleaned = sanitizeAscii(valor);
        return cleaned.isEmpty() || isPlaceholder(cleaned) ? null : cleaned;
    }

    /** Quita acentos y descarta todo lo que no sea {@code [A-Za-z0-9._-]}. */
    private static String sanitizeAscii(String valor) {
        String withoutAccents = Normalizer.normalize(valor.trim(), Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(withoutAccents.length());
        for (int i = 0; i < withoutAccents.length(); i++) {
            char c = withoutAccents.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_'
                    || c == '-') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Un solo carácter, un marcador tipo N/A, solo ceros o el mismo carácter repetido. */
    private static boolean isPlaceholder(String valor) {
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
