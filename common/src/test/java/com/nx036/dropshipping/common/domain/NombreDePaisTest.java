package com.nx036.dropshipping.common.domain;

import com.nx036.dropshipping.common.domain.enums.NombreDePais;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** El nombre del destino: los 249 países, en los ocho idiomas, sin lista que mantener. */
class NombreDePaisTest {

    @Test
    void resuelveLosDestinosQueElPanelPintabaComoCodigo() {
        // Cuatro de los 64 que salían crudos en la pantalla de tarifas el 11-nov-2026.
        assertThat(NombreDePais.de("AL", "es")).isEqualTo("Albania");
        assertThat(NombreDePais.de("AT", "es")).isEqualTo("Austria");
        assertThat(NombreDePais.de("BE", "es")).isEqualTo("Bélgica");
        assertThat(NombreDePais.de("AO", "es")).isEqualTo("Angola");
    }

    @Test
    void emiratosDejaDeSalirEnArabe() {
        // El dato escrito a mano en el front decía `الإمارات`. Aquí no hay dato que escribir.
        assertThat(NombreDePais.de("AE", "es")).isEqualTo("Emiratos Árabes Unidos");
    }

    @Test
    void respondeEnElIdiomaDeQuienMira() {
        assertThat(NombreDePais.de("DE", "en")).isEqualTo("Germany");
        assertThat(NombreDePais.de("DE", "fr")).isEqualTo("Allemagne");
        assertThat(NombreDePais.de("DE", "zh")).isEqualTo("德国");
    }

    @Test
    void unCodigoDesconocidoSeDevuelveTalCual() {
        // Mejor enseñar el código que una celda vacía: al menos identifica la fila.
        assertThat(NombreDePais.de("XX", "es")).isEqualTo("XX");
    }

    @Test
    void elCodigoEnMinusculaTambienResuelve() {
        // La tabla de países de 4PX trae ISO malformados —Colombia como `Co`—, y esos datos entran.
        assertThat(NombreDePais.de("co", "es")).isEqualTo("Colombia");
    }

    @Test
    void elComodinDeLosLimitesNoRevienta() {
        // `carrier_channel_limit` usa `*` como «resto de paises». Pasarselo a `Locale.of` lanza, y con
        // ello se caeria la pantalla entera de limites por una sola celda.
        assertThat(NombreDePais.de("*", "es")).isEqualTo("*");
        assertThat(NombreDePais.de("ESP", "es")).isEqualTo("ESP");
    }

    @Test
    void sinCodigoNoHayNombre() {
        assertThat(NombreDePais.de(null, "es")).isEmpty();
        assertThat(NombreDePais.de("  ", "es")).isEmpty();
    }
}
