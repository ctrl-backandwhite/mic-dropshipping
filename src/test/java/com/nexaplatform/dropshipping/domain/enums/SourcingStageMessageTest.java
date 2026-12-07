package com.nexaplatform.dropshipping.domain.enums;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cada etapa avisable tiene su texto en los 8 idiomas. Faltar uno mandaría el correo en otro idioma, y un
 * {@code {order}} sin sustituir llegaría al comprador tal cual.
 */
class SourcingStageMessageTest {

    private static final List<String> IDIOMAS = List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");

    @Test
    void lasDosEtapasAvisablesTienenTituloYCuerpoEnLosOchoIdiomas() {
        for (SourcingStage etapa : SourcingStage.values()) {
            if (!etapa.avisaAlComprador()) {
                continue;
            }
            SourcingStageMessage mensaje = SourcingStageMessage.of(etapa);
            assertThat(mensaje).as(etapa.name()).isNotNull();
            for (String idioma : IDIOMAS) {
                assertThat(mensaje.title(idioma)).as(etapa + "/" + idioma).isNotBlank();
                assertThat(mensaje.body(idioma, "NX-7")).as(etapa + "/" + idioma).contains("NX-7")
                        .doesNotContain("{order}");
                assertThat(mensaje.bodyHtml(idioma, "NX-7")).contains("<strong>NX-7</strong>")
                        .doesNotContain("{order}");
            }
        }
    }

    @Test
    void losOchoIdiomasDicenCosasDistintas() {
        for (SourcingStageMessage mensaje : SourcingStageMessage.values()) {
            Set<String> titulos = new HashSet<>();
            Set<String> cuerpos = new HashSet<>();
            for (String idioma : IDIOMAS) {
                titulos.add(mensaje.title(idioma));
                cuerpos.add(mensaje.body(idioma, "NX-7"));
            }
            assertThat(titulos).as(mensaje + " títulos").hasSize(IDIOMAS.size());
            assertThat(cuerpos).as(mensaje + " cuerpos").hasSize(IDIOMAS.size());
        }
    }

    @Test
    void unIdiomaNoSoportadoOSinIdiomaCaeEnEspanol() {
        SourcingStageMessage mensaje = SourcingStageMessage.TO_WAREHOUSE;

        assertThat(mensaje.title("ja")).isEqualTo("Tu pedido va camino de nuestro almacén");
        assertThat(mensaje.title(null)).isEqualTo(mensaje.title("es"));
        assertThat(mensaje.body("es", "NX-7")).startsWith("El proveedor ya ha enviado los artículos del pedido NX-7");
    }

    @Test
    void sinNumeroDePedidoNoQuedaElMarcadorEnElTexto() {
        assertThat(SourcingStageMessage.AT_WAREHOUSE.body("es", null)).doesNotContain("{order}");
        assertThat(SourcingStageMessage.AT_WAREHOUSE.bodyHtml("es", null)).doesNotContain("{order}");
    }

    @Test
    void ningunTextoNombraAlProveedorNiAlPaisDeOrigen() {
        for (SourcingStageMessage mensaje : SourcingStageMessage.values()) {
            for (String idioma : IDIOMAS) {
                assertThat(mensaje.title(idioma) + mensaje.body(idioma, "NX-7")).as(mensaje + "/" + idioma)
                        .doesNotContainIgnoringCase("1688").doesNotContainIgnoringCase("china")
                        .doesNotContainIgnoringCase("yun").doesNotContain("中国");
            }
        }
    }

    @Test
    void soloLasEtapasDelCaminoAlAlmacenTienenMensajeYTipoDeEvento() {
        assertThat(SourcingStageMessage.of(SourcingStage.PENDING)).isNull();
        assertThat(SourcingStageMessage.of(SourcingStage.PURCHASED)).isNull();
        assertThat(SourcingStageMessage.of(null)).isNull();
        assertThat(SourcingStageMessage.of(SourcingStage.TO_WAREHOUSE)).isEqualTo(SourcingStageMessage.TO_WAREHOUSE);
        assertThat(SourcingStageMessage.of(SourcingStage.AT_WAREHOUSE)).isEqualTo(SourcingStageMessage.AT_WAREHOUSE);
        assertThat(SourcingStage.TO_WAREHOUSE.eventType()).isEqualTo("ORDER_TO_WAREHOUSE");
        assertThat(SourcingStage.AT_WAREHOUSE.eventType()).isEqualTo("ORDER_AT_WAREHOUSE");
        assertThat(SourcingStage.PENDING.eventType()).isNull();
        assertThat(SourcingStage.PURCHASED.avisaAlComprador()).isFalse();
    }
}
