package com.nx036.dropshipping.common.domain.enums;

/**
 * Un texto que lee una persona, en los 8 idiomas. Lo implementan los enums de mensajes de cada módulo: así un módulo añade
 * los suyos sin tocar los demás, y ninguna excepción se puede crear con un texto escrito a mano.
 */
public interface MessageCode {

    String name();

    /** El texto en ese idioma, con {@code {0}}, {@code {1}}… sin sustituir. */
    String of(String lang);

    /**
     * El código que sale por la API. Un mensaje de módulo conserva el de su familia (BR001, ENF001…), que es el que ya
     * conocen quienes la usan; solo los publicados con nombre propio devuelven el suyo.
     */
    default String code(String family) {
        return family;
    }

    /**
     * El texto con sus datos puestos. Sustitución literal, no {@code MessageFormat}: los apóstrofos del francés y del
     * italiano rompen su sintaxis.
     */
    default String of(String lang, Object... params) {
        String text = of(lang);
        for (int i = 0; i < params.length; i++) {
            text = text.replace("{" + i + "}", params[i] == null ? "" : String.valueOf(params[i]));
        }
        return text;
    }

    /**
     * El texto para el equipo de la tienda cuando no hay una persona concreta delante: el buzón de incidencias y las
     * notas guardadas en un pedido o una comisión. Va siempre en español y no en el idioma de la petición, que es el
     * del comprador que la hizo.
     */
    default String forTeam(Object... params) {
        return of(Languages.DEFAULT, params);
    }
}
