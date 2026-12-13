package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.application.service.CountryTaxService;
import com.nexaplatform.dropshipping.application.service.EtiquetaDeVariante;
import com.nexaplatform.dropshipping.application.service.EuComplianceService;
import com.nexaplatform.dropshipping.application.service.GuiasDelPedido;
import com.nexaplatform.dropshipping.application.service.InvoiceService;
import com.nexaplatform.dropshipping.application.service.OrderAmounts;
import com.nexaplatform.dropshipping.application.service.OrderChargeService;
import com.nexaplatform.dropshipping.application.service.OrderEmailService;
import com.nexaplatform.dropshipping.domain.enums.InvoiceLabel;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.storage.ObjectStorageService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OutboundEmailEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OutboundEmailRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductVariantRepository;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La factura de un pedido cancelado o reembolsado SIGUE EXISTIENDO, anulada, y los correos de pago y de
 * reembolso la llevan adjunta en PDF.
 *
 * <p>Va con el motor Thymeleaf y la plantilla REALES y con el PDF real: lo que puede romperse en silencio
 * es la plantilla (una insignia que vuelve a decir «Pendiente») y el adjunto (un correo que sale sin él).
 * El render de PDF es caro, así que se hace UNA vez por estado y no en cada prueba.
 */
class InvoiceAnuladaYCorreosTest {

    private static final UUID ORDER_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final Instant CANCELADO = Instant.parse("2026-11-19T10:30:00Z");

    private static SpringTemplateEngine engine;

    private OrderChargeService charges;
    private InvoiceService invoices;

