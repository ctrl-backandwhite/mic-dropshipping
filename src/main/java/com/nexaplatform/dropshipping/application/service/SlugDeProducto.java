package com.nexaplatform.dropshipping.application.service;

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
public final class SlugDeProducto {

    /** Lo que sale de un título sin letras latinas, hasta que llega el título traducido. */
    private static final String SIN_TITULO = "product";
    private static final Pattern PROVISIONAL = Pattern.compile("product-[0-9a-f]{8}");
    private static final int MAXIMO_DEL_TITULO = 100;
    private static final Slugify SLUG = Slugify.builder().build();

    private SlugDeProducto() {
    }

    public static String de(String titulo) {
        String base = titulo == null ? "" : SLUG.slugify(titulo);
        if (base.length() > MAXIMO_DEL_TITULO) {
            base = base.substring(0, MAXIMO_DEL_TITULO);
        }
        base = base.replaceAll("^[-_]+|[-_]+$", "");
        if (base.isBlank()) {
            base = SIN_TITULO;
        }
        return base + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** ¿Nació sin título legible? Entonces se puede rehacer; a uno ya bueno no se le cambia la dirección. */
    public static boolean esProvisional(String slug) {
        return slug == null || slug.isBlank() || slug.startsWith("-") || PROVISIONAL.matcher(slug).matches();
    }
}
