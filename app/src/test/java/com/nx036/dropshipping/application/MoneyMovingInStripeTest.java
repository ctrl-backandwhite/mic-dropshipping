package com.nx036.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.application.service.CartService;
import com.nx036.dropshipping.application.service.OrderAmounts;
import com.nx036.dropshipping.application.service.OrderChargeService;
import com.nx036.dropshipping.application.service.OrderEmailService;
import com.nx036.dropshipping.application.service.PartnerPlanSyncService;
import com.nx036.dropshipping.application.service.StockService;
import com.nx036.dropshipping.application.service.SubscriptionNotificationService;
import com.nx036.dropshipping.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.application.usecase.CustomerSubscriptionUseCase;
import com.nx036.dropshipping.application.usecase.WalletUseCase;
import com.nx036.dropshipping.application.usecase.impl.PaymentUseCaseImpl;
import com.nx036.dropshipping.common.application.service.AfterCommitEffects;
import com.nx036.dropshipping.common.application.service.AuditLogger;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.domain.enums.PaymentStatus;
import com.nx036.dropshipping.domain.model.Order;
import com.nx036.dropshipping.domain.model.Payment;
import com.nx036.dropshipping.domain.repository.OrderRepository;
import com.nx036.dropshipping.domain.repository.PaymentRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nx036.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nx036.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Lo que lee el responsable cuando Stripe mueve dinero por su cuenta: una disputa o una devolución hecha en su panel.
 *
 * <p>El aviso decía «la pasarela stripe ha fallado… los clientes no podrán completar el pago», con el importe en
 * céntimos, y decía lo mismo cuando el dinero volvía al ganar la disputa.
 */
class MoneyMovingInStripeTest {

    private static final String DISPUTE = "charge.dispute.created";

    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final CurrencyRateService currencies = mock(CurrencyRateService.class);
    private final EmailQueueService email = mock(EmailQueueService.class);
    private PaymentUseCaseImpl scenario;

    @BeforeEach
    void setUp() {
        OpsAlertService notices = new OpsAlertService(email);
        ReflectionTestUtils.setField(notices, "alertEmail", "avisos@example.com");
        ReflectionTestUtils.setField(notices, "enabled", true);
        ReflectionTestUtils.setField(notices, "cooldownMinutes", 30L);
        when(currencies.decimalsOf("EUR")).thenReturn(2);
        when(currencies.decimalsOf("JPY")).thenReturn(0);
        scenario = new PaymentUseCaseImpl(List.<PaymentGateway>of(), payments, mock(PaymentJpaRepositoryAdapter.class),
                mock(UserRepository.class), orders, mock(WalletUseCase.class), mock(StripeService.class),
                mock(AuditLogger.class), mock(PartnerPlanSyncService.class), mock(CustomerSubscriptionUseCase.class),
                mock(SubscriptionNotificationService.class), new ObjectMapper(), mock(OrderEmailService.class),
                currencies, new OrderAmounts(currencies), mock(StockService.class), mock(SupplierPurchaseService.class),
                notices, mock(OrderChargeService.class), mock(CartService.class), mock(NotificationUseCase.class),
                new AfterCommitEffects(null));
    }

