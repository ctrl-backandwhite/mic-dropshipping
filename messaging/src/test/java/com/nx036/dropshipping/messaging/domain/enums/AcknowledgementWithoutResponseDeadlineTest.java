package com.nx036.dropshipping.messaging.domain.enums;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El acuse del formulario de contacto no promete un plazo en horas (19-dic-2026, decisión del titular): dice que
 * respondemos «lo antes posible», en los ocho idiomas. Antes prometía «24 a 48 horas».
 */
class AcknowledgementWithoutResponseDeadlineTest {

    private static final List<String> LANGUAGES = List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");
    private static final Pattern DEADLINE_IN_HOURS = Pattern.compile("24\\s*(a|to|à|bis|tot|至|[-–])\\s*48");

    @Test
    void theAcknowledgementPromisesNoDeadlineInHoursInAnyLanguage() {
        for (String language : LANGUAGES) {
            for (ServiceNoticeLabel text : List.of(ServiceNoticeLabel.ACK_PREHEADER, ServiceNoticeLabel.ACK_P2,
                    ServiceNoticeLabel.ACK_HOURS)) {
                assertThat(text.of(language)).as(language + " " + text).doesNotContainPattern(DEADLINE_IN_HOURS);
            }
        }
    }

    @Test
    void theHighlightedDeadlineIsAsSoonAsPossible() {
        assertThat(ServiceNoticeLabel.ACK_HOURS.of("es")).isEqualTo("lo antes posible");
        assertThat(ServiceNoticeLabel.ACK_HOURS.of("en")).isEqualTo("as soon as possible");
        assertThat(ServiceNoticeLabel.ACK_P2.of("es")).contains("{hours}");
        assertThat(ServiceNoticeLabel.ACK_PREHEADER.of("es")).contains("lo antes posible");
    }
}
