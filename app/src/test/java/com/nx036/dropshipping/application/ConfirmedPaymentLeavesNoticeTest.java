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
import com.nx036.dropshipping.domain.enums.OrderStatus;
import com.nx036.dropshipping.domain.enums.PaymentMethod;
import com.nx036.dropshipping.domain.enums.PaymentStatus;
import com.nx036.dropshipping.domain.model.Order;
import com.nx036.dropshipping.domain.model.OrderItem;
import com.nx036.dropshipping.domain.model.Payment;
import com.nx036.dropshipping.domain.model.Wallet;
import com.nx036.dropshipping.domain.repository.OrderRepository;
import com.nx036.dropshipping.domain.repository.PaymentRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nx036.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nx036.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Un pago confirmado deja su aviso en el buzón (y por él, el push «mis pedidos»).
 *
 * <p>Qué se rompía: el pago con tarjeta o PayPal solo mandaba correo, y el pago con monedero dejaba un aviso
 * SIN pedido, así que el toque en el móvil no abría nada. Un fallo del buzón nunca puede tumbar el cobro.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ConfirmedPaymentLeavesNoticeTest {

    @Mock
    PaymentRepository paymentRepository;
    @Mock
    PaymentJpaRepositoryAdapter paymentJpaRepositoryAdapter;
    @Mock
    UserRepository userRepository;
    @Mock
    OrderRepository orderRepository;
    @Mock
    WalletUseCase walletUseCase;
    @Mock
    AuditLogger auditLogger;
    @Mock
    PartnerPlanSyncService partnerPlanSyncService;
    @Mock
    CustomerSubscriptionUseCase customerSubscriptionUseCase;
    @Mock
    SubscriptionNotificationService subscriptionNotificationService;
    @Mock
    OrderEmailService orderEmailService;
    @Mock
    CurrencyRateService currencyRateService;
    @Mock
    StockService stockService;
    @Mock
    CartService cartService;
    @Mock
    SupplierPurchaseService supplierPurchaseService;
    @Mock
    PaymentGateway gateway;
    @Mock
    NotificationUseCase notificationUseCase;

    private final UUID userId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private final UUID orderId = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private final UUID paymentId = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private final UUID productId = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private final UUID variantId = UUID.fromString("66666666-6666-6666-6666-666666666666");

    private PaymentUseCaseImpl subject;

    @BeforeEach
    void buildSubject() {
        // El cerrojo del pedido lee lo mismo que findById: los tests preparan el pedido con findById.
        org.mockito.Mockito.lenient().when(orderRepository.findByIdForUpdate(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> orderRepository.findById(inv.getArgument(0)));
        subject = new PaymentUseCaseImpl(List.of(gateway), paymentRepository, paymentJpaRepositoryAdapter,
                userRepository, orderRepository, walletUseCase, mock(StripeService.class), auditLogger,
                partnerPlanSyncService, customerSubscriptionUseCase, subscriptionNotificationService,
                new ObjectMapper(), orderEmailService, currencyRateService, new OrderAmounts(currencyRateService),
                stockService, supplierPurchaseService, mock(OpsAlertService.class), mock(OrderChargeService.class),
                cartService, notificationUseCase, new AfterCommitEffects(null));
        when(paymentRepository.save(any())).thenAnswer(i -> {
            Payment saved = i.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(paymentId);
            }
            return saved;
        });
        UserEntity comprador = new UserEntity();
        comprador.setEmail("a@test");
        comprador.setLanguage("it");
        when(userRepository.findById(userId)).thenReturn(Optional.of(comprador));
    }

    /** Pedido del comprador con una línea comprada; el repositorio lo devuelve y guarda tal cual. */
    private Order order(OrderStatus status) {
        Order o = new Order();
        o.setId(orderId);
        o.setOrderNumber("NX-1");
        o.setUserId(userId);
        o.setStatus(status);
        o.setTotalCents(9540);
        o.setCurrency("USD");
        List<OrderItem> items = new ArrayList<>();
        items.add(OrderItem.builder().productId(productId).variantId(variantId).quantity(2).build());
        o.setItems(items);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(o));
        when(orderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        return o;
    }

    /** Cobro externo (tarjeta) de ese pedido, en el estado indicado. */
    private Payment orderPayment(PaymentStatus status) {
        Payment p = new Payment();
        p.setId(paymentId);
        p.setUserId(userId);
        p.setStatus(status);
        p.setMethod(PaymentMethod.CARD);
        p.setProviderRef("cs_mock_1");
        p.setAmountUsdCents(9540L);
        p.setPurpose("ORDER_PAYMENT");
        p.setOrderId(orderId);
        when(paymentRepository.findByIdForUpdate(paymentId)).thenReturn(Optional.of(p));
        return p;
    }

    @Test
    @DisplayName("al confirmarse el cobro con tarjeta o PayPal se deja el aviso, con el pedido y en el idioma del comprador")
    void externalChargeLeavesTheNotice() {
        orderPayment(PaymentStatus.PENDING);
        order(OrderStatus.PENDING);

        subject.confirmSucceeded(paymentId, Map.of());

        verify(notificationUseCase).orderPaid(userId, orderId, "NX-1", "it");
    }

    @Test
    @DisplayName("una segunda confirmación del mismo cobro no repite el aviso")
    void theSecondConfirmationDoesNotRepeatTheNotice() {
        orderPayment(PaymentStatus.PENDING);
        order(OrderStatus.PENDING);

        subject.confirmSucceeded(paymentId, Map.of());
        subject.confirmSucceeded(paymentId, Map.of());

        verify(notificationUseCase, times(1)).orderPaid(any(), any(), any(), any());
    }

    @Test
    @DisplayName("un cobro que falla no deja aviso de pago")
    void failedChargeLeavesNoNotice() {
        orderPayment(PaymentStatus.REQUIRES_ACTION);
        order(OrderStatus.PENDING);

        subject.markFailed(paymentId, "card_declined", Map.of());

        verify(notificationUseCase, never()).orderPaid(any(), any(), any(), any());
    }

    @Test
    @DisplayName("al pagar con el saldo del monedero también se deja el aviso con el pedido")
    void balanceChargeLeavesTheNotice() {
        order(OrderStatus.AWAITING_PAYMENT);
        Wallet wallet = new Wallet();
        wallet.setId(UUID.randomUUID());
        when(walletUseCase.getOrCreate(userId)).thenReturn(wallet);

        subject.chargeWalletForOrder(orderId, userId, "idem-1");

        verify(notificationUseCase).orderPaid(userId, orderId, "NX-1", "it");
    }

    @Test
    @DisplayName("un fallo del buzón no tumba el cobro")
    void anInboxFailureDoesNotBreakTheCharge() {
        orderPayment(PaymentStatus.PENDING);
        Order o = order(OrderStatus.PENDING);
        doThrow(new IllegalStateException("buzon caido")).when(notificationUseCase).orderPaid(any(), any(), any(),
                any());

        Payment confirmed = subject.confirmSucceeded(paymentId, Map.of());

        assertThat(confirmed.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(o.getStatus()).isEqualTo(OrderStatus.PAID);
    }
}
