package com.nx036.dropshipping.catalog.application.service;

import java.util.regex.Pattern;

/**
 * Qué texto puede ir en la ficha china.
 *
 * <p>El raspado de 1688 deja en la descripción, el resumen y la meta del chino cosas que no son chino: el
 * JSON de un widget de la página de origen ({@code {"styleType":"offer-type-1",...}}, a veces escapado con
 * {@code &quot;}), JavaScript suelto o {@code null null null}. Eso no se guarda.
 */
public final class ChineseProductSheetText {

    /** El descriptor del widget de 1688, con comillas o escapadas. Lleva títulos en chino dentro. */
    private static final Pattern WIDGET_FROM_1688 = Pattern.compile("(?:\"|&quot;|&#34;)styleType(?:\"|&quot;|&#34;)");

    private ChineseProductSheetText() {
    }

    /** ¿Vale como texto chino de una ficha? Lleva ideogramas y no es el widget de 1688. */
    public static boolean isUseful(String text) {
        return ProductSeoMetadata.hasCjk(text) && !WIDGET_FROM_1688.matcher(text).find();
    }

    /**
     * Lo que se guarda en un campo de la ficha china: lo que llega si vale; si no, lo que ya había si vale; y
     * si no, la reserva (el título chino). Nulo cuando nada vale: mejor vacío que el JSON de un widget.
     */
    public static String choose(String incoming, String stored, String reservation) {
        if (isUseful(incoming)) {
            return incoming.trim();
        }
        if (isUseful(stored)) {
            return stored;
        }
        return isUseful(reservation) ? reservation.trim() : null;
    }
}
