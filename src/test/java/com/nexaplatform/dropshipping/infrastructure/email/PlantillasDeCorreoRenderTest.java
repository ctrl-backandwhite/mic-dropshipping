package com.nexaplatform.dropshipping.infrastructure.email;

import com.nexaplatform.dropshipping.application.service.CountryTaxService;
import com.nexaplatform.dropshipping.application.service.EtiquetaDeVariante;
import com.nexaplatform.dropshipping.application.service.EuComplianceService;
import com.nexaplatform.dropshipping.application.service.InvoiceService;
import com.nexaplatform.dropshipping.application.service.OrderAmounts;
import com.nexaplatform.dropshipping.application.service.OrderChargeService;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.storage.ObjectStorageService;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductVariantRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * Las plantillas de correo se RENDERIZAN con el motor de Thymeleaf real, y cada una lleva el logo.
 *
 * <p>Leer los ficheros (como hace {@link LogoDeMarcaEnLosCorreosTest}) no basta desde que las
 * plantillas comparten una base por {@code th:replace}: una clave de fragmento mal escrita no falla al
 * leer, falla al renderizar, y el correo sale sin cabecera, sin botón o con una expresión sin resolver a
 * la vista. Aquí se ve lo que recibiría el cliente.
 *
 * <p>Además deja una vista de cada una en {@code target/correos/} para abrirla en el navegador. NO envía
 * nada: solo escribe ficheros. Los {@code cid:} se reescriben a rutas relativas SOLO en esa copia, porque
 * un navegador no sabe resolver adjuntos de correo.
 */
class PlantillasDeCorreoRenderTest {

    private static final Path SALIDA = Path.of("target/correos");
    private static final String PRIMARIO = ColorDeCorreo.PRIMARIO.hex();

    private static SpringTemplateEngine motor;

