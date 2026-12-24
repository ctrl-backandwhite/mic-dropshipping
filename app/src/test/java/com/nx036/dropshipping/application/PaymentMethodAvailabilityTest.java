package com.nx036.dropshipping.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.api.controller.PaymentMethodsController;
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
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.application.service.AfterCommitEffects;
import com.nx036.dropshipping.common.application.service.AuditLogger;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.domain.enums.PaymentMethod;
import com.nx036.dropshipping.domain.repository.OrderRepository;
import com.nx036.dropshipping.domain.repository.PaymentRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.integration.payment.PayPalGateway;
import com.nx036.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nx036.dropshipping.infrastructure.integration.payment.PaymentMethodAvailability;
import com.nx036.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nx036.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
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
    void inProPayPalWithoutCredentialsIsNotOffered() {
        when(stripe.isEnabled()).thenReturn(true);
        var m = availability("pro", paypal(true, "", "")).current();
        assertThat(m.paypal()).isFalse();
        assertThat(m.card()).isTrue();
        assertThat(m.wallet()).isTrue();
    }

    @Test
    void inProDisabledPayPalIsNotOfferedEvenWithCredentials() {
        assertThat(availability("pro", paypal(false, "id", "secret")).current().paypal()).isFalse();
    }

    @Test
    void inPrePayPalWithoutSecretIsNotOffered() {
        assertThat(availability("pre", paypal(true, "id", " ")).current().paypal()).isFalse();
    }

    @Test
    void inProEnabledPayPalWithCredentialsIsOffered() {
        assertThat(availability("pro", paypal(true, "id", "secret")).current().paypal()).isTrue();
    }

    @Test
    void inProCardFollowsStripe() {
        when(stripe.isEnabled()).thenReturn(false);
        assertThat(availability("pro", paypal(true, "id", "secret")).current().card()).isFalse();
    }

    @Test
    void locallyEverythingIsOfferedToTestTheSimulatedFlow() {
        when(stripe.isEnabled()).thenReturn(false);
        var m = availability("local", paypal(false, "", "")).current();
        assertThat(m.card()).isTrue();
        assertThat(m.paypal()).isTrue();
        assertThat(m.wallet()).isTrue();
    }

    @Test
    void noProfileIsTreatedAsLocal() {
        assertThat(availability(null, paypal(false, "", "")).current().paypal()).isTrue();
    }

    @Test
    void controllerReturnsWhatTheServiceSays() {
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
                new AfterCommitEffects(null));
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
    void inProTopUpWithUnavailablePayPalFailsEarlyWithoutPayment() {
        PaymentRepository repo = mock(PaymentRepository.class);
        PaymentUseCaseImpl u = useCase("pro", paypalGateway(false), repo);
        assertThatThrownBy(() -> u.initiateRecharge(UUID.randomUUID(), PaymentMethod.PAYPAL, 1000L, "USD",
                BigDecimal.TEN, "k", null)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo("PAYPAL_NOT_AVAILABLE");
        verify(repo, never()).save(any());
    }

    @Test
    void inPreOrderPaymentWithUnavailablePayPalFailsEarlyWithoutPayment() {
        PaymentRepository repo = mock(PaymentRepository.class);
        PaymentUseCaseImpl u = useCase("pre", paypalGateway(false), repo);
        assertThatThrownBy(
                () -> u.initiateOrderPayment(UUID.randomUUID(), UUID.randomUUID(), PaymentMethod.PAYPAL, "k"))
                .isInstanceOf(BusinessException.class).extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo("PAYPAL_NOT_AVAILABLE");
        verify(repo, never()).save(any());
    }

    @Test
    void locallyPayPalIsNotRejectedUpfrontAndTheMockStillWorks() {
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
    void locallyPayPalGatewayWithoutCredentialsReturnsTheSimulatedApproval() {
        PayPalGateway g = paypal(false, "", "");
        var p = new com.nx036.dropshipping.infrastructure.persistence.entity.PaymentEntity();
        p.setId(UUID.randomUUID());
        p.setOrderId(UUID.randomUUID());
        assertThat(g.initiate(p).approveUrl()).contains("mock=1");
    }

    @Test
    void theNewMessageIsInAllEightLanguages() {
        assertThat(ErrorCode.PAYPAL_NOT_AVAILABLE.of("es"))
                .isEqualTo("PayPal no está disponible por ahora. Paga con tarjeta o con tu saldo.");
        for (String lang : List.of("en", "pt", "fr", "it", "de", "nl", "zh")) {
            assertThat(ErrorCode.PAYPAL_NOT_AVAILABLE.of(lang)).contains("PayPal")
                    .isNotEqualTo(ErrorCode.PAYPAL_NOT_AVAILABLE.of("es"));
        }
    }
}
