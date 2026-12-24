package com.nx036.dropshipping.common.domain.enums;

import java.util.Locale;
import java.util.Set;

/**
 * Los 8 idiomas de la plataforma y cómo se reduce lo que llega (columna {@code users.language}, cabecera
 * {@code X-Lang}, un locale con región) al código de dos letras con el que se elige el texto.
 *
 * <p>Por qué existe: cada enum de etiquetas hacía {@code switch (lang)} sobre el valor crudo, así que
 * «PT-br», «zh_CN» o «EN» caían en español y el comprador recibía el correo en otro idioma.
 */
public final class Languages {

    /** El de la plataforma cuando no consta otro. */
    public static final String DEFAULT = "es";

    public static final Set<String> SOPORTADOS = Set.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");

    private Languages() {
    }

    /** Código de dos letras en minúsculas; el español si no hay valor o no es uno de los ocho. */
    public static String shortened(String lang) {
        if (lang == null || lang.isBlank()) {
            return DEFAULT;
        }
        String base = lang.trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        return SOPORTADOS.contains(base) ? base : DEFAULT;
    }
}
