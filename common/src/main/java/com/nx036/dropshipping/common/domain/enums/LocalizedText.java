package com.nx036.dropshipping.common.domain.enums;

import java.util.List;
import java.util.Locale;

/**
 * Las 8 traducciones de un mensaje, en el orden de {@link Lang}. Si faltara una, la clase que lo declara falla al cargarse
 * en vez de enseñar un texto vacío.
 */
public final class LocalizedText {

    private final List<String> translations;

    public LocalizedText(String... translations) {
        if (translations.length != Lang.values().length) {
            throw new IllegalArgumentException("Cada mensaje debe declarar " + Lang.values().length + " traducciones");
        }
        this.translations = List.of(translations);
    }

    /** En español si no hay idioma o no lo tenemos. */
    public String of(String lang) {
        String code = lang == null ? "es" : lang.trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        return translations.get(Lang.of(code).ordinal());
    }

    private enum Lang {
        ES,
        EN,
        PT,
        ZH,
        FR,
        DE,
        IT,
        NL;

        /** Idioma del código ISO recibido, con el castellano como respaldo. */
        static Lang of(String code) {
            for (Lang candidate : values()) {
                if (candidate.name().equalsIgnoreCase(code)) {
                    return candidate;
                }
            }
            return ES;
        }
    }
}
