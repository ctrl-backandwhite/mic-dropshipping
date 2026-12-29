package com.nx036.dropshipping.catalog.application.service;

import com.github.slugify.Slugify;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * La dirección pública de un producto: su título y un sufijo al azar.
 *
 * <p>El sufijo era el identificador de la oferta de origen, así que {@code /catalog/product-857520402373}
 * llevaba directo a {@code detail.1688.com/offer/857520402373}: cualquiera compraba al coste (10-dic-2026).
 * Al azar y no un resumen del identificador: con doce cifras, un resumen corto se deshace probando.
 */
public final class ProductSlug {

    /** Lo que sale de un título en chino, hasta que llega el título traducido. */
    private static final String NO_TITLE = "product";
    private static final Pattern PROVISIONAL = Pattern.compile("product-[0-9a-f]{8}");
    /** De un título chino solo quedarían las cifras y letras sueltas («2026», «V», «temu»): no dicen qué es. */
    private static final Pattern CHINESE = Pattern.compile("\\p{IsHan}");
    private static final int MAX_TITLE_LENGTH = 100;
    private static final Slugify SLUG = Slugify.builder().build();

    private ProductSlug() {
    }

    public static String de(String title) {
        String base = title == null || CHINESE.matcher(title).find() ? "" : SLUG.slugify(title);
        if (base.length() > MAX_TITLE_LENGTH) {
            base = base.substring(0, MAX_TITLE_LENGTH);
        }
        base = base.replaceAll("^[-_]+|[-_]+$", "");
        if (base.isBlank()) {
            base = NO_TITLE;
        }
        return base + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** ¿Nació sin título legible? Entonces se puede rehacer; a uno ya bueno no se le cambia la dirección. */
    public static boolean esProvisional(String slug) {
        return slug == null || slug.isBlank() || slug.startsWith("-") || PROVISIONAL.matcher(slug).matches();
    }
}
