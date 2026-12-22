package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.api.controller.PaymentMethodsController;
import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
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
import com.nexaplatform.dropshipping.domain.enums.PaymentMethod;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.PaymentRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PayPalGateway;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentMethodAvailability;
import com.nexaplatform.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Qué métodos de pago ofrece el checkout. Si PayPal se ofreciera sin credenciales en pro/pre, el comprador
 * llegaría a una aprobación simulada que el backend rechaza («pagos simulados no permitidos»).
 */
class PaymentMethodAvailabilityTest {

    private final StripeService stripe = mock(StripeService.class);

    private PayPalGateway paypal(boolean enabled, String id, String secret) {
        PayPalGateway g = new PayPalGateway(WebClient.builder());
        ReflectionTestUtils.setField(g, "enabled", enabled);
        ReflectionTestUtils.setField(g, "clientId", id);
        ReflectionTestUtils.setField(g, "clientSecret", secret);
        return g;
    }

    private PaymentMethodAvailability availability(String profiles, PayPalGateway paypal) {
        PaymentMethodAvailability a = new PaymentMethodAvailability(stripe, List.of(paypal));
        ReflectionTestUtils.setField(a, "activeProfiles", profiles);
        return a;
    }

    @Test
    void enProPayPalSinCredencialesNoSeOfrece() {
        when(stripe.isEnabled()).thenReturn(true);
        var m = availability("pro", paypal(true, "", "")).current();
        assertThat(m.paypal()).isFalse();
        assertThat(m.card()).isTrue();
        assertThat(m.wallet()).isTrue();
    }

    @Test
    void enProPayPalDeshabilitadoAunConCredencialesNoSeOfrece() {
        assertThat(availability("pro", paypal(false, "id", "secret")).current().paypal()).isFalse();
    }

    @Test
    void enPreConPayPalSinSecretoNoSeOfrece() {
        assertThat(availability("pre", paypal(true, "id", " ")).current().paypal()).isFalse();
    }

    @Test
    void enProPayPalHabilitadoYConCredencialesSeOfrece() {
        assertThat(availability("pro", paypal(true, "id", "secret")).current().paypal()).isTrue();
    }

    @Test
    void enProLaTarjetaSigueAStripe() {
        when(stripe.isEnabled()).thenReturn(false);
        assertThat(availability("pro", paypal(true, "id", "secret")).current().card()).isFalse();
    }

    @Test
    void enLocalTodoSeOfreceParaPoderProbarElFlujoSimulado() {
        when(stripe.isEnabled()).thenReturn(false);
        var m = availability("local", paypal(false, "", "")).current();
        assertThat(m.card()).isTrue();
        assertThat(m.paypal()).isTrue();
        assertThat(m.wallet()).isTrue();
    }

    @Test
    void sinPerfilSeTrataComoLocal() {
        assertThat(availability(null, paypal(false, "", "")).current().paypal()).isTrue();
    }

    @Test
    void elControladorDevuelveLoQueDiceElServicio() {
        PaymentMethodAvailability a = availability("pro", paypal(false, "", ""));
        assertThat(new PaymentMethodsController(a).methods().paypal()).isFalse();
    }

    // ---- rechazo temprano en el caso de uso ----

    private PaymentUseCaseImpl useCase(String profiles, PaymentGateway paypalGw, PaymentRepository repo) {
        PaymentUseCaseImpl u = new PaymentUseCaseImpl(List.of(paypalGw), repo, mock(PaymentJpaRepositoryAdapter.class),
                mock(UserRepository.class), mock(OrderRepository.class), mock(WalletUseCase.class), stripe,
                mock(AuditLogger.class), mock(PartnerPlanSyncService.class), mock(CustomerSubscriptionUseCase.class),
                mock(SubscriptionNotificationService.class), new ObjectMapper(), mock(OrderEmailService.class),
                mock(CurrencyRateService.class), new OrderAmounts(mock(CurrencyRateService.class)),
                mock(StockService.class), mock(SupplierPurchaseService.class), mock(OpsAlertService.class),
                mock(OrderChargeService.class), mock(CartService.class), mock(NotificationUseCase.class),
                new EfectosTrasCommit(null));
        ReflectionTestUtils.setField(u, "activeProfiles", profiles);
        return u;
    }

    private PaymentGateway paypalGateway(boolean available) {
        PaymentGateway gw = mock(PaymentGateway.class);
        when(gw.supports(PaymentMethod.PAYPAL)).thenReturn(true);
        when(gw.isAvailable()).thenReturn(available);
        return gw;
    }

    @Test
    void enProUnaRecargaConPayPalNoDisponibleFallaYaSinCrearPago() {
        PaymentRepository repo = mock(PaymentRepository.class);
        PaymentUseCaseImpl u = useCase("pro", paypalGateway(false), repo);
        assertThatThrownBy(() -> u.initiateRecharge(UUID.randomUUID(), PaymentMethod.PAYPAL, 1000L, "USD",
                BigDecimal.TEN, "k", null)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo("PAYPAL_NOT_AVAILABLE");
        verify(repo, never()).save(any());
    }

    @Test
    void enPreElPagoDeUnPedidoConPayPalNoDisponibleFallaYaSinCrearPago() {
        PaymentRepository repo = mock(PaymentRepository.class);
        PaymentUseCaseImpl u = useCase("pre", paypalGateway(false), repo);
        assertThatThrownBy(
                () -> u.initiateOrderPayment(UUID.randomUUID(), UUID.randomUUID(), PaymentMethod.PAYPAL, "k"))
                .isInstanceOf(BusinessException.class).extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo("PAYPAL_NOT_AVAILABLE");
        verify(repo, never()).save(any());
    }

    @Test
    void enLocalNoSeRechazaPayPalPorAnticipadoYElMockSigueFuncionando() {
        PaymentRepository repo = mock(PaymentRepository.class);
        PaymentUseCaseImpl u = useCase("local", paypalGateway(false), repo);
        // No lanza PAYPAL_NOT_AVAILABLE: sigue hasta la lógica normal (aquí falla después, por otro motivo).
        Throwable t = org.assertj.core.api.Assertions.catchThrowable(
                () -> u.initiateOrderPayment(UUID.randomUUID(), UUID.randomUUID(), PaymentMethod.PAYPAL, "k"));
        assertThat(t).isNotNull();
        if (t instanceof BusinessException be) {
            assertThat(be.getCode()).isNotEqualTo("PAYPAL_NOT_AVAILABLE");
        }
    }

    @Test
    void enLocalElGatewayDePayPalSinCredencialesDevuelveLaAprobacionSimulada() {
        PayPalGateway g = paypal(false, "", "");
        var p = new com.nexaplatform.dropshipping.infrastructure.persistence.entity.PaymentEntity();
        p.setId(UUID.randomUUID());
        p.setOrderId(UUID.randomUUID());
        assertThat(g.initiate(p).approveUrl()).contains("mock=1");
    }

    @Test
    void elMensajeNuevoEstaEnLosOchoIdiomas() {
        assertThat(ErrorCode.PAYPAL_NOT_AVAILABLE.of("es"))
                .isEqualTo("PayPal no está disponible por ahora. Paga con tarjeta o con tu saldo.");
        for (String lang : List.of("en", "pt", "fr", "it", "de", "nl", "zh")) {
            assertThat(ErrorCode.PAYPAL_NOT_AVAILABLE.of(lang)).contains("PayPal")
                    .isNotEqualTo(ErrorCode.PAYPAL_NOT_AVAILABLE.of("es"));
        }
    }
}
