package com.nexaplatform.dropshipping.infrastructure.email;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La paleta de los correos cumple lo que se prometió al titular: texto legible (AA, 4,5:1) en cada par
 * de colores que se pinta uno sobre otro.
 *
 * <p>Si un día se retoca un tono «a ojo» y baja de 4,5:1, el texto de la insignia de la factura deja de
 * leerse en pantallas con poco brillo y nadie lo ve en la revisión: el color sigue siendo bonito.
 */
class ColorDeCorreoTest {

    private static final double AA = 4.5;

    @Test
    void cadaParDeTextoSobreFondoCumpleAA() {
        assertThat(ratio(ColorDeCorreo.TEXTO, ColorDeCorreo.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.TEXTO_SECUNDARIO, ColorDeCorreo.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.TEXTO_SECUNDARIO, ColorDeCorreo.FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.TEXTO_SECUNDARIO, ColorDeCorreo.CAJA)).isGreaterThanOrEqualTo(AA);
        // El texto tenue va en el pie, que está sobre el fondo gris: el par más justo de todos.
        assertThat(ratio(ColorDeCorreo.TEXTO_TENUE, ColorDeCorreo.FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.SOBRE_PRIMARIO, ColorDeCorreo.PRIMARIO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.DESCUENTO, ColorDeCorreo.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
    }

    @Test
    void lasInsigniasDeEstadoDeLaFacturaCumplenAA() {
        assertThat(ratio(ColorDeCorreo.PAGADA_TEXTO, ColorDeCorreo.PAGADA_FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.PENDIENTE_TEXTO, ColorDeCorreo.PENDIENTE_FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(ColorDeCorreo.ANULADA_TEXTO, ColorDeCorreo.ANULADA_FONDO)).isGreaterThanOrEqualTo(AA);
        // La línea de reembolso va en el texto anulado sobre la tarjeta blanca.
        assertThat(ratio(ColorDeCorreo.ANULADA_TEXTO, ColorDeCorreo.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
    }

    @Test
    void laVistaDeLaPlantillaTraeTodosLosColoresDelEnumEnMinusculas() {
        Map<String, String> tema = ColorDeCorreo.paraPlantilla();

        assertThat(tema).hasSize(ColorDeCorreo.values().length);
        assertThat(tema).containsEntry("texto_secundario", "#636d80").containsEntry("primario", "#1f2937");
    }

    private static double ratio(ColorDeCorreo a, ColorDeCorreo b) {
        double la = luminancia(a.hex());
        double lb = luminancia(b.hex());
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** Luminancia relativa de WCAG 2.x. */
    private static double luminancia(String hex) {
        double[] canal = new double[3];
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            canal[i] = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * canal[0] + 0.7152 * canal[1] + 0.0722 * canal[2];
    }
}
