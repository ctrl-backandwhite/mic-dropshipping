package com.nexaplatform.dropshipping.domain.enums;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Cada fase avisable tiene su texto en los 8 idiomas; faltar uno mandaría el correo en otro idioma. */
class ShipmentPhaseMessageTest {

    private static final List<String> IDIOMAS = List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");

    @Test
    void todasLasFasesConAvisoTienenTituloYCuerpoEnLosOchoIdiomas() {
        for (ShipmentPhase fase : ShipmentPhase.values()) {
            if (fase.eventType() == null) {
                continue;
            }
            ShipmentPhaseMessage mensaje = ShipmentPhaseMessage.of(fase);
            assertThat(mensaje).as(fase.name()).isNotNull();
            for (String idioma : IDIOMAS) {
                assertThat(mensaje.title(idioma)).as(fase + "/" + idioma).isNotBlank();
                assertThat(mensaje.body(idioma, "NX-7")).as(fase + "/" + idioma).contains("NX-7")
                        .doesNotContain("{order}");
                assertThat(ShipmentPhaseMessage.ddu(idioma)).isNotBlank();
            }
        }
    }

    @Test
    void losTextosDeCadaIdiomaSonDistintosEntreSi() {
        // Colar el texto alemán en el hueco del italiano compila igual: se comprueba que los ocho difieren.
        for (ShipmentPhase fase : List.of(ShipmentPhase.EN_REPARTO, ShipmentPhase.INCIDENCIA)) {
            ShipmentPhaseMessage mensaje = ShipmentPhaseMessage.of(fase);
            assertThat(IDIOMAS.stream().map(mensaje::title).distinct()).hasSize(8);
        }
    }

    @Test
    void unIdiomaDesconocidoCaeEnEspanolYElCorreoResaltaElPedido() {
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("xx"))
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("es"));
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title(null))
                .isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("es"));
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.bodyHtml("es", "NX-7")).contains("<strong>NX-7</strong>");
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.body("es", null)).doesNotContain("{order}");
    }

    @Test
    void elImpuestoSeRecuerdaAlSalirYEnElReparto() {
        assertThat(ShipmentPhaseMessage.SHIPPED.recuerdaElImpuesto()).isTrue();
        assertThat(ShipmentPhaseMessage.OUT_FOR_DELIVERY.recuerdaElImpuesto()).isTrue();
        assertThat(ShipmentPhaseMessage.INCIDENT.recuerdaElImpuesto()).isFalse();
        assertThat(ShipmentPhaseMessage.DELIVERED.recuerdaElImpuesto()).isFalse();
        assertThat(ShipmentPhaseMessage.of(ShipmentPhase.EN_ALMACEN)).isNull();
        assertThat(ShipmentPhaseMessage.of(null)).isNull();
    }

    @Test
    void elTextoDelPaqueteSeTraduce() {
        assertThat(ShipmentPhaseMessage.parcel("en", 1, 2)).isEqualTo("Parcel 1 of 2");
        assertThat(ShipmentPhaseMessage.parcel(null, 2, 3)).isEqualTo("Paquete 2 de 3");
        assertThat(ShipmentPhaseMessage.parcel("zh", 1, 2)).isEqualTo("包裹 1/2");
        for (String idioma : IDIOMAS) {
            assertThat(ShipmentPhaseMessage.parcel(idioma, 1, 2)).isNotBlank();
        }
    }
}
