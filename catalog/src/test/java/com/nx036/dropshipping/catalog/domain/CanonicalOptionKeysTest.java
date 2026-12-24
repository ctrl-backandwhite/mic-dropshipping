package com.nx036.dropshipping.catalog.domain;

import com.nx036.dropshipping.catalog.domain.enums.VariantAxis;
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
class CanonicalOptionKeysTest {

    @Test
    @DisplayName("las dos que se vieron en la báscula tienen término canónico")
    void theWeightAndDimensionKeys() {
        assertThat(VariantAxis.canonicalOf("尺码")).contains("Talla");
        assertThat(VariantAxis.canonicalOf("颜色")).contains("Color");
    }

    /**
     * Lo que no está en el vocabulario se QUEDA como vino: perder la clave rompería el emparejado
     * con el eje y con la variante, que es peor que enseñarla sin traducir.
     */
    @Test
    @DisplayName("lo desconocido no se pierde, se devuelve vacío para que quien llama lo conserve")
    void unknownValuesAreNotLost() {
        assertThat(VariantAxis.canonicalOf("材质成分")).isEmpty();
        assertThat(VariantAxis.canonicalOf("Talla")).as("un término ya canónico no se recanoniza").isEmpty();
    }
}
