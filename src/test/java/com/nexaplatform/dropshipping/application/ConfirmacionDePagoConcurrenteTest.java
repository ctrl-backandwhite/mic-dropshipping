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
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.PaymentMethod;
import com.nexaplatform.dropshipping.domain.enums.PaymentStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.domain.model.Payment;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.PaymentRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nexaplatform.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Orden de la confirmación de un pago cuando otra transacción pudo adelantarse (webhook y vuelta del comprador).
 *
 * <p>Qué se rompía en PRO (18-dic-2026, 14,32 € cobrados): el pago se leía SIN cerrojo, así que la segunda
 * confirmación lo veía pendiente, repetía el asiento y chocaba con la compra al proveedor ya creada; el
 * comprador veía «No pudimos confirmar el pago» con el dinero cobrado. Ahora el estado se mira DESPUÉS de
 * tomar el cerrojo, y estas pruebas lo simulan con una lectura sin cerrojo que ve «pendiente» y una lectura
 * con cerrojo que ya ve «cobrado».
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ConfirmacionDePagoConcurrenteTest {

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
        subject = new PaymentUseCaseImpl(List.of(gateway), paymentRepository, paymentJpaRepositoryAdapter,
                userRepository, orderRepository, walletUseCase, mock(StripeService.class), auditLogger,
                partnerPlanSyncService, customerSubscriptionUseCase, subscriptionNotificationService,
                new ObjectMapper(), orderEmailService, currencyRateService, new OrderAmounts(currencyRateService),
                stockService, supplierPurchaseService, mock(OpsAlertService.class), mock(OrderChargeService.class),
                cartService, notificationUseCase, new EfectosTrasCommit(null));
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

    /** Lectura sin cerrojo vieja (PENDING) y lectura con cerrojo ya actualizada por la otra transacción. */
    private Payment pagoQueOtraTransaccionYaCobro() {
        Payment viejo = orderPayment(PaymentStatus.PENDING);
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(viejo));
        Payment cobrado = orderPayment(PaymentStatus.SUCCEEDED);
        when(paymentRepository.findByIdForUpdate(paymentId)).thenReturn(Optional.of(cobrado));
        return cobrado;
    }

    @Test
    @DisplayName("la vuelta del comprador con el pago ya cobrado tras el cerrojo no repite compra, stock ni correo")
    void laVueltaTrasElCerrojoNoRepiteElAsiento() {
        pagoQueOtraTransaccionYaCobro();
        order(OrderStatus.PAID);

        Payment devuelto = subject.confirmOrderPayment(userId, orderId, paymentId);

        assertThat(devuelto.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        verify(supplierPurchaseService, never()).planPurchases(any());
        verify(stockService, never()).deductForOrder(any());
        verify(orderEmailService, never()).paymentConfirmed(any(), any(), any(), any(), any());
        verify(notificationUseCase, never()).orderPaid(any(), any(), any(), any());
        verify(auditLogger, never()).log(eq("order_payment.succeeded"), any(), any());
    }

    @Test
    @DisplayName("el webhook con el pago ya cobrado tras el cerrojo tampoco repite el asiento")
    void elWebhookTrasElCerrojoNoRepiteElAsiento() {
        pagoQueOtraTransaccionYaCobro();
        order(OrderStatus.PAID);

        subject.confirmSucceeded(paymentId, Map.of("stripe_payment_intent", "pi_1"));

        verify(supplierPurchaseService, never()).planPurchases(any());
        verify(orderEmailService, never()).paymentConfirmed(any(), any(), any(), any(), any());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("un fallo tardío no pasa a FALLIDO un pago que la otra transacción ya cobró")
    void unFalloTardioNoDeshaceUnCobro() {
        pagoQueOtraTransaccionYaCobro();

        Payment devuelto = subject.markFailed(paymentId, "Stripe: payment_failed", Map.of());

        assertThat(devuelto.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("la confirmación toma el cerrojo antes de decidir: nunca lee el pago sin él")
    void confirmaSiempreConCerrojo() {
        orderPayment(PaymentStatus.PENDING);
        order(OrderStatus.PENDING);

        subject.confirmSucceeded(paymentId, Map.of());

        verify(paymentRepository).findByIdForUpdate(paymentId);
        verify(paymentRepository, never()).findById(paymentId);
    }

    @Test
    @DisplayName("la recarga del monedero ya cobrada tras el cerrojo no acredita otra vez")
    void laRecargaTrasElCerrojoNoAcreditaDeNuevo() {
        Payment cobrado = orderPayment(PaymentStatus.SUCCEEDED);
        cobrado.setPurpose("WALLET_RECHARGE");
        cobrado.setOrderId(null);

        subject.confirmRecharge(userId, paymentId);
        subject.confirmSucceeded(paymentId, Map.of());

        verify(walletUseCase, never()).deposit(any(), anyLong(), any(), any(), any());
    }

    @Test
    @DisplayName("el pago con tarjeta guardada ya cobrado tras el cerrojo no repite el asiento")
    void tarjetaGuardadaTrasElCerrojoNoRepite() throws Exception {
        pagoQueOtraTransaccionYaCobro();
        order(OrderStatus.PAID);

        subject.confirmSavedCardPayment(userId, orderId, paymentId);

        verify(supplierPurchaseService, never()).planPurchases(any());
        verify(orderEmailService, never()).paymentConfirmed(any(), any(), any(), any(), any());
    }
}