    @BeforeAll
    static void motor() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        // SpringTemplateEngine, el mismo que usa la aplicación: el motor plano evalúa con OGNL.
        motor = new SpringTemplateEngine();
        motor.setTemplateResolver(resolver);
    }

    @Test
    void notificacionConDetalleYBoton() throws IOException {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("preheader", "Tu pedido NX-100 está en camino");
        v.put("tagline", "Moda y complementos");
        v.put("icon", "truck");
        v.put("title", "Tu pedido va de camino");
        v.put("bodyHtml", "Hola María, tu pedido <strong>NX-100</strong> ha salido del almacén.");
        v.put("details", List.of(new String[]{"Pedido", "NX-100"}, new String[]{"Transportista", "YunExpress"},
                new String[]{"Total", "<strong>84,00 €</strong>"}));
        v.put("ctaUrl", "https://nx036.com/cuenta/pedidos/NX-100");
        v.put("ctaLabel", "Ver mi pedido");
        v.put("footer", "NX036");
        v.put("unsubscribeUrl", "https://nx036.com/baja?t=1");
        String html = comprobar("notification", v);
        assertThat(html).contains("Ver mi pedido").contains("Transportista").contains("Darse de baja");
    }

    @Test
    void notificacionSinBotonNiDetalleNoDejaHuecosSinResolver() throws IOException {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("title", "Aviso");
        v.put("bodyHtml", "Texto");
        String html = comprobar("notification-minima", "notification", v);
        // Sin botón no puede quedar el gemelo VML de Outlook apuntando a nada.
        assertThat(html).doesNotContain("v:roundrect");
    }

    @Test
    void bienvenida() throws IOException {
        comprobar("welcome",
                Map.of("tagline", "Moda y complementos", "icon", "circle-check", "title", "Bienvenida a NX036",
                        "bodyHtml", "Tu cuenta está lista.", "ctaUrl", "https://nx036.com", "ctaLabel",
                        "Empezar a comprar", "footerNote", "Mensaje automático."));
    }

    @Test
    void acuseDeContacto() throws IOException {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("tagline", "Moda y complementos");
        v.put("title", "Hemos recibido tu mensaje");
        v.put("preheader", "Respuesta en 24 a 48 horas.");
        v.put("greeting", "Hola María:");
        v.put("intro", "Gracias por escribirnos.");
        v.put("timeBefore", "Responderemos en ");
        v.put("hours", "24 a 48 horas");
        v.put("timeAfter", " hábiles.");
        v.put("subject", "Mi pedido no llega");
        v.put("subjectLabel", "Asunto");
        v.put("bye", "Un cordial saludo,");
        v.put("team", "Equipo de NX036");
        v.put("footerNote", "Mensaje automático.");
        String html = comprobar("contact-ack", v);
        assertThat(html).contains("Mi pedido no llega").contains("Hola María:").contains("<strong")
                .contains("24 a 48 horas");
    }

    @Test
    void codigoDeEliminacionDeCuenta() throws IOException {
        String html = comprobar("account-deletion-code",
                Map.of("title", "Confirma la eliminación de tu cuenta", "preheader", "Tu código caduca en 30 minutos.",
                        "tagline", "Moda y complementos", "greeting", "Hola,", "intro", "Introduce este código:",
                        "code", "482913", "expires", "Caduca en 30 minutos.", "ignoreNote",
                        "Si no fuiste tú, ignóralo.", "footerNote", "Mensaje automático."));
        assertThat(html).contains("482913");
    }

    @Test
    void avisoLegal() throws IOException {
        String html = comprobar("legal-update",
                Map.of("title", "Cambios en nuestras condiciones", "intro", "Hemos publicado una nueva versión.",
                        "whatToDo", "Puedes cerrar tu cuenta si no estás de acuerdo.", "privacyUrl",
                        "https://nx036.com/privacidad", "privacyLabel", "Leer la política de privacidad", "termsUrl",
                        "https://nx036.com/terminos", "termsLabel", "Leer los términos de uso", "version", "2026-11-19",
                        "footerNote", "Recibes este aviso porque tienes una cuenta."));
        assertThat(html).contains("Leer los términos de uso").contains("2026-11-19");
    }

    @Test
    void novedadesYSuCopiaDePrueba() throws IOException {
        Map<String, Object> producto = Map.of("url", "https://nx036.com/p/1", "image", "cid:truck", "title",
                "Zapatillas deportivas de mujer", "price", "39,90 €");
        Map<String, Object> v = Map.of("title", "Nuevos productos disponibles hoy", "intro", "Novedades del catálogo.",
                "categories",
                List.of(Map.of("url", "https://nx036.com/c/calzado", "name", "Calzado", "products",
                        List.of(producto, producto))),
                "ctaUrl", "https://nx036.com/novedades", "ctaLabel", "Ver todas las novedades", "footerNote",
                "Recibes esto porque te suscribiste.", "unsubscribeUrl", "https://nx036.com/baja?t=2",
                "unsubscribeLabel", "Darse de baja");
        String real = comprobar("new-products", v);
        String prueba = comprobar("new-products-test", v);
        // La copia de prueba es solo un th:replace: tiene que producir LO MISMO que la real.
        assertThat(prueba.strip()).isEqualTo(real.strip());
    }

    /**
     * La cuadrícula NO puede ir al 100 %: con menos de tres fichas el cliente reparte el ancho sobrante
     * entre las celdas que haya y la foto, que tiene tope de 180 px, deja una franja gris a su lado.
     */
    @Test
    void productosVistosConUnaDosYSieteFichas() throws IOException {
        Map<String, Object> producto = Map.of("url", "https://nx036.com/p/1", "image", "cid:truck", "title",
                "Bolso bandolera", "price", "24,00 €");
        Map<String, Object> hueco = Map.of();
        Map<String, List<List<Map<String, Object>>>> casos = new LinkedHashMap<>();
        casos.put("viewed-products-1", List.of(List.of(producto)));
        casos.put("viewed-products", List.of(List.of(producto, producto)));
        casos.put("viewed-products-7", List.of(List.of(producto, producto, producto),
                List.of(producto, producto, producto), List.of(producto, hueco, hueco)));
        for (Map.Entry<String, List<List<Map<String, Object>>>> caso : casos.entrySet()) {
            String html = comprobar(caso.getKey(), "viewed-products",
                    Map.of("title", "Sigue donde lo dejaste", "intro", "Fichas que has visitado.", "rows",
                            caso.getValue(), "ctaUrl", "https://nx036.com/historial", "ctaLabel",
                            "Ver mi historial completo", "footerNote", "Recibes esto porque lo activaste.",
                            "unsubscribeUrl", "https://nx036.com/baja?t=3", "unsubscribeLabel", "Dejar de recibir"));
            long fichas = caso.getValue().stream().flatMap(List::stream).filter(c -> !c.isEmpty()).count();
            assertThat(html).as("la cuadrícula no se estira al ancho del correo")
                    .containsOnlyOnce("data-rejilla=\"fichas\"")
                    .doesNotContainPattern("<table[^>]*width=\"100%\"[^>]*data-rejilla")
                    .doesNotContainPattern("<table[^>]*data-rejilla[^>]*width=\"100%\"");
            assertThat(html.split("data-tarjeta=\"ficha\"", -1)).as("una tarjeta de 180 px por ficha")
                    .hasSize((int) fichas + 1);
            assertThat(html).doesNotContainPattern("<table[^>]*width=\"100%\"[^>]*data-tarjeta");
            assertThat(html.split("<img[^>]*width=\"180\"", -1)).as("el hueco no pinta foto").hasSize((int) fichas + 1);
        }
    }

    @Test
    void facturaPagadaYPendienteConSusColoresDeEstado() throws IOException {
        InvoiceService factura = servicioDeFactura();

        String pagada = factura.renderHtml(pedido(OrderStatus.PAID), "es", "https://pagos.example.com/f/1");
        String pendiente = factura.renderHtml(pedido(OrderStatus.PENDING), "es", "https://pagos.example.com/f/1");

        assertThat(pagada).contains(ColorDeCorreo.PAGADA_FONDO.hex()).contains(ColorDeCorreo.PAGADA_TEXTO.hex());
        assertThat(pendiente).contains(ColorDeCorreo.PENDIENTE_FONDO.hex())
                .contains(ColorDeCorreo.PENDIENTE_TEXTO.hex());
        verificar(pagada);
        escribirVista("invoice-pagada", pagada);
        escribirVista("invoice-pendiente", pendiente);
    }

    @Test
    void elPdfDeLaFacturaPintaElLienzoDeBlancoYElEmailDelFondoDeLaWeb() {
        InvoiceService factura = servicioDeFactura();

        String email = factura.renderHtml(pedido(OrderStatus.PAID), "es", "https://pagos.example.com/f/1");

        assertThat(email).contains("background:" + ColorDeCorreo.FONDO.hex() + ";padding:28px 12px");
    }

    @Test
    void paginaDeBajaDeLaCampana() throws IOException {
        String html = PlantillaDeCorreo.renderizar(motor, "pages/unsubscribe-result",
                Map.of("lang", "es", "title", "Te has dado de baja", "message", "No recibirás más correos.",
                        "actionUrl", "https://nx036.com", "actionLabel", "Volver a la tienda"));
        // Es una página, no un correo: el logo va en SVG y no por CID.
        assertThat(html).doesNotContain("${").doesNotContainPattern(" th:[a-z]+=").doesNotContain("cid:");
        assertThat(html).contains("<svg").contains("stroke=\"" + PRIMARIO + "\"").contains("fill=\"" + PRIMARIO + "\"");
        escribirVista("pagina-de-baja", html);
    }

    // -----------------------------------------------------------------------------------------------

    private String comprobar(String plantilla, Map<String, Object> variables) throws IOException {
        return comprobar(plantilla, plantilla, variables);
    }

    /** {@code vista} es el nombre del fichero de {@code target/correos}: una plantilla puede tener varias. */
    private String comprobar(String vista, String plantilla, Map<String, Object> variables) throws IOException {
        String html = PlantillaDeCorreo.renderizar(motor, "emails/" + plantilla, variables);
        verificar(html);
        escribirVista(vista, html);
        return html;
    }

    private static void verificar(String html) {
        assertThat(html).as("el logo viaja por CID").contains("cid:circle-nodes").doesNotContain("http://localhost");
        // Una expresión o un atributo de Thymeleaf que sobrevive al render es un fragmento mal enlazado.
        assertThat(html).doesNotContain("${").doesNotContain("~{").doesNotContainPattern(" th:[a-z]+=");
        assertThat(html).as("declara solo claro, para que el modo oscuro del cliente no invierta a medias")
                .contains("color-scheme");
        assertThat(html).as("lleva el color primario del tema").contains(PRIMARIO);
        assertThat(html.stripLeading().toLowerCase()).startsWith("<!doctype html>");
    }

    private static InvoiceService servicioDeFactura() {
        CurrencyRateService currency = mock(CurrencyRateService.class);
        lenient().when(currency.usdTo(any(BigDecimal.class), anyString()))
                .thenAnswer(i -> i.<BigDecimal>getArgument(0));
        lenient().when(currency.decimalsOf(anyString())).thenReturn(2);
        lenient().when(currency.formatDisplay(any(), anyString()))
                .thenAnswer(i -> i.getArgument(0) + " " + i.getArgument(1));
        InvoiceService servicio = new InvoiceService(motor, currency, mock(EuComplianceService.class),
                new OrderAmounts(currency), mock(PaymentJpaRepositoryAdapter.class), mock(ProductRepository.class),
                mock(ProductVariantRepository.class), mock(ObjectStorageService.class), mock(OrderChargeService.class),
                mock(EtiquetaDeVariante.class), mock(CountryTaxService.class));
        ReflectionTestUtils.setField(servicio, "issuerLegalName", "NX036 Ltd");
        ReflectionTestUtils.setField(servicio, "issuerTaxId", "IE1234567T");
        ReflectionTestUtils.setField(servicio, "issuerEmail", "facturacion@example.com");
        return servicio;
    }

    private static Order pedido(OrderStatus estado) {
        return Order.builder().orderNumber("NX-100").currency("EUR").status(estado).shippingCents(500).taxCents(210)
                .items(List.of(OrderItem.builder().unitPriceCents(4000).quantity(2).titleSnapshot("Blazer de mujer")
                        .skuSnapshot("SKU-1").build()))
                .shippingCountry("ES").placedAt(Instant.parse("2026-11-19T10:30:00Z")).build();
    }

    /** Escribe la vista previa. Los CID se cambian por la ruta del PNG empaquetado, solo en esta copia. */
    private static void escribirVista(String nombre, String html) throws IOException {
        Path iconos = SALIDA.resolve("email-icons");
        Files.createDirectories(iconos);
        try (var origen = Files.list(Path.of("src/main/resources/email-icons"))) {
            for (Path png : origen.toList()) {
                Files.copy(png, iconos.resolve(png.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        String visible = html.replaceAll("cid:([a-z0-9-]+)", "email-icons/$1.png");
        Files.writeString(SALIDA.resolve(nombre + ".html"), visible, StandardCharsets.UTF_8);
    }
}
