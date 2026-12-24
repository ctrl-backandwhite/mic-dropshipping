package com.nx036.dropshipping.orders.application.service;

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
class InvoicePdfChineseTest {

    /** La misma lista de fuentes que lleva la plantilla de la factura. */
    private static final String SOURCES = "Arial,Helvetica,Droid Sans Fallback,sans-serif";

    private static String text(byte[] pdf) throws IOException {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    private static String html(String body) {
        return "<html><body style=\"font-family:" + SOURCES + "\">" + body + "</body></html>";
    }

    @Test
    void chinese_variant_is_readable_in_the_pdf_and_not_shown_as_hashes() throws IOException {
        String pdf = text(InvoiceService.htmlAPdf(html("<p>Botines</p><p>黑色加绒 / 38</p>")));

        assertThat(pdf).contains("黑色加绒 / 38").doesNotContain("#");
    }

    @Test
    void a_whole_invoice_in_bold_chinese_is_also_readable() throws IOException {
        String pdf = text(InvoiceService.htmlAPdf(html("<h1 style=\"font-weight:700\">发票</h1><p>运费 · 合计</p>")));

        assertThat(pdf).contains("发票").contains("运费 · 合计").doesNotContain("#");
    }

    @Test
    void latin_text_stays_the_same() throws IOException {
        String pdf = text(InvoiceService.htmlAPdf(html("<p>Factura · Envío 14,77 €</p>")));

        assertThat(pdf).contains("Factura · Envío 14,77 €");
    }
}
