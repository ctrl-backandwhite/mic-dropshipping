package com.nexaplatform.dropshipping.domain.enums;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * El acuse del formulario de contacto no promete un plazo en horas (19-dic-2026, decisión del titular): dice que
 * respondemos «lo antes posible», en los ocho idiomas. Antes prometía «24 a 48 horas».
 */
class AcuseSinPlazoDeRespuestaTest {

    private static final List<String> IDIOMAS = List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");
    private static final Pattern PLAZO_EN_HORAS = Pattern.compile("24\\s*(a|to|à|bis|tot|至|[-–])\\s*48");

    @Test
    void elAcuseNoPrometeUnPlazoEnHorasEnNingunIdioma() {
        for (String idioma : IDIOMAS) {
            for (ServiceNoticeLabel texto : List.of(ServiceNoticeLabel.ACK_PREHEADER, ServiceNoticeLabel.ACK_P2,
                    ServiceNoticeLabel.ACK_HOURS)) {
                assertThat(texto.of(idioma)).as(idioma + " " + texto).doesNotContainPattern(PLAZO_EN_HORAS);
            }
        }
    }

    @Test
    void elPlazoQueSeDestacaEsLoAntesPosible() {
        assertThat(ServiceNoticeLabel.ACK_HOURS.of("es")).isEqualTo("lo antes posible");
        assertThat(ServiceNoticeLabel.ACK_HOURS.of("en")).isEqualTo("as soon as possible");
        assertThat(ServiceNoticeLabel.ACK_P2.of("es")).contains("{hours}");
        assertThat(ServiceNoticeLabel.ACK_PREHEADER.of("es")).contains("lo antes posible");
    }
}
