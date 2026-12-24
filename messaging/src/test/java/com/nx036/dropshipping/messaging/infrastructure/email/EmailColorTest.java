package com.nx036.dropshipping.messaging.infrastructure.email;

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
class EmailColorTest {

    private static final double AA = 4.5;

    @Test
    void everyTextOnBackgroundPairMeetsAA() {
        assertThat(ratio(EmailColor.TEXTO, EmailColor.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.TEXTO_SECUNDARIO, EmailColor.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.TEXTO_SECUNDARIO, EmailColor.FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.TEXTO_SECUNDARIO, EmailColor.CAJA)).isGreaterThanOrEqualTo(AA);
        // El texto tenue va en el pie, que está sobre el fondo gris: el par más justo de todos.
        assertThat(ratio(EmailColor.TEXTO_TENUE, EmailColor.FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.SOBRE_PRIMARIO, EmailColor.PRIMARIO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.DESCUENTO, EmailColor.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
    }

    @Test
    void invoiceStatusBadgesMeetAA() {
        assertThat(ratio(EmailColor.PAGADA_TEXTO, EmailColor.PAGADA_FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.PENDIENTE_TEXTO, EmailColor.PENDIENTE_FONDO)).isGreaterThanOrEqualTo(AA);
        assertThat(ratio(EmailColor.ANULADA_TEXTO, EmailColor.ANULADA_FONDO)).isGreaterThanOrEqualTo(AA);
        // La línea de reembolso va en el texto anulado sobre la tarjeta blanca.
        assertThat(ratio(EmailColor.ANULADA_TEXTO, EmailColor.SUPERFICIE)).isGreaterThanOrEqualTo(AA);
    }

    @Test
    void templateViewHasAllEnumColorsInLowercase() {
        Map<String, String> topic = EmailColor.forTemplate();

        assertThat(topic).hasSize(EmailColor.values().length);
        assertThat(topic).containsEntry("texto_secundario", "#636d80").containsEntry("primario", "#1f2937");
    }

    private static double ratio(EmailColor a, EmailColor b) {
        double la = luminance(a.hex());
        double lb = luminance(b.hex());
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** Luminancia relativa de WCAG 2.x. */
    private static double luminance(String hex) {
        double[] channel = new double[3];
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            channel[i] = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * channel[0] + 0.7152 * channel[1] + 0.0722 * channel[2];
    }
}
