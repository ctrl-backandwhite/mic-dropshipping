package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.common.domain.enums.EmailNote;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.messaging.domain.enums.InvoiceLabel;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.orders.application.service.InvoiceService;
import com.nx036.dropshipping.orders.application.service.InvoiceService.PlanInvoiceData;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.partners.application.service.SubscriptionNotificationService;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionEmailLabel;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailSendException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * Certificación del CONTENIDO de los correos del ciclo de vida del pedido: pedido registrado, factura
 * de pago confirmado (con sus importes al céntimo y sus fotos incrustadas), envío y seguimiento,
 * reembolso y cancelación, más la factura del plan que viaja como PDF adjunto.
 *
 * <p>Los pedidos se construyen a mano (modelo de dominio) en vez de recorrer un checkout completo:
 * lo que se está certificando es lo que dice el correo, y así cada importe del cuerpo se puede
 * contrastar contra una cuenta hecha a mano, sin que la aritmética del carrito se cuele en la prueba.
 * Todo lo demás —modelo de la factura, plantillas, cola de salida y composición MIME— es el de
 * producción.
 */
@Tag("messaging")
@Tag("orders")
@Tag("partners")
class EmailOrderContentIT extends EmailITSupport {

    /** Divisa USD: sin filas de tipos de cambio en la base, la factura se emite y formatea en en-US. */
    private static final String CLIENT = "cliente@example.com";

    /** Número de pedido distinto en cada caso, para que ninguna aserción case por casualidad con otro. */
    private static final AtomicInteger NUMBERING = new AtomicInteger(100000);

    @Autowired
    private OrderEmailService orderEmailService;

    @Autowired
    private InvoiceService invoiceService;

    @Autowired
    private SubscriptionNotificationService subscriptionNotifications;

    @Autowired
    private UserUseCase userUseCase;

    /* ==================================================================================
     * Pedido registrado / factura
     * ================================================================================== */