    @Test
    void theDisputeSaysWhichOrderAndHowMuchWithoutBlamingTheGateway() {
        orderPayment("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        dispute(DISPUTE, "dp_1", "pi_1", 1983, "eur", "needs_response");

        assertThat(subject()).contains("disputa").contains("NX-1").doesNotContain("Fallo").doesNotContain("fallado");
        assertThat(body()).contains("19.83 EUR").contains("NX-1").contains("pi_1")
                .doesNotContain("no podrán completar el pago");
    }

    @Test
    void aZeroDecimalCurrencyIsNotDividedByAHundred() {
        orderPayment("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        dispute(DISPUTE, "dp_1", "pi_1", 1983, "jpy", "needs_response");

        assertThat(body()).contains("1983 JPY");
    }

    /** Ganar una disputa es una buena noticia: con el texto de siempre, el responsable congelaría un pedido sano. */
    @ParameterizedTest
    @CsvSource({"charge.dispute.closed, won, ganada", "charge.dispute.closed, lost, perdida",
            "charge.dispute.funds_reinstated, won, devuelto a la cuenta",
            "charge.dispute.funds_withdrawn, needs_response, retirado",
            "charge.dispute.updated, under_review, cambiado"})
    void eachDisputeStepIsCountedAsItIs(String event, String status, String whatItSays) {
        orderPayment("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        dispute(event, "dp_1", "pi_1", 1983, "eur", status);

        assertThat(subject()).contains(whatItSays);
    }

    /** Agrupar por causa vale para una pasarela caída; aquí cada disputa es otro dinero y tiene su plazo. */
    @Test
    void twoDisputesInARowAreTwoNoticesAndTheSameRepeatedOne() {
        dispute(DISPUTE, "dp_1", "pi_1", 1983, "eur", "needs_response");
        dispute(DISPUTE, "dp_2", "pi_2", 1983, "eur", "needs_response");
        dispute(DISPUTE, "dp_1", "pi_1", 1983, "eur", "needs_response");

        verify(email, times(2)).enqueue(anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void aPartialRefundSaysTheRefundedAmountNotTheWholeCharge() {
        orderPayment("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        scenario.handleStripeEvent("charge.refunded", """
                {"data":{"object":{"id":"ch_1","payment_intent":"pi_1","amount":1983,"amount_refunded":500,
                "currency":"eur","status":"succeeded"}}}""");

        assertThat(body()).contains("5.00 EUR").doesNotContain("19.83");
    }

    /**
     * Stripe avisa en el mismo segundo en que la tienda devuelve, antes de que esta lo haya guardado. La primera lectura
     * ve el pago aún cobrado; hay que esperar a que termine la devolución y mirar otra vez.
     */
    @Test
    void theRefundMadeByTheStoreDoesNotRaiseAFalseAlarm() {
        Payment p = orderPayment("pi_1", "NX-1", PaymentStatus.SUCCEEDED);
        Payment alreadyRefunded = Payment.builder().status(PaymentStatus.REFUNDED).orderId(p.getOrderId()).build();
        when(payments.findByIdForUpdate(p.getId())).thenReturn(Optional.of(alreadyRefunded));

        scenario.handleStripeEvent("charge.refunded", """
                {"data":{"object":{"id":"ch_1","payment_intent":"pi_1","amount_refunded":1983,"currency":"eur"}}}""");

        verifyNoInteractions(email);
    }

    /** La tienda ya devolvió y ADEMÁS el banco abre disputa: se puede pagar dos veces, y hay que responder. */
    @Test
    void aDisputeOnAnAlreadyRefundedPaymentDoesNotify() {
        orderPayment("pi_1", "NX-1", PaymentStatus.REFUNDED);

        dispute(DISPUTE, "dp_1", "pi_1", 1983, "eur", "needs_response");

        assertThat(body()).contains("ya lo devolvió la tienda");
    }

    private Payment orderPayment(String intent, String numero, PaymentStatus status) {
        UUID order = UUID.randomUUID();
        Payment p = Payment.builder().status(status).orderId(order).build();
        p.setId(UUID.randomUUID());
        Order o = new Order();
        o.setOrderNumber(numero);
        when(payments.findByStripeIntent(intent)).thenReturn(Optional.of(p));
        when(payments.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(orders.findById(order)).thenReturn(Optional.of(o));
        return p;
    }

    private void dispute(String event, String id, String intent, int amount, String currency, String status) {
        scenario.handleStripeEvent(event, """
                {"data":{"object":{"id":"%s","payment_intent":"%s","amount":%d,"currency":"%s","status":"%s"}}}"""
                .formatted(id, intent, amount, currency, status));
    }

    private String subject() {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        verify(email).enqueue(anyString(), subject.capture(), anyString(), anyMap());
        return subject.getValue();
    }

    @SuppressWarnings("unchecked")
    private String body() {
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(email).enqueue(anyString(), anyString(), anyString(), data.capture());
        return String.valueOf(data.getValue().get("body"));
    }
}
