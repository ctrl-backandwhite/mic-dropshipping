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
    void whenOnlyPartOfTheOrderIsOutForDeliveryItSaysSo() {
        assertThat(ShipmentPhaseMessage.of(ShipmentPhase.EN_REPARTO, true))
                .isEqualTo(ShipmentPhaseMessage.PARTLY_OUT_FOR_DELIVERY);
        assertThat(ShipmentPhaseMessage.of(ShipmentPhase.EN_REPARTO, false))
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY);
        assertThat(ShipmentPhaseMessage.of(ShipmentPhase.INCIDENCIA, true)).isEqualTo(ShipmentPhaseMessage.INCIDENT);
        assertThat(ShipmentPhaseMessage.PARTLY_OUT_FOR_DELIVERY.rememberTax()).isTrue();
    }

    /** Para el comprador es una sola compra: ningún aviso parcial cuenta paquetes ni los nombra. */
    @Test
    void thePartialNoticesNeverMentionParcels() {
        for (ShipmentPhaseMessage message : List.of(ShipmentPhaseMessage.PARCEL_DELIVERED,
                ShipmentPhaseMessage.PARTLY_OUT_FOR_DELIVERY)) {
            for (String language : LANGUAGES) {
                assertThat(message.title(language) + " " + message.body(language, "NX")).as(message + "/" + language)
                        .contains("NX")
                        .doesNotContainPattern("(?i)paquete|parcel|package|pacote|包裹|colis|paket|pacco|pakket|\\d");
            }
            assertThat(LANGUAGES.stream().map(message::title).distinct()).hasSize(8);
        }
    }
}