    @BeforeAll
    static void motor() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
    }

    @BeforeEach
    void setUp() {
        CurrencyRateService currency = mock(CurrencyRateService.class);
        lenient().when(currency.usdTo(any(BigDecimal.class), anyString()))
                .thenAnswer(i -> i.<BigDecimal>getArgument(0));
        lenient().when(currency.decimalsOf(anyString())).thenReturn(2);
        lenient().when(currency.formatDisplay(any(), anyString()))
                .thenAnswer(i -> i.getArgument(0) + " " + i.getArgument(1));
        charges = mock(OrderChargeService.class);
        invoices = new InvoiceService(engine, currency, mock(EuComplianceService.class), new OrderAmounts(currency),
                mock(PaymentJpaRepositoryAdapter.class), mock(ProductRepository.class),
                mock(ProductVariantRepository.class), mock(ObjectStorageService.class), charges,
                mock(EtiquetaDeVariante.class), mock(CountryTaxService.class));
    }

    private static Order pedido(OrderStatus estado) {
        return Order.builder().id(ORDER_ID).orderNumber("NX-100").currency("EUR").status(estado).shippingCents(500)
                .taxCents(210)
                .items(List.of(OrderItem.builder().unitPriceCents(4000).quantity(2).titleSnapshot("Blazer de mujer")
                        .skuSnapshot("SKU-1").imageUrlSnapshot("http://storage/blazer.jpg").build()))
                .shippingCountry("ES").placedAt(Instant.parse("2026-11-10T10:00:00Z")).cancelledAt(CANCELADO).build();
    }

    private void cobradoCon(String destino, Instant reembolsado) {
        when(charges.findCharge(ORDER_ID)).thenReturn(Optional.of(new OrderChargeService.Charge(destino, reembolsado)));
    }

    // ───────────────────────── insignia y línea de reembolso ─────────────────────────

    @Test
    void cancelledOrderInvoiceSaysCancelledWithRefundLine() {
        cobradoCon("CARD", null);

        Map<String, Object> m = invoices.model(pedido(OrderStatus.CANCELLED), "es", null);
        String html = invoices.renderHtml(pedido(OrderStatus.CANCELLED), "es", null);

        assertThat(m).containsEntry("statusLabel", "Cancelada").containsEntry("statusTone", "void");
        assertThat((String) m.get("refundLine")).startsWith("Reembolsado el 19/11/2026").contains("Tarjeta")
                .contains("EUR");
        assertThat(html).contains("Cancelada").doesNotContain("Pendiente").contains("Reembolsado el 19/11/2026");
        // El número NO cambia: es el mismo documento, anulado.
        assertThat(m).containsEntry("orderNumber", "NX-100");
    }

    @Test
    void refundedOrderInvoiceSaysRefundedAndDestinationFollowsTheCharge() {
        cobradoCon("PAYPAL", null);

        Map<String, Object> m = invoices.model(pedido(OrderStatus.REFUNDED), "en", null);

        assertThat(m).containsEntry("statusLabel", "Refunded").containsEntry("statusTone", "void");
        assertThat((String) m.get("refundLine")).startsWith("Refunded on 19/11/2026").contains("PayPal");
    }

    @Test
    void walletRefundNamesTheWallet() {
        cobradoCon("WALLET", null);

        assertThat((String) invoices.model(pedido(OrderStatus.CANCELLED), "es", null).get("refundLine"))
                .contains("Billetera");
    }

    @Test
    void refundDateFallsBackToTheRefundedPaymentWhenTheOrderHasNoCancelledAt() {
        cobradoCon("CARD", Instant.parse("2026-11-20T09:00:00Z"));
        Order o = pedido(OrderStatus.REFUNDED);
        o.setCancelledAt(null);

        assertThat((String) invoices.model(o, "es", null).get("refundLine")).contains("20/11/2026");
    }

    @Test
    void cancelledOrderThatWasNeverChargedHasNoRefundLine() {
        when(charges.findCharge(ORDER_ID)).thenReturn(Optional.empty());

        Map<String, Object> m = invoices.model(pedido(OrderStatus.CANCELLED), "es", null);

        assertThat(m).containsEntry("statusLabel", "Cancelada").containsEntry("refundLine", null);
        assertThat(invoices.renderHtml(pedido(OrderStatus.CANCELLED), "es", null)).doesNotContain("Reembolsado el");
    }

    @Test
    void paidAndPendingInvoicesStayAsTheyWere() {
        Map<String, Object> pagada = invoices.model(pedido(OrderStatus.PAID), "es", null);
        Map<String, Object> pendiente = invoices.model(pedido(OrderStatus.AWAITING_PAYMENT), "es", null);

        assertThat(pagada).containsEntry("statusLabel", "Pagada").containsEntry("statusTone", "paid")
                .containsEntry("refundLine", null);
        assertThat(pendiente).containsEntry("statusLabel", "Pendiente").containsEntry("statusTone", "pending")
                .containsEntry("refundLine", null);
        Mockito.verifyNoInteractions(charges);
    }

    @Test
    void forwardedOrderIsStampedAsPaid() {
        // Antes FORWARDED no estaba entre los estados «pagados» y su factura decía Pendiente.
        assertThat(invoices.model(pedido(OrderStatus.FORWARDED), "es", null)).containsEntry("statusLabel", "Pagada");
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    void theNewLabelsExistInAllEightLanguages(String lang) {
        assertThat(InvoiceLabel.CANCELLED.of(lang)).isNotBlank();
        assertThat(InvoiceLabel.REFUNDED.of(lang)).isNotBlank();
        assertThat(InvoiceLabel.REFUND_LINE.of(lang)).contains("{date}").contains("{amount}").contains("{destination}");
    }

    // ───────────────────────── PDF y correos ─────────────────────────

    private static String texto(byte[] pdf) throws IOException {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    @Test
    void thePdfOfACancelledOrderIsAValidPdfSayingCancelled() throws IOException {
        cobradoCon("CARD", null);

        byte[] pdf = invoices.renderPdf(pedido(OrderStatus.CANCELLED), "es", "EUR");

        assertThat(new String(pdf, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        assertThat(texto(pdf)).containsIgnoringCase("Cancelada").contains("Reembolsado el 19/11/2026");
    }

    private OrderEmailService emailService(EmailQueueService queue) {
        OrderEmailService service = new OrderEmailService(queue, invoices, mock(GuiasDelPedido.class));
        ReflectionTestUtils.setField(service, "baseUrl", "https://pre.nx036.com");
        return service;
    }

    private EmailQueueService cola(OutboundEmailRepository repo) {
        when(repo.save(any(OutboundEmailEntity.class))).thenAnswer(i -> i.getArgument(0));
        return new EmailQueueService(repo, mock(JavaMailSender.class), engine, mock(ObjectStorageService.class),
                new ObjectMapper());
    }

    @Test
    void thePaymentEmailCarriesTheInvoicePdfAsPaid() throws IOException {
        OutboundEmailRepository repo = mock(OutboundEmailRepository.class);
        OrderEmailService service = emailService(cola(repo));

        service.paymentConfirmed(pedido(OrderStatus.PAID), "buyer@x.com", "es", "CARD", "EUR");

        OutboundEmailEntity enviado = guardado(repo);
        assertThat(enviado.getAttachmentFilename()).isEqualTo("factura-NX-100.pdf");
        assertThat(new String(enviado.getAttachmentBytes(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        assertThat(texto(enviado.getAttachmentBytes())).containsIgnoringCase("Pagada");
        // Las fotos inline del cuerpo se conservan junto al adjunto.
        assertThat(enviado.getInlineImages()).contains("http://storage/blazer.jpg");
    }

    @Test
    void theRefundEmailCarriesTheSameInvoiceAlreadyCancelled() throws IOException {
        cobradoCon("CARD", null);
        OutboundEmailRepository repo = mock(OutboundEmailRepository.class);
        OrderEmailService service = emailService(cola(repo));

        service.refunded(pedido(OrderStatus.CANCELLED), "buyer@x.com", "es", false, "EUR", "CARD");

        OutboundEmailEntity enviado = guardado(repo);
        assertThat(enviado.getTemplate()).isEqualTo("emails/notification");
        assertThat(enviado.getAttachmentFilename()).isEqualTo("factura-NX-100.pdf");
        assertThat(new String(enviado.getAttachmentBytes(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        assertThat(texto(enviado.getAttachmentBytes())).containsIgnoringCase("Cancelada").doesNotContain("Pendiente");
    }

    @Test
    void theRefundEmailOfARefundedOrderCarriesItAsRefunded() throws IOException {
        cobradoCon("WALLET", null);
        OutboundEmailRepository repo = mock(OutboundEmailRepository.class);
        OrderEmailService service = emailService(cola(repo));

        service.refunded(pedido(OrderStatus.REFUNDED), "buyer@x.com", "es", true, "EUR", "WALLET");

        assertThat(texto(guardado(repo).getAttachmentBytes())).containsIgnoringCase("Reembolsada");
    }

    @Test
    void ifThePdfFailsTheEmailsStillGoOutWithoutAttachment() {
        InvoiceService roto = Mockito.spy(invoices);
        Mockito.doThrow(new IllegalStateException("PDF roto")).when(roto).renderPdf(any(Order.class), anyString(),
                anyString());
        OutboundEmailRepository repo = mock(OutboundEmailRepository.class);
        OrderEmailService service = new OrderEmailService(cola(repo), roto, mock(GuiasDelPedido.class));
        ReflectionTestUtils.setField(service, "baseUrl", "https://pre.nx036.com");
        cobradoCon("CARD", null);

        service.paymentConfirmed(pedido(OrderStatus.PAID), "buyer@x.com", "es", "CARD", "EUR");
        service.refunded(pedido(OrderStatus.CANCELLED), "buyer@x.com", "es", false, "EUR", "CARD");

        ArgumentCaptor<OutboundEmailEntity> cap = ArgumentCaptor.forClass(OutboundEmailEntity.class);
        verify(repo, Mockito.times(2)).save(cap.capture());
        assertThat(cap.getAllValues()).hasSize(2).allSatisfy(e -> {
            assertThat(e.getAttachmentBytes()).isNull();
            assertThat(e.getStatus()).isEqualTo("PENDING");
        });
    }

    @Test
    void theQueueKeepsReplyToInlineImagesAndAttachmentAtTheSameTime() {
        OutboundEmailRepository repo = mock(OutboundEmailRepository.class);
        EmailQueueService queue = cola(repo);

        queue.enqueue("a@x.com", "soporte@x.com", "Asunto", "emails/notification",
                Map.of("title", "T", "bodyHtml", "<p>x</p>"), Map.of("img-1", "http://storage/a.jpg"),
                "%PDF-1.4".getBytes(StandardCharsets.US_ASCII), "factura-NX-1.pdf");

        OutboundEmailEntity e = guardado(repo);
        assertThat(e.getReplyTo()).isEqualTo("soporte@x.com");
        assertThat(e.getInlineImages()).contains("img-1");
        assertThat(e.getAttachmentFilename()).isEqualTo("factura-NX-1.pdf");
        assertThat(e.getAttachmentBytes()).isNotEmpty();
    }

    private static OutboundEmailEntity guardado(OutboundEmailRepository repo) {
        ArgumentCaptor<OutboundEmailEntity> cap = ArgumentCaptor.forClass(OutboundEmailEntity.class);
        verify(repo).save(cap.capture());
        return cap.getValue();
    }
}
