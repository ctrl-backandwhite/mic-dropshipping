package com.nx036.dropshipping.messaging.domain.enums;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Cada fase avisable tiene su texto en los 8 idiomas; faltar uno mandaría el correo en otro idioma. */
class ShipmentPhaseMessageTest {

    private static final List<String> LANGUAGES = List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");

    @Test
    void allPhasesWithNoticeHaveTitleAndBodyInTheEightLanguages() {
        for (ShipmentPhase phase : ShipmentPhase.values()) {
            if (phase.eventType() == null) {
                continue;
            }
            ShipmentPhaseMessage message = ShipmentPhaseMessage.of(phase);
            assertThat(message).as(phase.name()).isNotNull();
            for (String language : LANGUAGES) {
                assertThat(message.title(language)).as(phase + "/" + language).isNotBlank();
                assertThat(message.body(language, "NX-7")).as(phase + "/" + language).contains("NX-7")
                        .doesNotContain("{order}");
                assertThat(ShipmentPhaseMessage.ddu(language)).isNotBlank();
            }
        }
    }

    @Test
    void theTextsOfEachLanguageDifferFromEachOther() {
        // Colar el texto alemán en el hueco del italiano compila igual: se comprueba que los ocho difieren.
        for (ShipmentPhase phase : List.of(ShipmentPhase.EN_REPARTO, ShipmentPhase.INCIDENCIA)) {
            ShipmentPhaseMessage message = ShipmentPhaseMessage.of(phase);
            assertThat(LANGUAGES.stream().map(message::title).distinct()).hasSize(8);
        }
    }

    @Test
    void anUnknownLanguageFallsBackToSpanishAndTheEmailHighlightsTheOrder() {
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("xx"))
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("es"));
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title(null))
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("es"));
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.bodyHtml("es", "NX-7")).contains("<strong>NX-7</strong>");
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.body("es", null)).doesNotContain("{order}");
    }

    @Test
    void theTaxIsRemindedOnDepartureAndOnDelivery() {
        assertThat(ShipmentPhaseMessage.SHIPPED.rememberTax()).isTrue();
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.rememberTax()).isTrue();
        assertThat(ShipmentPhaseMessage.INCIDENT.rememberTax()).isFalse();
        assertThat(ShipmentPhaseMessage.DELIVERED.rememberTax()).isFalse();
        assertThat(ShipmentPhaseMessage.of(ShipmentPhase.EN_ALMACEN)).isNull();
        assertThat(ShipmentPhaseMessage.of(null)).isNull();
    }

    @Test
    void thePackageTextIsTranslated() {
        assertThat(ShipmentPhaseMessage.parcel("en", 1, 2)).isEqualTo("Parcel 1 of 2");
        assertThat(ShipmentPhaseMessage.parcel(null, 2, 3)).isEqualTo("Paquete 2 de 3");
        assertThat(ShipmentPhaseMessage.parcel("zh", 1, 2)).isEqualTo("包裹 1/2");
        for (String language : LANGUAGES) {
            assertThat(ShipmentPhaseMessage.parcel(language, 1, 2)).isNotBlank();
        }
    }
}
