package com.nx036.dropshipping.catalog.application.service;

import org.springframework.web.util.HtmlUtils;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Quita del texto del proveedor lo que es ARTEFACTO DE TRANSPORTE, no contenido.
 *
 * <p><b>Por qué existe (8-oct-2026).</b> El SKU de las variantes de 1688 llegaba con el separador de
 * opciones escapado en HTML: se guardaba literalmente {@code 红色&gt;S} y el navegador lo pintaba tal
 * cual, «&amp;gt;», en la cesta y en el pago. Medido: 265 variantes en preproducción y 15 en
 * producción. No es un problema de idioma —eso lo arregla el barrido— sino de que la cadena viene
 * escapada para HTML y se guarda sin desescapar; al pintarla en una plantilla que ya escapa, el
 * ampersand se escapa por segunda vez y el signo nunca aparece.
 *
 * <p>Hermana de {@link TranslatedText}, que normaliza lo que SALE del traductor. Aquí se limpia lo
 * que ENTRA del proveedor, y se hace en la frontera: una vez guardado mal, ya hay que barrer la base.
 *
 * <p>Solo se deshace el escapado. Ni se traduce, ni se recorta contenido, ni se arregla la
 * puntuación: eso lo hacen otros y con otro criterio.
 */
public final class SupplierText {

    /**
     * Espacios que no son el espacio, y que Java no recorta.
     *
     * <p>{@code &nbsp;} se deshace en U+00A0, y ni {@code trim()} ni {@code strip()} lo quitan:
     * {@code Character.isWhitespace} devuelve FALSO para el espacio duro. Un SKU que solo traía
     * {@code &nbsp;} volvía como una cadena de un carácter en vez de como ausencia, y se pintaba un
     * rótulo «SKU» con un hueco al lado. Lo mismo con el espacio de ancho cero, que el raspado de
     * páginas cuela a menudo y no se ve ni mirándolo.
     */
    private static final Pattern ODD_SPACES = Pattern.compile("[\\u00A0\\u200B\\uFEFF]");

    private SupplierText() {
    }

    /**
     * El texto sin entidades HTML, recortado, y {@code null} si no queda nada.
     *
     * <p>Devolver {@code null} y no la cadena vacía es deliberado: un SKU en blanco es un SKU que no
     * hay, y quien lo pinta ya sabe tratar la ausencia —enseña el del producto—. Una cadena vacía se
     * cuela como si fuera un valor y deja un rótulo «SKU » sin nada detrás.
     */
    public static String clean(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = ODD_SPACES.matcher(HtmlUtils.htmlUnescape(text)).replaceAll(" ").strip();
        return cleaned.isEmpty() ? null : cleaned;
    }

    /**
     * La referencia de una variante, o {@code null} si lo que llegó no es una referencia.
     *
     * <p>1688 no manda SKU: manda la cadena de opciones —«红色&gt;S»— en el hueco del SKU. Medido el
     * 8-oct-2026 sobre lo ya guardado: de los 562 trozos de PRE y PRO, los 562 eran un valor de
     * opción de su propia variante. Ni uno era una referencia.
     *
     * <p>Y ese duplicado hace daño, no es solo ruido: el SKU es UNA columna y el escaparate habla
     * ocho idiomas, así que cualquier idioma que se grabe lo leen mal siete de cada ocho. La
     * etiqueta de la línea dice lo mismo y se traduce al vuelo. Así que cuando el «SKU» no es más
     * que las opciones, no se guarda.
     *
     * <p>Lo que SÍ trae referencia propia se queda, solo desescapado: ahí hay un dato que no está
     * en ningún otro sitio.
     */
    public static String variantReference(String sku, Map<String, String> opciones) {
        String cleaned = clean(sku);
        if (cleaned == null || opciones == null || opciones.isEmpty()) {
            return cleaned;
        }
        Set<String> values = opciones.values().stream().map(SupplierText::clean).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        boolean allAreOptions = Arrays.stream(cleaned.split(">")).map(String::strip).filter(t -> !t.isEmpty())
                .allMatch(values::contains);
        return allAreOptions ? null : cleaned;
    }
}
