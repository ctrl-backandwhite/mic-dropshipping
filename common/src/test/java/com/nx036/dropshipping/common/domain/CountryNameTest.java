package com.nx036.dropshipping.common.domain;

import com.nx036.dropshipping.common.domain.enums.CountryName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** El nombre del destino: los 249 países, en los ocho idiomas, sin lista que mantener. */
class CountryNameTest {

    @Test
    void resolvesDestinationsThePanelShowedAsCodes() {
        // Cuatro de los 64 que salían crudos en la pantalla de tarifas el 11-nov-2026.
        assertThat(CountryName.of("AL", "es")).isEqualTo("Albania");
        assertThat(CountryName.of("AT", "es")).isEqualTo("Austria");
        assertThat(CountryName.of("BE", "es")).isEqualTo("Bélgica");
        assertThat(CountryName.of("AO", "es")).isEqualTo("Angola");
    }

    @Test
    void emiratesNoLongerShowsInArabic() {
        // El dato escrito a mano en el front decía `الإمارات`. Aquí no hay dato que escribir.
        assertThat(CountryName.of("AE", "es")).isEqualTo("Emiratos Árabes Unidos");
    }

    @Test
    void repliesInTheViewersLanguage() {
        assertThat(CountryName.of("DE", "en")).isEqualTo("Germany");
        assertThat(CountryName.of("DE", "fr")).isEqualTo("Allemagne");
        assertThat(CountryName.of("DE", "zh")).isEqualTo("德国");
    }

    @Test
    void anUnknownCodeIsReturnedAsIs() {
        // Mejor enseñar el código que una celda vacía: al menos identifica la fila.
        assertThat(CountryName.of("XX", "es")).isEqualTo("XX");
    }

    @Test
    void lowercaseCodeAlsoResolves() {
        // La tabla de países de 4PX trae ISO malformados —Colombia como `Co`—, y esos datos entran.
        assertThat(CountryName.of("co", "es")).isEqualTo("Colombia");
    }

    @Test
    void theLimitsWildcardDoesNotBlowUp() {
        // `carrier_channel_limit` usa `*` como «resto de paises». Pasarselo a `Locale.of` lanza, y con
        // ello se caeria la pantalla entera de limites por una sola celda.
        assertThat(CountryName.of("*", "es")).isEqualTo("*");
        assertThat(CountryName.of("ESP", "es")).isEqualTo("ESP");
    }

    @Test
    void noCodeMeansNoName() {
        assertThat(CountryName.of(null, "es")).isEmpty();
        assertThat(CountryName.of("  ", "es")).isEmpty();
    }
}
