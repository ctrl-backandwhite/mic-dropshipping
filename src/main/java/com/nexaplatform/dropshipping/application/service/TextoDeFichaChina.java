package com.nexaplatform.dropshipping.application.service;

import java.util.regex.Pattern;

/**
 * Qué texto puede ir en la ficha china.
 *
 * <p>El raspado de 1688 deja en la descripción, el resumen y la meta del chino cosas que no son chino: el
 * JSON de un widget de la página de origen ({@code {"styleType":"offer-type-1",...}}, a veces escapado con
 * {@code &quot;}), JavaScript suelto o {@code null null null}. Eso no se guarda.
 */
public final class TextoDeFichaChina {

    /** El descriptor del widget de 1688, con comillas o escapadas. Lleva títulos en chino dentro. */
    private static final Pattern WIDGET_DE_1688 = Pattern.compile("(?:\"|&quot;|&#34;)styleType(?:\"|&quot;|&#34;)");

    private TextoDeFichaChina() {
    }

    /** ¿Vale como texto chino de una ficha? Lleva ideogramas y no es el widget de 1688. */
    public static boolean esUtil(String texto) {
        return ProductSeoMetadata.hasCjk(texto) && !WIDGET_DE_1688.matcher(texto).find();
    }

    /**
     * Lo que se guarda en un campo de la ficha china: lo que llega si vale; si no, lo que ya había si vale; y
     * si no, la reserva (el título chino). Nulo cuando nada vale: mejor vacío que el JSON de un widget.
     */
    public static String elegir(String entrante, String guardado, String reserva) {
        if (esUtil(entrante)) {
            return entrante.trim();
        }
        if (esUtil(guardado)) {
            return guardado;
        }
        return esUtil(reserva) ? reserva.trim() : null;
    }
}
