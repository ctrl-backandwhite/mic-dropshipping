package com.nx036.dropshipping.orders.application;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.messaging.domain.enums.ShipmentPhaseMessage;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.orders.application.service.InvoiceService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.application.service.OrderWaybills;
import com.nx036.dropshipping.orders.domain.model.Order;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderEmailServiceTest {

    @Mock
    EmailQueueService emailQueue;
    @Mock
    InvoiceService invoiceService;
    @Mock
    OrderWaybills waybills;
    @InjectMocks
    OrderEmailService service;

    /** Sin bultos guardados, las guías del pedido son la que lleve el pedido (como antes del reparto). */
    @BeforeEach
    void defaultWaybills() {
        lenient().when(waybills.de(any(Order.class))).thenAnswer(inv -> {
            String waybill = ((Order) inv.getArgument(0)).getTrackingNumber();
            return waybill == null ? List.of() : List.of(waybill);
        });
    }

    private static Order order(String number, String trackingNumber, String carrier, String currency) {
        return Order.builder().id(UUID.randomUUID()).orderNumber(number).trackingNumber(trackingNumber).carrier(carrier)
                .currency(currency).build();
    }

    /* ---------------- paymentConfirmed ---------------- */

    @Test
    void paymentConfirmed_enqueuesInvoiceWithModelVarsAndPaymentMethod() {
        Order o = order("NX-100", null, null, "USD");
        Map<String, Object> model = new HashMap<>();
        model.put("subject", "Invoice NX-100");
        when(invoiceService.model(eq(o), eq("es"), any(), eq("EUR"))).thenReturn(model);

        service.paymentConfirmed(o, "buyer@x.com", "es", "PayPal", "EUR");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), isNull(), eq("Invoice NX-100"), eq("emails/invoice"),
                varsCap.capture(), anyMap(), any(), any());
        Map<String, Object> vars = varsCap.getValue();
        assertThat(vars).containsEntry("paymentMethod", "PayPal").containsEntry("ctaLabel", "Ver pedido y factura");
    }

    @Test
    void paymentConfirmed_englishCtaWhenLocaleNotEs() {
        Order o = order("NX-100", null, null, "USD");
        when(invoiceService.model(eq(o), eq("en"), any(), any())).thenReturn(new HashMap<>());

        service.paymentConfirmed(o, "buyer@x.com", "en", "Stripe");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(any(), any(), any(), eq("emails/invoice"), varsCap.capture(), anyMap(), any(),
                any());
        assertThat(varsCap.getValue()).containsEntry("ctaLabel", "View order & invoice");
    }

    @Test
    void paymentConfirmed_fallsBackToOrderCurrencyWhenInvoiceCurrencyNull() {
        Order o = order("NX-100", null, null, "USD");
        when(invoiceService.model(eq(o), eq("es"), any(), eq("USD"))).thenReturn(new HashMap<>());

        service.paymentConfirmed(o, "buyer@x.com", "es", "Stripe");

        verify(invoiceService).model(eq(o), eq("es"), any(), eq("USD"));
        verify(emailQueue).enqueue(any(), any(), any(), eq("emails/invoice"), anyMap(), anyMap(), any(), any());
    }

    @Test
    void paymentConfirmed_skippedWhenEmailBlank() {
        Order o = order("NX-100", null, null, "USD");

        service.paymentConfirmed(o, "  ", "es", "Stripe", "EUR");

        verifyNoInteractions(invoiceService, emailQueue);
    }

    @Test
    void paymentConfirmed_swallowsInvoiceFailureWithoutBreakingFlow() {
        Order o = order("NX-100", null, null, "USD");
        when(invoiceService.model(any(), any(), any(), any())).thenThrow(new RuntimeException("boom"));

        assertThatCode(() -> service.paymentConfirmed(o, "buyer@x.com", "es", "Stripe", "EUR"))
                .doesNotThrowAnyException();
        verify(emailQueue, never()).enqueue(any(), any(), any(), any());
    }

    /* ---------------- shipped ---------------- */

    @Test
    void shipped_includesTrackingAndCarrierInSpanishBody() {
        Order o = order("NX-200", "TRK-1", "Cainiao", "USD");
        when(waybills.forBuyer(o)).thenReturn("TRK-1");

        service.shipped(o, "buyer@x.com", "es", false);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Tu pedido va en camino"), eq("emails/notification"),
                varsCap.capture());
        Map<String, Object> vars = varsCap.getValue();
        assertThat((String) vars.get("bodyHtml")).contains("NX-200").contains("TRK-1").contains("Cainiao");
        assertThat(vars).containsEntry("ctaLabel", "Seguir mi pedido");
    }

    /** Para el comprador es una sola compra: una guía, la del paquete que va más retrasado. */
    @Test
    void shipped_withSeveralParcelsShowsASingleWaybill() {
        Order o = order("NX-200", "YT1", "YunExpress", "USD");
        when(waybills.forBuyer(o)).thenReturn("YT2");

        service.shipped(o, "buyer@x.com", "es", false);

        assertThat(vars().get("bodyHtml").toString()).contains("<strong>YT2</strong>").doesNotContain("YT1")
                .contains("YunExpress");
    }

    @Test
    void shipped_englishSubjectAndOmitsTrackingWhenMissing() {
        Order o = order("NX-200", null, null, "USD");

        service.shipped(o, "buyer@x.com", "en", false);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Your order is on its way"), eq("emails/notification"),
                varsCap.capture());
        assertThat((String) varsCap.getValue().get("bodyHtml")).contains("has been shipped").doesNotContain("Tracking");
    }

    /** Ya no se avisa en la aduana: si el impuesto se paga al recibir, el comprador lo sabe desde que sale. */
    @Test
    void shipped_warnsOfTaxOnlyIfPaidOnDelivery() {
        service.shipped(order("NX-200", "TRK-1", "YunExpress", "USD"), "buyer@x.com", "en", true);

        assertThat(vars().get("bodyHtml").toString()).contains(ShipmentPhaseMessage.ddu("en"));
    }

    @Test
    void shipped_skippedWhenEmailBlank() {
        service.shipped(order("NX-200", "TRK-1", "Cainiao", "USD"), null, "es", false);
        verifyNoInteractions(emailQueue);
    }

    /* ---------------- cabecera: solo la marca ---------------- */

    /** Decisión del titular (18-dic-2026): la cabecera es «NX036», sin descriptor, ni para el socio. */
    @Test
    void orderEmailHasNoBrandDescriptor() {
        Order o = order("NX-200", "TRK-1", "Cainiao", "USD");
        o.setSource("INTEGRATION");

        service.shipped(o, "partner@shop.com", "en", false);

        assertThat(vars()).doesNotContainKey("tagline");
    }

    private Map<String, Object> vars() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(any(), any(), eq("emails/notification"), varsCap.capture());
        return varsCap.getValue();
    }

    /* ---------------- delivered ---------------- */

    @Test
    void delivered_enqueuesSpanishDeliveredNotification() {
        Order o = order("NX-300", null, null, "USD");

        service.delivered(o, "buyer@x.com", "es");

        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Tu pedido ha sido entregado"), eq("emails/notification"),
                anyMap());
    }

    /* ---------------- refunded ---------------- */

    @Test
    void refunded_enqueuesEnglishRefundNotification() {
        Order o = order("NX-400", null, null, "USD");

        service.refunded(o, "buyer@x.com", "en", false, null, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Refund processed"), eq("emails/notification"),
                varsCap.capture());
        assertThat((String) varsCap.getValue().get("bodyHtml")).contains("NX-400").contains("refund");
    }

    @Test
    @SuppressWarnings("unchecked")
    void refunded_toCard_includesDetailBlockWithAmountAndOriginalCardDestination() {
        Order o = order("NX-401", null, null, "USD");
        Map<String, Object> model = new HashMap<>();
        model.put("total", "27,80 €");
        when(invoiceService.model(eq(o), eq("es"), any(), eq("EUR"))).thenReturn(model);

        service.refunded(o, "buyer@x.com", "es", false, "EUR", "CARD");

        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Reembolso procesado"), eq("emails/notification"),
                varsCap.capture());
        List<String[]> details = (List<String[]>) varsCap.getValue().get("details");
        // Nº de pedido, importe y destino (tarjeta original) presentes en el bloque.
        assertThat(details).isNotNull().anySatisfy(r -> assertThat(r[1]).isEqualTo("NX-401"))
                .anySatisfy(r -> assertThat(r[1]).isEqualTo("27,80 €"))
                .anySatisfy(r -> assertThat(r[1]).contains("Tarjeta original"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void refunded_toWallet_marksImmediateWalletDestination() {
        Order o = order("NX-402", null, null, "USD");
        when(invoiceService.model(any(), any(), any(), any())).thenReturn(new HashMap<>());

        service.refunded(o, "buyer@x.com", "es", true, "EUR", "CARD");

        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Reembolso procesado"), eq("emails/notification"),
                varsCap.capture());
        List<String[]> details = (List<String[]>) varsCap.getValue().get("details");
        assertThat(details).anySatisfy(r -> assertThat(r[1]).contains("Billetera"));
    }

    /* ---------------- shipmentPhase ---------------- */

    @Test
    void shipmentPhase_usesThePhaseOwnTextNotTheCarriers() {
        Order o = order("NX-500", "TRK-9", null, "USD");

        service.shipmentPhase(o, "buyer@x.com", "en", ShipmentPhase.EN_REPARTO, "TRK-9", false, false);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq("Your order is out for delivery"), eq("emails/notification"),
                varsCap.capture());
        String body = (String) varsCap.getValue().get("bodyHtml");
        assertThat(body).contains("NX-500").contains("TRK-9").doesNotContain("import taxes");
    }

    /** En DDU quien recibe paga el impuesto en la puerta; si no se le avisa, rechaza el paquete. */
    @Test
    void shipmentPhase_inDduRemindsThatTaxIsPaidOnDelivery() {
        Order o = order("NX-500", "TRK-9", null, "USD");

        service.shipmentPhase(o, "buyer@x.com", "en", ShipmentPhase.EN_REPARTO, "TRK-9", false, true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), any(), eq("emails/notification"), varsCap.capture());
        String body = (String) varsCap.getValue().get("bodyHtml");
        assertThat(body).contains("import taxes are paid when you receive");
    }

    /** Sale a reparto una caja y queda otra: se dice «una parte», sin contar paquetes ni dar la guía de una sola. */
    @Test
    void shipmentPhase_whenOnlyPartIsOutForDeliverySaysSoWithoutAWaybill() {
        service.shipmentPhase(order("NX-500", "TRK-9", null, "USD"), "buyer@x.com", "es", ShipmentPhase.EN_REPARTO,
                null, true, false);

        assertThat(noticeBody("Parte de tu pedido está en reparto")).contains("NX-500")
                .contains("El resto está en camino").doesNotContain("TRK-9").doesNotContainIgnoringCase("paquete");
    }

    @Test
    void parcelDelivered_saysPartOfTheOrderHasArrivedWithoutMentioningParcels() {
        service.parcelDelivered(order("NX-500", "TRK-9", null, "USD"), "buyer@x.com", "es");

        assertThat(noticeBody("Ya ha llegado parte de tu pedido")).contains("NX-500")
                .contains("el resto está en camino").doesNotContain("TRK-9").doesNotContainIgnoringCase("paquete");
    }

    @SuppressWarnings("unchecked")
    private String noticeBody(String subject) {
        ArgumentCaptor<Map<String, Object>> varsCap = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("buyer@x.com"), eq(subject), eq("emails/notification"), varsCap.capture());
        return (String) varsCap.getValue().get("bodyHtml");
    }

    @Test
    void shipmentPhase_aPhaseWithoutNoticeSendsNothing() {
        Order o = order("NX-500", "TRK-9", null, "USD");

        service.shipmentPhase(o, "buyer@x.com", "es", ShipmentPhase.EN_ALMACEN, "TRK-9", false, false);

        verifyNoInteractions(emailQueue);
    }

    @Test
    void shipmentPhase_swallowsEnqueueFailureWithoutBreakingFlow() {
        Order o = order("NX-500", "TRK-9", null, "USD");
        doThrow(new RuntimeException("queue down")).when(emailQueue).enqueue(any(), any(), any(), anyMap());

        assertThatCode(
                () -> service.shipmentPhase(o, "buyer@x.com", "es", ShipmentPhase.EN_REPARTO, "TRK-9", false, true))
                .doesNotThrowAnyException();
    }
}
