package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.application.service.AuditLogger;
import com.nexaplatform.dropshipping.application.service.CartService;
import com.nexaplatform.dropshipping.application.service.EfectosTrasCommit;
import com.nexaplatform.dropshipping.application.service.OpsAlertService;
import com.nexaplatform.dropshipping.application.service.OrderAmounts;
import com.nexaplatform.dropshipping.application.service.OrderChargeService;
import com.nexaplatform.dropshipping.application.service.OrderEmailService;
import com.nexaplatform.dropshipping.application.service.PartnerPlanSyncService;
import com.nexaplatform.dropshipping.application.service.StockService;
import com.nexaplatform.dropshipping.application.service.SubscriptionNotificationService;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.usecase.CustomerSubscriptionUseCase;
import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.application.usecase.WalletUseCase;
import com.nexaplatform.dropshipping.application.usecase.impl.PaymentUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.PaymentStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.Payment;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.PaymentRepository;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nexaplatform.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
class DineroQueSeMueveEnStripeTest {

    private static final String DISPUTA = "charge.dispute.created";

    private final PaymentRepository pagos = mock(PaymentRepository.class);
    private final OrderRepository pedidos = mock(OrderRepository.class);
    private final CurrencyRateService monedas = mock(CurrencyRateService.class);
    private final EmailQueueService correo = mock(EmailQueueService.class);
    private PaymentUseCaseImpl caso;

    @BeforeEach
    void setUp() {
        OpsAlertService avisos = new OpsAlertService(correo);
        ReflectionTestUtils.setField(avisos, "alertEmail", "avisos@example.com");
        ReflectionTestUtils.setField(avisos, "enabled", true);
        ReflectionTestUtils.setField(avisos, "cooldownMinutes", 30L);
        when(monedas.decimalsOf("EUR")).thenReturn(2);
        when(monedas.decimalsOf("JPY")).thenReturn(0);
        caso = new PaymentUseCaseImpl(List.<PaymentGateway>of(), pagos, mock(PaymentJpaRepositoryAdapter.class),
                mock(UserRepository.class), pedidos, mock(WalletUseCase.class), mock(StripeService.class),
                mock(AuditLogger.class), mock(PartnerPlanSyncService.class), mock(CustomerSubscriptionUseCase.class),
                mock(SubscriptionNotificationService.class), new ObjectMapper(), mock(OrderEmailService.class), monedas,
                new OrderAmounts(monedas), mock(StockService.class), mock(SupplierPurchaseService.class), avisos,
                mock(OrderChargeService.class), mock(CartService.class), mock(NotificationUseCase.class),
                new EfectosTrasCommit(null));
    }

