package com.nexaplatform.dropshipping.application.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Los caracteres chinos en la factura PDF.
 *
 * <p>La plantilla pide {@code Arial,Helvetica,sans-serif} y Arial no tiene chino: sin una fuente CJK registrada,
 * openhtmltopdf pinta cada carácter como «#». Pasaba con la variante del proveedor («黑色加绒 / 38» salía
 * «#### / 38», 8-dic-2026) y dejaba ILEGIBLE entera cualquier factura en chino, uno de los 8 idiomas.
 */
class InvoicePdfChinoTest {

    /** La misma lista de fuentes que lleva la plantilla de la factura. */
    private static final String FUENTES = "Arial,Helvetica,Droid Sans Fallback,sans-serif";

    private static String texto(byte[] pdf) throws IOException {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    private static String html(String cuerpo) {
        return "<html><body style=\"font-family:" + FUENTES + "\">" + cuerpo + "</body></html>";
    }

    @Test
    void la_variante_en_chino_se_lee_en_el_pdf_y_no_sale_como_almohadillas() throws IOException {
        String pdf = texto(InvoiceService.htmlAPdf(html("<p>Botines</p><p>黑色加绒 / 38</p>")));

        assertThat(pdf).contains("黑色加绒 / 38").doesNotContain("#");
    }

    @Test
    void una_factura_entera_en_chino_y_en_negrita_tambien_se_lee() throws IOException {
        String pdf = texto(InvoiceService.htmlAPdf(html("<h1 style=\"font-weight:700\">发票</h1><p>运费 · 合计</p>")));

        assertThat(pdf).contains("发票").contains("运费 · 合计").doesNotContain("#");
    }

    @Test
    void el_texto_latino_sigue_igual() throws IOException {
        String pdf = texto(InvoiceService.htmlAPdf(html("<p>Factura · Envío 14,77 €</p>")));

        assertThat(pdf).contains("Factura · Envío 14,77 €");
    }
}
