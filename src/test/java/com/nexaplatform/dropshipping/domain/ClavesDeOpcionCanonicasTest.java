package com.nexaplatform.dropshipping.domain;

import com.nexaplatform.dropshipping.domain.enums.EjeDeVariante;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Las CLAVES de `options_json` son el encabezado que lee la báscula de pesos, y el traductor de
 * lectura solo toca los VALORES —deja la clave tal cual, a propósito—, así que una clave en chino
 * se pinta en chino. Se limpiaron 179.000 filas el 3-oct-2026 y el 11-oct eran otra vez 129.000:
 * la carga las reescribía en cada pasada.
 */
@DisplayName("Las claves de opción llegan en su término canónico")
class ClavesDeOpcionCanonicasTest {

    @Test
    @DisplayName("las dos que se vieron en la báscula tienen término canónico")
    void lasDeLaBascula() {
        assertThat(EjeDeVariante.canonicoDe("尺码")).contains("Talla");
        assertThat(EjeDeVariante.canonicoDe("颜色")).contains("Color");
    }

    /**
     * Lo que no está en el vocabulario se QUEDA como vino: perder la clave rompería el emparejado
     * con el eje y con la variante, que es peor que enseñarla sin traducir.
     */
    @Test
    @DisplayName("lo desconocido no se pierde, se devuelve vacío para que quien llama lo conserve")
    void loDesconocidoNoSePierde() {
        assertThat(EjeDeVariante.canonicoDe("材质成分")).isEmpty();
        assertThat(EjeDeVariante.canonicoDe("Talla")).as("un término ya canónico no se recanoniza")
                .isEmpty();
    }
}
