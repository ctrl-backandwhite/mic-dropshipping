package com.nx036.dropshipping.messaging.infrastructure.integration.fulfillment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Traducción de los rechazos del transportista.
 *
 * <p>YunExpress contesta en inglés y en chino; los avisos que recibe el responsable están en español. Sin
 * esta traducción el correo queda a medias entre dos idiomas y no dice qué hacer.
 */
class CarrierErrorMessageTest {

    @Test
    void translatesKnownCodesIntoSpanish() {
        assertThat(CarrierErrorMessage
                .humanize("02039171 Order rule verification failed: Weight : should not exceed 2KG", "es"))
                .contains("no cumple las reglas del canal");
        assertThat(CarrierErrorMessage.humanize("02041002 The order does not exist", "es"))
                .contains("todavía no reconoce esa guía");
        assertThat(CarrierErrorMessage.humanize("02060015 could not recommend a suitable price", "es"))
                .contains("no ofrece tarifa");
    }

    @Test
    void anUnknownCodeIsNotLeftWithoutExplanation() {
        assertThat(CarrierErrorMessage.humanize("99999999 algo nuevo", "es")).contains("detalle técnico");
    }

    @Test
    void withoutMessageItDoesNotBreakEither() {
        assertThat(CarrierErrorMessage.humanize(null, "es")).contains("sin indicar motivo");
        assertThat(CarrierErrorMessage.humanize("", "es")).contains("sin indicar motivo");
    }
}