    @Test
    @DisplayName("el correo de pedido registrado lleva el número de pedido y el enlace a su ficha")
    void registeredOrderCarriesItsNumberAndLink() {
        Order order = orderWithOneLine();

        orderEmailService.placedAwaitingPayment(order, CLIENT, "es");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);
        assertThat(subjectOf(message)).isEqualTo(OrderEmailLabel.PLACED_TITLE.of("es"));
        assertThat(html).contains(order.getOrderNumber()).contains(OrderEmailLabel.CTA_VIEW_ORDER.of("es"))
                .contains("http://localhost:3003/orders/" + order.getId()).contains(EmailNote.AUTOMATIC.of("es"));
    }

    /**
     * Cuenta hecha a mano (dos líneas):
     * <pre>
     *   19,99 × 2 = 39,98      5,50 × 3 = 16,50      subtotal = 56,48
     *   + envío 4,99 + IVA 12,90 − descuento 0,00  →  total = 74,37
     *   IVA sobre base (56,48 + 4,99 = 61,47) = 20,98 % → se muestra redondeado al 21 %
     * </pre>
     */
    @Test
    @DisplayName("la factura del pago confirmado cuadra al céntimo: líneas, subtotal, envío, IVA y total")
    void theInvoiceBalancesToTheCent() {
        Order order = pedido(item("Vestido de lino", "SKU-LIN-1", "Azul / M", 1999, 2),
                item("Cinturón de piel", "SKU-CIN-9", "Negro", 550, 3));
        order.setShippingCents(499);
        order.setTaxCents(1290);
        order.setDiscountCents(0);

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);

        assertThat(subjectOf(message)).isEqualTo("Factura " + order.getOrderNumber());
        assertThat(html).contains(order.getOrderNumber())
                // líneas
                .contains("Vestido de lino").contains("SKU-LIN-1").contains("Azul / M").contains("$19.99")
                .contains("$39.98").contains("Cinturón de piel").contains("SKU-CIN-9").contains("$5.50")
                .contains("$16.50")
                // totales
                .contains("$56.48").contains("$4.99").contains("$12.90").contains("$74.37").contains("IVA (21%)")
                // método de pago traducido, no el código crudo
                .contains("Tarjeta").doesNotContain(">CARD<");
        assertThat(html).contains(InvoiceLabel.PAID.of("es"));
        // La factura sale del remitente de facturación, no del no-reply genérico.
        assertThat(senderOf(message)).contains("noreply@nexadrop.local");
    }

    @Test
    @DisplayName("un pedido de UNA sola línea sale completo y sin filas de más")
    void orderWithASingleLine() {
        Order order = pedido(item("Lámpara de mesa", "SKU-LAM-1", "", 2500, 1));
        order.setShippingCents(0);
        order.setTaxCents(0);

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "WALLET");
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        assertThat(html).contains("Lámpara de mesa").contains("$25.00");
        assertThat(timesItAppears(html, "SKU-LAM-1")).isEqualTo(1);
        assertThat(html).contains("Billetera");
    }

    @Test
    @DisplayName("un pedido de MUCHAS líneas las lleva todas, cada una con su importe")
    void orderWithManyLines() {
        List<OrderItem> lineas = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            lineas.add(item("Artículo " + i, "SKU-" + i, "", 100 * i, i));
        }
        Order order = pedido(lineas.toArray(new OrderItem[0]));

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        // 1×1,00 + 2×2,00 + … + 8×8,00 = 204,00
        for (int i = 1; i <= 8; i++) {
            assertThat(html).as("falta la línea %d", i).contains("Artículo " + i).contains("SKU-" + i);
        }
        assertThat(html).contains("$204.00");
    }

    @Test
    @DisplayName("un importe de cero se escribe como cero, no en blanco ni como 'null'")
    void zeroAmount() {
        Order order = pedido(item("Muestra gratuita", "SKU-FREE", "", 0, 1));
        order.setShippingCents(0);
        order.setTaxCents(0);

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "WALLET");
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        assertThat(html).contains("$0.00").contains("IVA (0%)").doesNotContain("null");
    }

    @Test
    @DisplayName("un importe muy grande se escribe con sus separadores de miles y sin perder céntimos")
    void veryLargeAmount() {
        // 1.234.567.890 céntimos = 12.345.678,90 USD (cabe en el int de céntimos del pedido).
        Order order = pedido(item("Contenedor completo", "SKU-BIG", "", 1_234_567_890, 1));
        order.setShippingCents(0);
        order.setTaxCents(0);

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        assertThat(html).contains("$12,345,678.90");
    }

    /**
     * Cuando el pedido YA se cobró, la factura tiene que decir lo que se cobró de verdad, no lo que
     * costaría hoy. Cuenta hecha a mano:
     * <pre>
     *   pedido: 19,99 × 2 = 39,98 + envío 4,99 + IVA 12,90 = 57,87
     *   cobrado (liquidación del pago): 55,00  →  factor = 55,00 / 57,87 = 0,9504060826
     *   subtotal = 39,98 × factor = 37,997… → 38,00      envío = 4,99 × factor = 4,742… → 4,74
     *   IVA = resto = 55,00 − 38,00 − 4,74 = 12,26       38,00 + 4,74 + 12,26 = 55,00 exacto
     * </pre>
     */
    @Test
    @DisplayName("si el pedido ya se cobró, la factura dice EXACTAMENTE lo cobrado y el desglose sigue sumando")
    void theInvoiceSaysExactlyWhatWasCharged() {
        Order order = pedido(item("Vestido de lino", "SKU-LIN-1", "Azul / M", 1999, 2));
        order.setShippingCents(499);
        order.setTaxCents(1290);
        recordCharge(order.getId(), "USD", "55.0000");

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD", "USD");
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        assertThat(html).contains("$55.00").contains("$38.00").contains("$4.74").contains("$12.26")
                .doesNotContain("$57.87");
    }

    /* ==================================================================================
     * Imágenes de producto: dentro del mensaje (CID), nunca por URL
     * ================================================================================== */

    @Test
    @DisplayName("las fotos de la factura viajan DENTRO del correo (cid:), no como URL del storage")
    void invoicePhotosAreEmbeddedByCid() {
        String urlEnElBucket = "http://localhost:9000/test/productos/vestido.png";
        when(objectStorage.bytesFromPublicUrl(anyString())).thenReturn(testPng(400));

        OrderItem linea = item("Vestido de lino", "SKU-LIN-1", "Azul / M", 1999, 1);
        linea.setImageUrlSnapshot(urlEnElBucket);
        Order order = pedido(linea);

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);

        // El HTML apunta al adjunto, NUNCA a la URL del bucket: localhost es inalcanzable para el
        // proveedor de correo del destinatario y Outlook/Apple Mail bloquean las imágenes remotas.
        assertThat(html).contains("src=\"cid:invitem-0\"").doesNotContain(urlEnElBucket);

        Part photo = partWithCid(message, "invitem-0");
        assertThat(photo).as("la foto de la línea tiene que viajar dentro del mensaje").isNotNull();
        assertThat(mimeTypeOf(photo)).containsIgnoringCase("image/jpeg");
        assertThat(dispositionOf(photo)).isEqualToIgnoringCase(Part.INLINE);
        // A una imagen incrustada la identifica su Content-ID (es lo que referencia el <img>), no el
        // nombre de fichero: Spring nombra "inline" todas las que se adjuntan desde memoria.
        assertThat(nameOf(photo)).isEqualTo("inline");
        assertThat(bytesDe(photo)).as("el adjunto no puede ir vacío").isNotEmpty();

        // El icono del encabezado también va incrustado (los data-URI los bloquea Gmail).
        Part icon = partWithCid(message, "circle-check");
        assertThat(icon).isNotNull();
        assertThat(mimeTypeOf(icon)).containsIgnoringCase("image/png");
        assertThat(dispositionOf(icon)).isEqualToIgnoringCase(Part.INLINE);
        assertThat(bytesDe(icon)).isNotEmpty();
    }

    @Test
    @DisplayName("un producto SIN imagen no rompe el correo ni deja un hueco de imagen rota")
    void productWithoutImageDoesNotBreakTheEmail() {
        OrderItem linea = item("Producto sin foto", "SKU-NOIMG", "", 1000, 1);
        linea.setImageUrlSnapshot(null);
        Order order = pedido(linea);

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);
        assertThat(html).contains("Producto sin foto").contains("$10.00").doesNotContain("cid:invitem-")
                .doesNotContain("src=\"\"");
        assertThat(partWithCid(message, "invitem-0")).isNull();
    }

    @Test
    @DisplayName("si la foto no está en el bucket, el correo sale igual (sin la imagen) en vez de no salir")
    void unfindablePhotoDoesNotStopTheSending() {
        // El doble devuelve "no hay bytes": es lo que ocurre con una URL externa (alicdn) o una clave
        // borrada del bucket al re-espejar el catálogo.
        when(objectStorage.bytesFromPublicUrl(anyString())).thenReturn(new byte[0]);
        OrderItem linea = item("Producto con foto perdida", "SKU-LOST", "", 1000, 1);
        linea.setImageUrlSnapshot("http://localhost:9000/test/productos/borrada.png");

        orderEmailService.paymentConfirmed(pedido(linea), CLIENT, "es", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        assertThat(htmlBody(message)).contains("Producto con foto perdida");
        assertThat(partWithCid(message, "invitem-0")).isNull();
    }

    /* ==================================================================================
     * Envío, seguimiento, entrega
     * ================================================================================== */

    @Test
    @DisplayName("el correo de envío lleva el número de seguimiento y el transportista")
    void shipmentEmailWithTracking() {
        Order order = orderWithOneLine();
        order.setTrackingNumber("YT2612345678901234");
        order.setCarrier("YunExpress");

        orderEmailService.shipped(order, CLIENT, "es", false);
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);
        assertThat(subjectOf(message)).isEqualTo(OrderEmailLabel.SHIPPED_TITLE.of("es"));
        assertThat(html).contains(order.getOrderNumber()).contains(OrderEmailLabel.TRACKING_NUMBER.of("es"))
                .contains("YT2612345678901234").contains("YunExpress").contains(OrderEmailLabel.CTA_TRACK.of("es"));
    }

    @Test
    @DisplayName("el aviso de fase sale con el texto propio de la fase, en el idioma del usuario, y el aviso DDU")
    void shipmentPhaseEmail() {
        Order order = orderWithOneLine();
        order.setTrackingNumber("YT2699999999999999");

        orderEmailService.shipmentPhase(order, CLIENT, "en", ShipmentPhase.EN_REPARTO, "YT2699999999999999", null,
                true);
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);
        assertThat(subjectOf(message)).isEqualTo(ShipmentPhaseMessage.OUT_FOR_DELIVERY.title("en"));
        assertThat(html).contains("the courier is bringing it to your address").contains("YT2699999999999999")
                .contains("import taxes are paid when you receive");
    }

    @Test
    @DisplayName("un envío sin número de seguimiento no deja el hueco del número a medias")
    void shipmentWithoutTrackingNumber() {
        Order order = orderWithOneLine();
        order.setTrackingNumber(null);

        orderEmailService.shipped(order, CLIENT, "es", false);
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        assertThat(html).contains(order.getOrderNumber()).doesNotContain(OrderEmailLabel.TRACKING_NUMBER.of("es"))
                .doesNotContain("null");
    }

    @Test
    @DisplayName("el correo de entrega avisa con el número de pedido")
    void deliveryEmail() {
        Order order = orderWithOneLine();

        orderEmailService.delivered(order, CLIENT, "es");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        assertThat(subjectOf(message)).isEqualTo(OrderEmailLabel.DELIVERED_TITLE.of("es"));
        assertThat(htmlBody(message)).contains(order.getOrderNumber());
    }

    /* ==================================================================================
     * Reembolso y cancelación
     * ================================================================================== */

    @Test
    @DisplayName("el reembolso detalla pedido, importe exacto, artículos y destino (tarjeta original)")
    void originalMethodRefundEmail() {
        Order order = pedido(item("Vestido de lino", "SKU-LIN-1", "Azul / M", 1999, 2),
                item("Cinturón de piel", "SKU-CIN-9", "Negro", 550, 3));
        order.setShippingCents(499);
        order.setTaxCents(1290);

        orderEmailService.refunded(order, CLIENT, "es", false, "USD", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);
        assertThat(subjectOf(message)).isEqualTo(OrderEmailLabel.REFUNDED_TITLE.of("es"));
        assertThat(html).contains(order.getOrderNumber()).contains(OrderEmailLabel.REFUND_L_AMOUNT.of("es"))
                // Se devuelve EXACTAMENTE lo cobrado: el total de la factura, al céntimo.
                .contains("$74.37").contains(OrderEmailLabel.REFUND_L_ITEMS.of("es"))
                .contains(OrderEmailLabel.REFUND_L_DEST.of("es")).contains(OrderEmailLabel.REFUND_DEST_CARD.of("es"));
    }

    /**
     * La cancelación no tiene correo propio: se avisa con el de reembolso, acreditado al saldo y fechado
     * en el momento de la cancelación. Esta prueba fija ese comportamiento.
     */
    @Test
    @DisplayName("al cancelar, el aviso es el de reembolso: destino billetera y fecha de la cancelación")
    void cancellationEmailWithRefundToBalance() {
        Order order = orderWithOneLine();
        order.setStatus(OrderStatus.CANCELLED);
        Instant cancelled = Instant.parse("2026-08-14T09:30:00Z");
        order.setCancelledAt(cancelled);

        orderEmailService.refunded(order, CLIENT, "es", true, "USD", "WALLET");
        dispatchQueue();

        String html = htmlBody(onlyEmailFor(CLIENT));
        assertThat(html).contains(order.getOrderNumber()).contains(OrderEmailLabel.REFUND_DEST_WALLET.of("es"))
                .contains(OrderEmailLabel.REFUND_L_DATE.of("es")).contains(invoiceService.formatDate(cancelled));
    }

    /* ==================================================================================
     * Languages
     * ================================================================================== */

    @ParameterizedTest(name = "idioma {0}")
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    @DisplayName("la factura se emite en el idioma del usuario y sin claves de traducción crudas")
    void theInvoiceComesInTheUserLanguage(String language) {
        Order order = pedido(item("Vestido de lino", "SKU-LIN-1", "", 1999, 1));

        orderEmailService.paymentConfirmed(order, CLIENT, language, "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        String html = htmlBody(message);
        assertThat(subjectOf(message)).isEqualTo(InvoiceLabel.INVOICE.of(language) + " " + order.getOrderNumber());
        assertThat(html).contains(InvoiceLabel.TITLE_PAID.of(language)).contains(InvoiceLabel.DESCRIPTION.of(language))
                .contains(InvoiceLabel.TOTAL.of(language))
                .contains(comoSeVeEnElHtml(InvoiceLabel.CTA_VIEW.of(language)));
        assertThat(html).doesNotContain("${").doesNotContain("th:text");
        assertThat(html.matches("(?s).*\\b(email|order|invoice)\\.[a-z]+\\.[a-z.]+\\b.*"))
                .as("el cuerpo no puede llevar claves de traducción sin resolver").isFalse();
    }

    @Test
    @DisplayName("el chino de la factura llega intacto por el cable (asunto y cuerpo)")
    void chineseDoesNotBreakWhenSerializingTheMessage() {
        Order order = pedido(item("亚麻连衣裙", "SKU-ZH-1", "蓝色 / M", 1999, 1));
        order.setShippingFullName("张伟");

        orderEmailService.paymentConfirmed(order, CLIENT, "zh", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        assertThat(subjectOf(message)).isEqualTo("发票 " + order.getOrderNumber());
        assertThat(htmlBody(message)).contains("亚麻连衣裙").contains("蓝色 / M").contains("张伟");
    }

    /* ==================================================================================
     * Factura del plan: PDF adjunto
     * ================================================================================== */

    @Test
    @DisplayName("el correo del plan lleva la factura ADJUNTA en PDF, con su nombre y su tipo")
    void thePlanEmailCarriesTheInvoiceAttachedAsPdf() {
        String email = "plan-" + UUID.randomUUID() + "@example.com";
        User user = userUseCase.register(User.builder().email(email).language("es").displayName("Cliente Plan").build(),
                "Segura123!");
        byte[] pdf = invoiceService.renderPlanInvoicePdf(new PlanInvoiceData("NX-PLAN-0001", "EUR", 2500L, 525L, 3025L,
                "Plan Starter", null, null, null, "Cliente Plan", email, true, null), "es");

        subscriptionNotifications.planActivated(user.getId(), "starter", Instant.now(), false, pdf,
                "factura-NX-PLAN-0001.pdf");
        dispatchQueue();

        // El alta manda su correo de confirmación; el del plan es el segundo.
        List<MimeMessage> itsOwnOnes = emailsFor(email);
        assertThat(itsOwnOnes).hasSize(2);
        MimeMessage message = itsOwnOnes.get(1);

        assertThat(subjectOf(message)).isEqualTo(SubscriptionEmailLabel.SUBJECT.of("es"));
        assertThat(htmlBody(message)).contains(SubscriptionEmailLabel.TITLE.of("es"));

        List<Part> attachments = attachedFiles(message);
        assertThat(attachments).as("la factura del plan tiene que viajar adjunta").hasSize(1);
        Part invoice = attachments.get(0);
        assertThat(nameOf(invoice)).isEqualTo("factura-NX-PLAN-0001.pdf");
        assertThat(mimeTypeOf(invoice)).containsIgnoringCase("application/pdf");
        byte[] attachment = bytesDe(invoice);
        assertThat(attachment).isNotEmpty().hasSize(pdf.length);
        assertThat(new String(attachment, 0, 5, StandardCharsets.ISO_8859_1))
                .as("los bytes adjuntos tienen que ser un PDF de verdad").isEqualTo("%PDF-");
    }

    /**
     * Contrato ACTUAL de la factura del pedido (desde el 19-nov-2026): viaja en el CUERPO del correo (con
     * sus fotos incrustadas y un botón a la web) Y adjunta el PDF {@code factura-{pedido}.pdf}.
     */
    @Test
    @DisplayName("la factura del pedido va en el cuerpo con enlace de descarga y ADJUNTA en PDF")
    void theOrderInvoiceGoesInTheBodyAndAttachedAsPdf() {
        Order order = orderWithOneLine();

        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        MimeMessage message = onlyEmailFor(CLIENT);
        assertThat(htmlBody(message)).contains(InvoiceLabel.INVOICE.of("es"))
                .contains(comoSeVeEnElHtml(InvoiceLabel.CTA_VIEW.of("es")))
                .contains("http://localhost:3003/orders/" + order.getId());
        List<Part> attachments = attachedFiles(message);
        assertThat(attachments).hasSize(1);
        assertThat(nameOf(attachments.get(0))).isEqualTo("factura-" + order.getOrderNumber() + ".pdf");
        assertThat(mimeTypeOf(attachments.get(0))).containsIgnoringCase("application/pdf");
        assertThat(new String(bytesDe(attachments.get(0)), 0, 4, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF");
    }

    /* ==================================================================================
     * Robustez
     * ================================================================================== */

    @Test
    @DisplayName("si el SMTP falla, el correo del pedido no se pierde: queda pendiente y no revienta el flujo")
    void anSmtpFailureDoesNotInterruptTheOrderFlow() {
        doThrow(new MailSendException("451 4.7.1 Ratelimit exceeded, try again later")).when(mailSender)
                .send(any(MimeMessage.class));
        Order order = orderWithOneLine();

        // No puede propagar: el pago ya está cobrado y el pedido no puede quedarse a medias por un correo.
        orderEmailService.paymentConfirmed(order, CLIENT, "es", "CARD");
        dispatchQueue();

        assertThat(emailStatus(CLIENT)).isEqualTo("PENDING");
        assertThat(pendingNextAttempt(CLIENT))
                .as("un rate-limit es temporal: hay que reintentar más tarde, no descartar el correo").isTrue();
    }

    @Test
    @DisplayName("sin dirección de correo no se encola nada (el pedido sigue su curso)")
    void withoutAddressNothingIsQueued() {
        orderEmailService.paymentConfirmed(orderWithOneLine(), null, "es", "CARD");
        orderEmailService.shipped(orderWithOneLine(), "  ", "es", false);
        dispatchQueue();

        assertThat(sentEmails()).isEmpty();
        assertThat(queuedEmails()).isZero();
    }

    /* ==================================================================================
     * Utilidades del caso de prueba
     * ================================================================================== */

    private Order orderWithOneLine() {
        return pedido(item("Vestido de lino", "SKU-LIN-1", "Azul / M", 1999, 1));
    }

    /** Pedido pagado, en USD, con las líneas indicadas y los totales coherentes con ellas. */
    private Order pedido(OrderItem... lineas) {
        int subtotal = 0;
        for (OrderItem linea : lineas) {
            subtotal += linea.getLineTotalCents();
        }
        return Order.builder().id(UUID.randomUUID()).orderNumber("NX-" + NUMBERING.incrementAndGet())
                .status(OrderStatus.PAID).currency("USD").items(new ArrayList<>(List.of(lineas)))
                .subtotalCents(subtotal).shippingCents(0).taxCents(0).discountCents(0).totalCents(subtotal)
                .placedAt(Instant.parse("2026-08-14T08:00:00Z")).shippingFullName("Ana López").shippingEmail(CLIENT)
                .shippingLine1("Calle Mayor 1").shippingCity("Madrid").shippingPostalCode("28001").shippingCountry("ES")
                .build();
    }

    /**
     * Deja constancia de un cobro satisfactorio del pedido. Se escribe por SQL porque lo que se prueba es
     * la factura, no la pasarela: lo único que necesita el modelo de la factura es que exista un pago
     * SUCCEEDED con su importe liquidado.
     */
    private void recordCharge(UUID orderId, String currency, String settledAmount) {
        UUID payer = userUseCase
                .register(User.builder().email("pagador-" + UUID.randomUUID() + "@example.com").language("es").build(),
                        "Segura123!")
                .getId();
        jdbcTemplate.update("INSERT INTO payment (id, user_id, order_id, purpose, method, status,"
                + " amount_usd_cents, settlement_currency, settlement_amount, created_at, updated_at)"
                + " VALUES (?, ?, ?, 'ORDER_PAYMENT', 'CARD', 'SUCCEEDED', ?, ?, CAST(? AS NUMERIC), now(), now())",
                UUID.randomUUID(), payer, orderId, 5787L, currency, settledAmount);
    }

    private static OrderItem item(String titulo, String sku, String variant, int unitPrice, int quantity) {
        return OrderItem.builder().id(UUID.randomUUID()).titleSnapshot(titulo).skuSnapshot(sku).variantName(variant)
                .unitPriceCents(unitPrice).quantity(quantity).lineTotalCents(unitPrice * quantity).build();
    }

    private static int timesItAppears(String text, String fragment) {
        int times = 0;
        int from = text.indexOf(fragment);
        while (from >= 0) {
            times++;
            from = text.indexOf(fragment, from + fragment.length());
        }
        return times;
    }

    private String emailStatus(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM outbound_email WHERE to_address = ? ORDER BY created_at DESC LIMIT 1", String.class,
                email);
    }

    private boolean pendingNextAttempt(String email) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM outbound_email WHERE to_address = ? AND next_attempt_at > now()", Integer.class,
                email);
        return n != null && n > 0;
    }

    private int queuedEmails() {
        Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM outbound_email", Integer.class);
        return n == null ? 0 : n;
    }
}
