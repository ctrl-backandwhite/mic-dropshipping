package com.nexaplatform.dropshipping.domain.enums;

import com.nexaplatform.dropshipping.infrastructure.integration.locale.LocaleHolder;

import java.util.Locale;

/**
 * El nombre de un país a partir de su código ISO, en el idioma de quien mira.
 *
 * <p><b>Por qué existe.</b> El panel resolvía el nombre del destino contra una lista escrita a mano en
 * el front (`REGIONS`, 26 mercados). Medido el 11-nov-2026 con la tabla de tarifas delante: de los 90
 * destinos, <b>64 se pintaban como el código crudo</b> —`AL`, `AO`, `AT`, `BE`…— y 17 no estaban en
 * ninguna lista del front. Y Emiratos salía como {@code الإمارات}, porque así estaba escrito el dato.
 * No es cosmético: quien administra tarifas elige un destino de esa columna.
 *
 * <p><b>Por qué no se amplía la lista a mano.</b> Porque la siguiente alta de destinos volvería a
 * dejarla corta, sin que nada falle. La JDK ya trae los nombres de los 249 países en los ocho idiomas
 * del proyecto, y es un dato que no hay que mantener.
 *
 * <p>Si el código no es un ISO conocido se devuelve el propio código: es mejor enseñar {@code XX} que
 * una cadena vacía, porque al menos identifica la fila.
 */
public final class NombreDePais {

    private NombreDePais() {
    }

    /** En el idioma de la petición en curso; si no hay ninguno, en el idioma por defecto del proyecto. */
    public static String de(String iso) {
        return de(iso, LocaleHolder.get());
    }

    /** En un idioma concreto, que es como lo necesitan las pruebas y los procesos sin petición. */
    public static String de(String iso, String idioma) {
        if (iso == null || iso.isBlank()) {
            return "";
        }
        String codigo = iso.trim().toUpperCase(Locale.ROOT);
        // Lo que no es un ISO de dos letras se devuelve intacto. `carrier_channel_limit` usa `*` para
        // «resto de paises», y pasarselo a `Locale.of` revienta la peticion entera por una celda.
        if (!codigo.matches("[A-Z]{2}")) {
            return codigo;
        }
        // `getDisplayCountry` devuelve el propio código cuando no lo conoce, que es justo lo que se
        // quiere. Devuelve además el código si el Locale se construye con un país vacío, por eso se
        // comprueba antes que haya algo.
        String nombre = Locale.of("", codigo).getDisplayCountry(Locale.forLanguageTag(idioma));
        return nombre == null || nombre.isBlank() ? codigo : nombre;
    }
}
