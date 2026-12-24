package com.nx036.dropshipping.messaging.domain;

import com.nx036.dropshipping.messaging.domain.enums.InvoiceLabel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La factura identifica al emisor con su EIN, no con un número de IVA europeo.
 *
 * <p>QUÉ SE ROMPÍA. La etiqueta del identificador fiscal del emisor estaba traducida a los ocho
 * idiomas como un identificador de IVA EUROPEO: «NIF-IVA», «VAT», «USt-IdNr.», «P. IVA»… Quien emite
 * es NX036 LLC, una sociedad de Wyoming, y su identificador es el EIN que le asignó el IRS
 * (61-2397623, el 15-10-2026). Un EIN no es un número de IVA ni se le parece: no habilita a repercutir
 * IVA ni se puede validar en el VIES.
 *
 * <p>Imprimir «NIF-IVA: 61-2397623» en una factura es exactamente la mezcla de dos sistemas fiscales
 * que la migración v167 ya tuvo que deshacer en los documentos legales, donde había quedado «con NIF
 * PENDIENTE-EIN» — una etiqueta de un sistema con el identificador de otro, que no identifica a nadie.
 *
 * <p>Un EIN es un nombre propio estadounidense, como un IBAN: se escribe igual en los ocho idiomas.
 * Si algún día el emisor pasa a ser una sociedad europea, esta prueba es la que hay que cambiar — y
 * obliga a pensarlo, que es justo lo que no ocurrió la primera vez.
 */
class InvoiceIdentifiesTheIssuerByItsEinTest {

    private static final String[] LANGUAGES = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"};

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    @DisplayName("la etiqueta del identificador del emisor es EIN en todos los idiomas")
    void theLabelIsEinInEveryLanguage(String language) {
        assertThat(InvoiceLabel.TAX_ID.of(language)).isEqualTo("EIN");
        assertThat(InvoiceLabel.TAX_ID_PREFIX.of(language)).isEqualTo("EIN: ");
    }

    @Test
    @DisplayName("no queda ninguna etiqueta de IVA europeo donde va el EIN")
    void noEuropeanVatLabelRemains() {
        // Las que había antes. Si alguna vuelve, es que alguien tradujo el EIN sin saber que no se
        // traduce — o que el emisor cambió y esta prueba se quedó atrás; en los dos casos hay que mirar.
        for (String language : LANGUAGES) {
            assertThat(InvoiceLabel.TAX_ID.of(language)).as("etiqueta en %s", language).doesNotContain("NIF", "VAT",
                    "TVA", "USt", "IVA", "Btw", "增值税");
        }
    }
}
