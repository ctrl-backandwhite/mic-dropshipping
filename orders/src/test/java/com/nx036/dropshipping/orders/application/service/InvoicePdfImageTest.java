package com.nx036.dropshipping.orders.application.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La foto de cada línea de la factura PDF.
 *
 * <p>openhtmltopdf no pinta WebP, y la mayoría del catálogo está en WebP: incrustada tal cual, la
 * factura salía con el recuadro de la foto vacío (botas NX-1796650459-5867, 8-dic-2026, también en el
 * PDF de la factura reembolsada que recibe el comprador).
 */
class InvoicePdfImageTest {

    private static final String JPEG = "data:image/jpeg;base64,";

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = InvoicePdfImageTest.class.getResourceAsStream(path)) {
            assertThat(in).as("recurso de prueba %s", path).isNotNull();
            return in.readAllBytes();
        }
    }

    @Test
    void a_webp_photo_is_embedded_as_jpeg_which_the_pdf_can_render() throws IOException {
        // Si esto fallara, cada factura PDF con foto WebP —casi todas— volvería a salir con el hueco vacío.
        String src = InvoiceService.pdfImage(resource("/imagenes/foto-producto.webp"));

        assertThat(src).startsWith(JPEG);
        byte[] jpeg = Base64.getDecoder().decode(src.substring(JPEG.length()));
        assertThat(jpeg[0] & 0xFF).isEqualTo(0xFF);
        assertThat(jpeg[1] & 0xFF).isEqualTo(0xD8);
    }

    @Test
    void an_unreadable_webp_leaves_the_line_without_photo_instead_of_an_empty_box() {
        // Cabecera WebP válida y contenido basura: ImageIO no la decodifica y el miniaturizador devuelve
        // el original. Incrustarlo pintaría otra vez el recuadro en blanco; sin imagen, la plantilla omite
        // la celda.
        byte[] broken = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ', 1, 2, 3};

        assertThat(InvoiceService.pdfImage(broken)).isEmpty();
    }

    @Test
    void without_bytes_there_is_no_photo_to_embed() {
        assertThat(InvoiceService.pdfImage(null)).isEmpty();
        assertThat(InvoiceService.pdfImage(new byte[0])).isEmpty();
    }
}
