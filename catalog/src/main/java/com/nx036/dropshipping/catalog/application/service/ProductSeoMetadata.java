package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.common.application.service.Texts;

import java.util.regex.Pattern;

/**
 * Título y descripción para buscadores, por idioma.
 *
 * <p>Se generan a partir de las traducciones reales del producto, y sólo si faltan o están contaminadas:
 * un metadato escrito a mano por el operador no se pisa.
 *
 * <p>«Contaminado» tiene un significado concreto aquí (DROP-686): los volcados de 1688 cuelan ideogramas
 * en textos que ya están traducidos —una ficha en español que acaba con 露趾—, y eso llega tal cual al
 * resultado de Google. Por eso, para un idioma que no es el chino, un metadato con ideogramas se
 * considera inservible y se regenera limpiándolos.
 */
public final class ProductSeoMetadata {

    /** Longitud a partir de la cual Google recorta el título en el resultado de búsqueda. */

    /** Lo que admite la columna del título. */
    public static final int TITLE_MAX = 200;

    /** Longitud a partir de la cual Google recorta la descripción. */
    public static final int DESCRIPTION_MAX = 155;

    /** Ideogramas CJK. Precompilado: el patrón equivalente con {@code matches()} retrocede sobre todo el texto. */
    private static final Pattern CJK = Pattern.compile("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]");

    /**
     * Ideogramas y puntuación de ancho completo que hay que borrar del texto traducido.
     *
     * <p>Los cuantificadores de los patrones de limpieza son posesivos ({@code *+}): la clase que va
     * detrás nunca es un espacio, así que retroceder no puede salvar una coincidencia y sí hace que un
     * título largo lleno de espacios cueste tiempo cuadrático. Se precompilan porque esto corre por cada
     * traducción de cada producto en las cargas masivas del catálogo.
     */
    private static final Pattern CJK_AND_FULLWIDTH = Pattern
            .compile("[\\u3000-\\u303F\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF\\uFF00-\\uFFEF]");

    /** Dos separadores seguidos: lo que queda cuando se vacía el trozo que había entre ambos. */
    private static final Pattern DUPLICATE_SEPARATOR = Pattern.compile("\\s*+([|·,;])\\s*+([|·,;])");

    /** Separador que queda colgando al final del texto. */
    private static final Pattern TRAILING_SEPARATOR = Pattern.compile("\\s*+([|·])\\s*+$");

    /** Separador que queda colgando al principio del texto. */
    private static final Pattern LEADING_SEPARATOR = Pattern.compile("^\\s*+([|·,;])\\s*+");

    /** Espacios consecutivos, para dejar el texto con separación simple. */
    private static final Pattern BLANKS = Pattern.compile("\\s++");

    private ProductSeoMetadata() {
    }

    private static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    /** ¿El texto lleva ideogramas chinos, japoneses o coreanos? */
    public static boolean hasCjk(String text) {
        return text != null && CJK.matcher(text).find();
    }

    /** Genera lo que falte en cada traducción del producto. */
    public static void generate(ProductEntity p) {
        for (ProductTranslationEntity tr : p.getTranslations()) {
            boolean zh = "zh".equalsIgnoreCase(tr.getLanguage());
            String title = has(tr.getTitle()) ? sanitize(tr.getTitle(), zh) : null;
            if (!has(title)) {
                continue; // sin título traducido no hay nada de lo que derivar el SEO
            }
            if (needsRegenerating(tr.getMetaTitle(), zh)) {
                tr.setMetaTitle(metaTitleOf(title));
            }
            if (needsRegenerating(tr.getMetaDescription(), zh)) {
                tr.setMetaDescription(metaDescriptionOf(tr, title, zh));
            }
        }
    }

    /**
     * Falta, lleva ideogramas en un idioma que no es el chino (texto colado del origen), o en chino es basura
     * del raspado.
     */
    private static boolean needsRegenerating(String current, boolean zh) {
        return !has(current) || (zh ? !ChineseProductSheetText.isUseful(current) : hasCjk(current));
    }

    /**
     * El título, recortado donde Google recorta. Sin «marca» al final: la que trae el producto es el nombre de
     * la fábrica, y publicarla en buscadores era regalar el proveedor.
     */
    private static String metaTitleOf(String title) {
        return title.length() > TITLE_MAX ? title.substring(0, TITLE_MAX) : title;
    }

    /** Descripción corta, o la larga, o el propio título; recortada donde Google recorta. */
    private static String metaDescriptionOf(ProductTranslationEntity tr, String title, boolean zh) {
        String base = zh
                ? Texts.firstNonBlankOr(title,
                        ChineseProductSheetText.choose(tr.getShortDescription(), tr.getDescription(), title))
                : Texts.firstNonBlankOr(title, tr.getShortDescription(), tr.getDescription());
        String metaDescription = sanitize(base, zh);
        if (metaDescription.length() > DESCRIPTION_MAX) {
            metaDescription = metaDescription.substring(0, DESCRIPTION_MAX - 3).trim() + "…";
        }
        return metaDescription;
    }

    /**
     * DROP-686: en idiomas que no son el chino, quita los ideogramas que se cuelan del origen y limpia lo
     * que queda detrás —separadores duplicados o colgando— para que el texto no acabe en " | " suelto.
     */
    public static String sanitize(String text, boolean zh) {
        if (text == null) {
            return "";
        }
        String t = text;
        if (!zh) {
            t = CJK_AND_FULLWIDTH.matcher(t).replaceAll(" ");
            t = DUPLICATE_SEPARATOR.matcher(t).replaceAll(" $1 ");
            t = TRAILING_SEPARATOR.matcher(t).replaceAll("");
            t = LEADING_SEPARATOR.matcher(t).replaceAll("");
        }
        return BLANKS.matcher(t).replaceAll(" ").trim();
    }
}
