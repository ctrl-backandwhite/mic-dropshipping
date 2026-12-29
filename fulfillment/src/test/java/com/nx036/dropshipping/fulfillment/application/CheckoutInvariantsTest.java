package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserAddressEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.AddressInput;
import com.nx036.dropshipping.orders.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.orders.application.port.BuyerShops;
import com.nx036.dropshipping.orders.application.port.OrderWebhooks;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.orders.application.port.SupplierPurchases;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.orders.application.service.OperatorCommissionService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.application.service.StockService;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.orders.application.usecase.impl.OrderUseCaseImpl;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethod;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderIndexer;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderSearchService;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.domain.enums.ShippingErrorCode;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Invariantes del checkout del comprador.
 *
 * <p>Es el paso en el que se cobra, así que aquí se concentran los fallos caros: cobrar dos veces por
 * darle dos veces a "Pagar", cobrar sin poder enviar, o dejar la dirección de otro usuario adjunta a un
 * pedido. También se fija que el saldo sólo se descuenta cuando el método elegido es el monedero: para
 * tarjeta o PayPal el pedido queda pendiente y el cobro lo cierra la pasarela.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CheckoutInvariantsTest {

    @Mock
    com.nx036.dropshipping.orders.domain.repository.OrderRepository orderRepository;
    @Mock
    com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderRepository orderEntityRepository;
    @Mock
    ProductRepository productRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    BuyerShops buyerShops;
    @Mock
    UserAddressRepository userAddressRepository;
    @Mock
    OrderWebhooks webhooks;
    @Mock
    WalletUseCase walletUseCase;
    @Mock
    NotificationsPublisher notificationsPublisher;
    @Mock
    PricingService pricingService;
    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    @Mock
    ProductPriceTierRepository priceTierRepository;
    @Mock
    ReferralProgram referralProgram;
    @Mock
    StockService stockService;
    @Mock
    PaymentUseCase paymentUseCase;
    @Mock
    OrderEmailService orderEmailService;
    @Mock
    FulfillmentProvider fulfillment;
    @Mock
    FulfillmentRouter router;
    @Mock
    CheckoutTotalsService checkoutTotalsService;
    @Mock
    ProductSubsidyService productSubsidyService;
    @Mock
    OperatorCommissionService operatorCommissionService;
    @Mock
    OrderIndexer orderIndexer;
    @Mock
    OrderSearchService orderSearchService;

    @Mock
    SupplierPurchases supplierPurchases;
    @Mock
    PromotionService promotionService;

    @org.mockito.Mock
    com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService declarationGroups;

    @org.mockito.Spy
    com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService customsDutyLinesService = new com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService(
            null);
    @org.mockito.Mock
    com.nx036.dropshipping.shipping.application.service.UnserviceableZoneService unserviceableZoneService;

    @InjectMocks
    private OrderUseCaseImpl subject;

    private final UUID userId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private final UUID productId = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @BeforeEach
    void destinationSupportedByDefault() {
        // El cerrojo del pedido lee lo mismo que findById: los tests preparan el pedido con findById.
        org.mockito.Mockito.lenient().when(orderRepository.findByIdForUpdate(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> orderRepository.findById(inv.getArgument(0)));
        // Sin bolsas asignadas: estas pruebas no miden la subvención, y un mock sin preparar devolvería
        // null donde el contrato dice que siempre hay dos importes.
        org.mockito.Mockito.lenient().when(productSubsidyService.bagsFor(org.mockito.ArgumentMatchers.any()))
                .thenReturn(com.nx036.dropshipping.pricing.application.service.ProductSubsidyService.Bags.NONE);
        when(router.anyReaches(anyString())).thenReturn(true);
    }

    private static AddressInput address(String country) {
        return new AddressInput("Nombre Apellido", "+34600000000", "cliente@example.com", "Calle 1", null, "Madrid",
                "Madrid", "28001", country);
    }

    private MeCheckoutDtoIn request(String method, UUID savedAddressId) {
        MeCheckoutDtoIn req = new MeCheckoutDtoIn();
        req.setPaymentMethod(method);
        req.setShippingAddressId(savedAddressId);
        if (savedAddressId == null) {
            req.setShippingAddressInline(address("ES"));
        }
        MeCheckoutDtoIn.Item item = new MeCheckoutDtoIn.Item();
        item.setProductId(productId);
        item.setQuantity(1);
        req.setItems(List.of(item));
        return req;
    }

    /** Deja el catálogo, el precio y los totales listos para que createOrder llegue al final. */
    private void happyPath(int totalCents) {
        ProductEntity p = new ProductEntity();
        p.setId(productId);
        p.setSlug("reloj");
        p.setBasePrice(new BigDecimal("70.00"));
        p.setImages(new ArrayList<>());
        p.setStatus(ProductStatus.ACTIVE);
        when(productRepository.findById(productId)).thenReturn(Optional.of(p));
        when(pricingService.priceFor(any(), any(), anyInt(), any()))
                .thenReturn(new PricedAmount(new BigDecimal("10.00"), new BigDecimal("40.00"), null, "USD", "$", null,
                        null, null, null, null, null, null, null, null));
        when(router.quote(anyString(), any(), anyList())).thenReturn(new ShippingQuote(true, "ES", 0, "YunExpress",
                "Standard", 7, 15, "EU", List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        when(referralProgram.referralDiscountCents(any(), anyLong())).thenReturn(0L);
        CheckoutTotalsService.CheckoutTotals totals = mock(CheckoutTotalsService.CheckoutTotals.class);
        when(totals.blocked()).thenReturn(false);
        // 40,00 $ de producto; lo que falte hasta el total es envío.
        when(totals.shippingCents()).thenReturn(Math.max(0, totalCents - 4000));
        when(totals.taxCents()).thenReturn(0);
        when(totals.saleTax()).thenReturn(SaleTax.NONE);
        when(checkoutTotalsService.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), anyList(),
                any(), any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(totals, inv.getArgument(4), null, List.of(), 0));
        when(orderRepository.save(any())).thenAnswer(i -> {
            Order o = i.getArgument(0);
            if (o.getId() == null) {
                o.setId(UUID.randomUUID());
            }
            when(orderRepository.findById(o.getId())).thenReturn(Optional.of(o));
            return o;
        });
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setEmail("cliente@example.com");
        user.setLanguage("es");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
    }

    // ---------------------------------------------------------------- producto retirado

    @ParameterizedTest
    @EnumSource(value = ProductStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    void aProductWithdrawnFromCatalogCannotBeBought(ProductStatus withdrawn) {
        // El carrito vive en el navegador del cliente: añade hoy, el administrador lo pausa o lo archiva
        // mañana —el proveedor lo dio de baja, se agotó, no puede venderse— y el cliente termina la
        // compra la semana que viene. Sin esta comprobación el pedido se aceptaba y se COBRABA, con el
        // escaparate sin enseñar ya el producto.
        happyPath(4000);
        ProductEntity p = productRepository.findById(productId).orElseThrow();
        p.setStatus(withdrawn);
        MeCheckoutDtoIn req = request("WALLET", null);
        req.setShippingAddressInline(address("ES"));

        assertThatThrownBy(() -> subject.checkout(userId, req, null)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getCode()).isEqualTo("PRODUCT_UNAVAILABLE"));

        verify(orderRepository, never()).save(any());
        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
    }

    // ---------------------------------------------------------------- destino

    @Test
    void nothingIsChargedIfThatDestinationCannotBeShippedTo() {
        // Cobrar y luego descubrir que no hay transporte deja un reembolso y un cliente enfadado.
        when(router.anyReaches("XX")).thenReturn(false);
        MeCheckoutDtoIn req = request("WALLET", null);
        req.setShippingAddressInline(address("XX"));

        assertThatThrownBy(() -> subject.checkout(userId, req, null)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", ShippingErrorCode.DESTINATION_NOT_SERVED);

        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
    }

    @Test
    void withoutShippingAddressThereIsNoOrder() {
        MeCheckoutDtoIn req = request("WALLET", null);
        req.setShippingAddressInline(null);

        assertThatThrownBy(() -> subject.checkout(userId, req, null)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", ErrorCode.SHIPPING_ADDRESS_REQUIRED);
    }

    @Test
    void anotherUsersSavedAddressCannotBeUsed() {
        // Devolver 404 y no 403: un 403 confirmaría al atacante que esa dirección existe.
        UUID addressId = UUID.randomUUID();
        UserEntity other = new UserEntity();
        other.setId(UUID.randomUUID());
        UserAddressEntity foreign = new UserAddressEntity();
        foreign.setId(addressId);
        foreign.setUser(other);
        when(userAddressRepository.findById(addressId)).thenReturn(Optional.of(foreign));

        MeCheckoutDtoIn req = request("WALLET", addressId);

        assertThatThrownBy(() -> subject.checkout(userId, req, null)).isInstanceOf(NotFoundException.class);
        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
    }

    @Test
    void aNonexistentSavedAddressCreatesNoOrder() {
        UUID addressId = UUID.randomUUID();
        when(userAddressRepository.findById(addressId)).thenReturn(Optional.empty());
        MeCheckoutDtoIn req = request("WALLET", addressId);

        assertThatThrownBy(() -> subject.checkout(userId, req, null)).isInstanceOf(NotFoundException.class);
    }

    // ---------------------------------------------------------------- método de pago

    @Test
    void payingWithBalanceDeductsTheTotalAndLeavesTheOrderPaid() {
        happyPath(9540);

        Order o = subject.checkout(userId, request("WALLET", null), null);

        verify(walletUseCase).charge(eq(userId), eq(9540L), any(), anyString(), anyString());
        assertThat(o.getStatus()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    void withoutSpecifyingMethodItPaysWithBalance() {
        happyPath(9540);

        subject.checkout(userId, request(null, null), null);

        verify(walletUseCase).charge(eq(userId), eq(9540L), any(), anyString(), anyString());
    }

    @Test
    void withCardTheOrderStaysPendingAndBalanceIsUntouched() {
        // El cobro lo cierra la pasarela después; descontar aquí cobraría dos veces.
        happyPath(9540);

        Order o = subject.checkout(userId, request("CARD", null), null);

        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
        assertThat(o.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void withPaypalAndCryptoTheOrderAlsoStaysPending() {
        happyPath(9540);

        assertThat(subject.checkout(userId, request("PAYPAL", null), null).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(subject.checkout(userId, request("USDT", null), null).getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
    }

    // ---------------------------------------------------------------- idempotencia

    @Test
    void retryingTheSameCartReusesTheUnpaidOrderInsteadOfDuplicating() {
        // Un intento abandonado en la pasarela más un reintento no pueden dejar dos pedidos.
        happyPath(9540);
        UUID existingId = UUID.randomUUID();
        CustomerOrderEntity existing = new CustomerOrderEntity();
        existing.setId(existingId);
        Order pending = new Order();
        pending.setId(existingId);
        pending.setOrderNumber("NX-YA-EXISTE");
        pending.setStatus(OrderStatus.PENDING);
        pending.setTotalCents(9540);
        pending.setSubtotalCents(9540);
        pending.setCurrency("USD");
        when(orderEntityRepository.findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(eq(userId),
                eq("carrito-1"), any())).thenReturn(Optional.of(existing));
        when(orderRepository.findById(existingId)).thenReturn(Optional.of(pending));

        Order o = subject.checkout(userId, request("CARD", null), "carrito-1");

        assertThat(o.getId()).isEqualTo(existingId);
        // Ni se vuelve a avisar al comprador ni se devenga otra comisión de afiliado por el mismo pedido.
        verify(notificationsPublisher, never()).orderPlaced(any(), anyString(), anyString(), anyString(), anyString(),
                anyString());
        verify(referralProgram, never()).onOrderPlaced(any(), any(), anyLong(), anyString());
    }

    @Test
    void aNewOrderDoesNotifyTheBuyerAndAccruesCommission() {
        happyPath(9540);
        when(orderEntityRepository.findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(any(), anyString(),
                any())).thenReturn(Optional.empty());

        subject.checkout(userId, request("CARD", null), "carrito-nuevo");

        verify(notificationsPublisher).orderPlaced(any(), anyString(), anyString(), anyString(), anyString(),
                anyString());
        verify(referralProgram).onOrderPlaced(any(), eq(userId), anyLong(), anyString());
    }

    @Test
    void withoutCartKeyEachAttemptCreatesItsOrder() {
        // Sin clave no hay forma de saber que es el mismo carrito; se crea uno nuevo.
        happyPath(9540);

        subject.checkout(userId, request("CARD", null), null);

        verify(orderEntityRepository, never()).findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(any(),
                anyString(), any());
    }

    // ---------------------------------------------------------------- comisión de afiliado

    @Test
    void commissionIsComputedOnProductAmountWithoutShippingOrTax() {
        // Pagar comisión sobre el envío y el IVA sería pagar por dinero que no es margen.
        happyPath(9540);

        subject.checkout(userId, request("CARD", null), null);

        // subtotal 40,00 (1 × 40,00) − descuento 0 = 4000
        verify(referralProgram).onOrderPlaced(any(), eq(userId), eq(4000L), anyString());
    }

    // ---------------------------------------------------------------- un solo pedido sin pagar por comprador

    /** Un pedido anterior del comprador, sin pagar, que {@code findById} y la búsqueda por usuario devuelven. */
    private Order previousOrder(OrderStatus status) {
        Order oldOne = new Order();
        oldOne.setId(UUID.randomUUID());
        oldOne.setOrderNumber("NX-VIEJO");
        oldOne.setUserId(userId);
        oldOne.setStatus(status);
        oldOne.setNotes("Dejar en portería");
        when(orderRepository.findById(oldOne.getId())).thenReturn(Optional.of(oldOne));
        when(orderRepository.findIdsByUserIdAndStatusIn(eq(userId), any())).thenReturn(List.of(oldOne.getId()));
        return oldOne;
    }

    private static Payment cryptoPayment(PaymentStatus status) {
        Payment p = new Payment();
        p.setId(UUID.randomUUID());
        p.setMethod(PaymentMethod.USDT);
        p.setStatus(status);
        return p;
    }

    @Test
    void creatingANewOrderSilentlyCancelsThePreviousUnpaidOne() {
        // PRO, 18-dic-2026: el mismo comprador intentó pagar la misma cesta cuatro veces y quedaron cuatro
        // pedidos en customer_order. Sin esto cada intento abandonado deja un PENDING para siempre.
        happyPath(9540);
        Order oldOne = previousOrder(OrderStatus.PENDING);

        Order newOne = subject.checkout(userId, request("PAYPAL", null), "carrito-2");

        assertThat(oldOne.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(oldOne.getCancelledAt()).isNotNull();
        assertThat(oldOne.getNotes()).contains("Dejar en portería")
                .contains("Sustituido por " + newOne.getOrderNumber());
        assertThat(newOne.getStatus()).isEqualTo(OrderStatus.PENDING);
        // Se anulan sus cobros en curso y se le devuelve el cupón, y NO se avisa a nadie por ello.
        verify(paymentUseCase).cancelPaymentsInProgress(oldOne.getId());
        verify(promotionService).releaseRedemption(oldOne.getId());
        verify(referralProgram).rejectForOrder(oldOne.getId());
        verify(orderEmailService, never()).paymentConfirmed(any(), any(), any(), any(), any());
        verify(notificationsPublisher, times(1)).orderPlaced(any(), anyString(), anyString(), anyString(), anyString(),
                anyString());
    }

    @Test
    void alsoReplacesThePreviousOneInAwaitingPayment() {
        happyPath(9540);
        Order oldOne = previousOrder(OrderStatus.AWAITING_PAYMENT);

        subject.checkout(userId, request("CARD", null), "carrito-2");

        assertThat(oldOne.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void theNewOrderNeverReplacesItself() {
        // La búsqueda por usuario devuelve también el recién creado (ya está guardado): si se cancelara,
        // el comprador se quedaría sin pedido que pagar.
        happyPath(9540);
        when(orderRepository.findIdsByUserIdAndStatusIn(eq(userId), any())).thenAnswer(i -> {
            Order created = orderRepository.save(new Order());
            return List.of(created.getId());
        });

        Order newOne = subject.checkout(userId, request("CARD", null), "carrito-2");

        assertThat(newOne.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void reusingTheOrderByKeyReplacesNothing() {
        // El reintento del MISMO carrito devuelve el pedido que ya existía: cancelar «los demás» aquí
        // sería tocar pedidos que nadie ha reemplazado.
        happyPath(9540);
        UUID existingId = UUID.randomUUID();
        CustomerOrderEntity existing = new CustomerOrderEntity();
        existing.setId(existingId);
        Order pending = new Order();
        pending.setId(existingId);
        pending.setOrderNumber("NX-YA-EXISTE");
        pending.setStatus(OrderStatus.PENDING);
        pending.setTotalCents(9540);
        pending.setSubtotalCents(9540);
        pending.setCurrency("USD");
        when(orderEntityRepository.findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(eq(userId),
                eq("carrito-1"), any())).thenReturn(Optional.of(existing));
        when(orderRepository.findById(existingId)).thenReturn(Optional.of(pending));
        Order other = previousOrder(OrderStatus.PENDING);

        subject.checkout(userId, request("CARD", null), "carrito-1");

        assertThat(other.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(orderRepository, never()).findIdsByUserIdAndStatusIn(any(), any());
        verify(paymentUseCase, never()).cancelPaymentsInProgress(any());
    }

    @Test
    void aCryptoPaymentInProgressPreventsReplacingTheOrder() {
        // El comprador puede estar enviando el depósito USDT: cerrarle el pedido a mitad perdería el dinero.
        happyPath(9540);
        Order oldOne = previousOrder(OrderStatus.AWAITING_PAYMENT);
        when(paymentUseCase.listOrderPayments(oldOne.getId()))
                .thenReturn(List.of(cryptoPayment(PaymentStatus.REQUIRES_ACTION)));

        Order newOne = subject.checkout(userId, request("CARD", null), "carrito-2");

        assertThat(oldOne.getStatus()).isEqualTo(OrderStatus.AWAITING_PAYMENT);
        assertThat(newOne.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(paymentUseCase, never()).cancelPaymentsInProgress(oldOne.getId());
    }

    @Test
    void anExpiredCryptoPaymentDoesNotPreventReplacingTheOrder() {
        happyPath(9540);
        Order oldOne = previousOrder(OrderStatus.AWAITING_PAYMENT);
        when(paymentUseCase.listOrderPayments(oldOne.getId()))
                .thenReturn(List.of(cryptoPayment(PaymentStatus.EXPIRED)));

        subject.checkout(userId, request("CARD", null), "carrito-2");

        assertThat(oldOne.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void anOrderWithPaymentAlreadyChargedIsNotReplaced() {
        // cancelaPagosEnCurso dice que ESE pedido ya tiene un cobro (la confirmación acaba de ganar la
        // carrera): cancelarlo dejaría el dinero cobrado sobre un pedido cerrado.
        happyPath(9540);
        Order oldOne = previousOrder(OrderStatus.PENDING);
        when(paymentUseCase.cancelPaymentsInProgress(oldOne.getId())).thenReturn(true);

        subject.checkout(userId, request("CARD", null), "carrito-2");

        assertThat(oldOne.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(promotionService, never()).releaseRedemption(any());
    }

    @Test
    void aFailureReplacingThePreviousOneDoesNotBreakCheckout() {
        // El pedido nuevo es lo que importa; los viejos los barre la caducidad de 24 h.
        happyPath(9540);
        Order oldOne = previousOrder(OrderStatus.PENDING);
        when(paymentUseCase.cancelPaymentsInProgress(oldOne.getId()))
                .thenThrow(new IllegalStateException("pasarela caída"));

        Order newOne = subject.checkout(userId, request("CARD", null), "carrito-2");

        assertThat(newOne.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void cancelWithoutChargeDoesNotTouchAnOrderNoLongerUnpaid() {
        Order paid = previousOrder(OrderStatus.PAID);

        boolean cancelled = subject.cancelWithoutCharge(paid.getId(), "Caducado sin pago");

        assertThat(cancelled).isFalse();
        assertThat(paid.getStatus()).isEqualTo(OrderStatus.PAID);
        verify(paymentUseCase, never()).cancelPaymentsInProgress(any());
    }

    @Test
    void cancelWithoutChargeAddsTheReasonWithoutErasingBuyerNotes() {
        Order oldOne = previousOrder(OrderStatus.PENDING);
        when(orderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThat(subject.cancelWithoutCharge(oldOne.getId(), "Caducado sin pago")).isTrue();

        assertThat(oldOne.getNotes()).isEqualTo("Dejar en portería | Caducado sin pago");
        verify(supplierPurchases).cancelUnbought(eq(oldOne.getId()), anyString());
    }

    @Test
    void cancelWithoutChargeWithFullNotesAlwaysKeepsTheReason() {
        // La columna admite 2000 caracteres: si las notas del comprador la llenan, lo que se recorta son
        // sus notas, no el motivo; si no, el insert revienta y el pedido no se cancela nunca.
        Order oldOne = previousOrder(OrderStatus.PENDING);
        oldOne.setNotes("x".repeat(2000));
        when(orderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        subject.cancelWithoutCharge(oldOne.getId(), "Caducado sin pago");

        assertThat(oldOne.getNotes()).hasSizeLessThanOrEqualTo(2000).endsWith("| Caducado sin pago");
    }

    /**
     * Carrera de dinero: el comprador paga con saldo el pedido viejo justo mientras se cancela (otra pestaña, o
     * la caducidad). El cobro con saldo no deja un pago en curso que lo delate, así que la cancelación relee el
     * pedido CON CERROJO antes de cerrarlo: si ya está PAID, no lo toca. Sin esto quedaba CANCELLED con el
     * saldo debitado y sin reembolso.
     */
    @Test
    void cancelWithoutChargeDoesNotCloseAnOrderPaidMeanwhile() {
        Order oldOne = previousOrder(OrderStatus.PENDING);
        Order alreadyPaid = new Order();
        alreadyPaid.setId(oldOne.getId());
        alreadyPaid.setStatus(OrderStatus.PAID);
        when(orderRepository.findByIdForUpdate(oldOne.getId())).thenReturn(Optional.of(alreadyPaid));

        assertThat(subject.cancelWithoutCharge(oldOne.getId(), "Caducado sin pago")).isFalse();

        verify(orderRepository, never()).save(any());
        verify(supplierPurchases, never()).cancelUnbought(any(), anyString());
    }
}