    @Test
    void laDisputaDiceQuePedidoYCuantoSinCulparALaPasarela() {
        pagoDelPedido("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        disputa(DISPUTA, "dp_1", "pi_1", 1983, "eur", "needs_response");

        assertThat(asunto()).contains("disputa").contains("NX-1").doesNotContain("Fallo").doesNotContain("fallado");
        assertThat(cuerpo()).contains("19.83 EUR").contains("NX-1").contains("pi_1")
                .doesNotContain("no podrán completar el pago");
    }

    @Test
    void unaMonedaSinDecimalesNoSeDivideEntreCien() {
        pagoDelPedido("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        disputa(DISPUTA, "dp_1", "pi_1", 1983, "jpy", "needs_response");

        assertThat(cuerpo()).contains("1983 JPY");
    }

    /** Ganar una disputa es una buena noticia: con el texto de siempre, el responsable congelaría un pedido sano. */
    @ParameterizedTest
    @CsvSource({"charge.dispute.closed, won, ganada", "charge.dispute.closed, lost, perdida",
            "charge.dispute.funds_reinstated, won, devuelto a la cuenta",
            "charge.dispute.funds_withdrawn, needs_response, retirado",
            "charge.dispute.updated, under_review, cambiado"})
    void cadaPasoDeLaDisputaSeCuentaComoEs(String evento, String estado, String loQueDice) {
        pagoDelPedido("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        disputa(evento, "dp_1", "pi_1", 1983, "eur", estado);

        assertThat(asunto()).contains(loQueDice);
    }

    /** Agrupar por causa vale para una pasarela caída; aquí cada disputa es otro dinero y tiene su plazo. */
    @Test
    void dosDisputasSeguidasSonDosAvisosYLaMismaRepetidaUno() {
        disputa(DISPUTA, "dp_1", "pi_1", 1983, "eur", "needs_response");
        disputa(DISPUTA, "dp_2", "pi_2", 1983, "eur", "needs_response");
        disputa(DISPUTA, "dp_1", "pi_1", 1983, "eur", "needs_response");

        verify(correo, times(2)).enqueue(anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void unaDevolucionParcialDiceLoDevueltoYNoElCobroEntero() {
        pagoDelPedido("pi_1", "NX-1", PaymentStatus.SUCCEEDED);

        caso.handleStripeEvent("charge.refunded", """
                {"data":{"object":{"id":"ch_1","payment_intent":"pi_1","amount":1983,"amount_refunded":500,
                "currency":"eur","status":"succeeded"}}}""");

        assertThat(cuerpo()).contains("5.00 EUR").doesNotContain("19.83");
    }

    /**
     * Stripe avisa en el mismo segundo en que la tienda devuelve, antes de que esta lo haya guardado. La primera lectura
     * ve el pago aún cobrado; hay que esperar a que termine la devolución y mirar otra vez.
     */
    @Test
    void laDevolucionQueHaceLaTiendaNoDaUnaFalsaAlarma() {
        Payment p = pagoDelPedido("pi_1", "NX-1", PaymentStatus.SUCCEEDED);
        Payment yaDevuelto = Payment.builder().status(PaymentStatus.REFUNDED).orderId(p.getOrderId()).build();
        when(pagos.findByIdForUpdate(p.getId())).thenReturn(Optional.of(yaDevuelto));

        caso.handleStripeEvent("charge.refunded", """
                {"data":{"object":{"id":"ch_1","payment_intent":"pi_1","amount_refunded":1983,"currency":"eur"}}}""");

        verifyNoInteractions(correo);
    }

    /** La tienda ya devolvió y ADEMÁS el banco abre disputa: se puede pagar dos veces, y hay que responder. */
    @Test
    void unaDisputaSobreUnPagoYaDevueltoSiAvisa() {
        pagoDelPedido("pi_1", "NX-1", PaymentStatus.REFUNDED);

        disputa(DISPUTA, "dp_1", "pi_1", 1983, "eur", "needs_response");

        assertThat(cuerpo()).contains("ya lo devolvió la tienda");
    }

    private Payment pagoDelPedido(String intent, String numero, PaymentStatus estado) {
        UUID pedido = UUID.randomUUID();
        Payment p = Payment.builder().status(estado).orderId(pedido).build();
        p.setId(UUID.randomUUID());
        Order o = new Order();
        o.setOrderNumber(numero);
        when(pagos.findByStripeIntent(intent)).thenReturn(Optional.of(p));
        when(pagos.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(pedidos.findById(pedido)).thenReturn(Optional.of(o));
        return p;
    }

    private void disputa(String evento, String id, String intent, int importe, String moneda, String estado) {
        caso.handleStripeEvent(evento, """
                {"data":{"object":{"id":"%s","payment_intent":"%s","amount":%d,"currency":"%s","status":"%s"}}}"""
                .formatted(id, intent, importe, moneda, estado));
    }

    private String asunto() {
        ArgumentCaptor<String> asunto = ArgumentCaptor.forClass(String.class);
        verify(correo).enqueue(anyString(), asunto.capture(), anyString(), anyMap());
        return asunto.getValue();
    }

    @SuppressWarnings("unchecked")
    private String cuerpo() {
        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(correo).enqueue(anyString(), anyString(), anyString(), datos.capture());
        return String.valueOf(datos.getValue().get("body"));
    }
}
