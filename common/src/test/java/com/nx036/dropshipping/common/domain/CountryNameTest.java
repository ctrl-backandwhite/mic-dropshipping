package com.nx036.dropshipping.common.domain;

import com.nx036.dropshipping.common.domain.enums.CountryName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** El nombre del destino: los 249 países, en los ocho idiomas, sin lista que mantener. */
class CountryNameTest {

    @Test
    void resolvesDestinationsThePanelShowedAsCodes() {
        // Cuatro de los 64 que salían crudos en la pantalla de tarifas el 11-nov-2026.
        assertThat(CountryName.de("AL", "es")).isEqualTo("Albania");
        assertThat(CountryName.de("AT", "es")).isEqualTo("Austria");
        assertThat(CountryName.de("BE", "es")).isEqualTo("Bélgica");
        assertThat(CountryName.de("AO", "es")).isEqualTo("Angola");
    }

    @Test
    void emiratesNoLongerShowsInArabic() {
        // El dato escrito a mano en el front decía `الإمارات`. Aquí no hay dato que escribir.
        assertThat(CountryName.de("AE", "es")).isEqualTo("Emiratos Árabes Unidos");
    }

    @Test
    void repliesInTheViewersLanguage() {
        assertThat(CountryName.de("DE", "en")).isEqualTo("Germany");
        assertThat(CountryName.de("DE", "fr")).isEqualTo("Allemagne");
        assertThat(CountryName.de("DE", "zh")).isEqualTo("德国");
    }

    @Test
    void anUnknownCodeIsReturnedAsIs() {
        // Mejor enseñar el código que una celda vacía: al menos identifica la fila.
        assertThat(CountryName.de("XX", "es")).isEqualTo("XX");
    }

    @Test
    void lowercaseCodeAlsoResolves() {
        // La tabla de países de 4PX trae ISO malformados —Colombia como `Co`—, y esos datos entran.
        assertThat(CountryName.de("co", "es")).isEqualTo("Colombia");
    }

    @Test
    void theLimitsWildcardDoesNotBlowUp() {
        // `carrier_channel_limit` usa `*` como «resto de paises». Pasarselo a `Locale.of` lanza, y con
        // ello se caeria la pantalla entera de limites por una sola celda.
        assertThat(CountryName.de("*", "es")).isEqualTo("*");
        assertThat(CountryName.de("ESP", "es")).isEqualTo("ESP");
    }

    @Test
    void noCodeMeansNoName() {
        assertThat(CountryName.de(null, "es")).isEmpty();
        assertThat(CountryName.de("  ", "es")).isEmpty();
    }
}
