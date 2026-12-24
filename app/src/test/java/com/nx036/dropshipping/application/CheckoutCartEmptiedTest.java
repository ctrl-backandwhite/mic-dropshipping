package com.nx036.dropshipping.application;

import com.nx036.dropshipping.api.dto.PartnerDtos.AddressInput;
import com.nx036.dropshipping.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.application.service.AffiliateProgramService;
import com.nx036.dropshipping.application.service.CartService;
import com.nx036.dropshipping.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.application.service.FulfillmentProviderSelector;
import com.nx036.dropshipping.application.service.OperatorCommissionService;
import com.nx036.dropshipping.application.service.OrderChargeService;
import com.nx036.dropshipping.application.service.OrderEmailService;
import com.nx036.dropshipping.application.service.StockService;
import com.nx036.dropshipping.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.application.service.WebhookDispatcherService;
import com.nx036.dropshipping.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.application.usecase.WalletUseCase;
import com.nx036.dropshipping.application.usecase.impl.OrderUseCaseImpl;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.domain.enums.OrderStatus;
import com.nx036.dropshipping.domain.model.Order;
import com.nx036.dropshipping.domain.model.OrderItem;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.integration.search.OrderIndexer;
import com.nx036.dropshipping.infrastructure.integration.search.OrderSearchService;
import com.nx036.dropshipping.infrastructure.persistence.repository.OrderTrackingEventRepository;
import com.nx036.dropshipping.infrastructure.persistence.repository.ShopConnectionRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.application.service.UnserviceableZoneService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El checkout del cliente y la cesta: quién la vacía y cuándo.
 *
 * <p>Con <b>saldo</b> el cobro ocurre dentro del propio checkout, así que el pedido sale ya PAGADO y lo
 * comprado desaparece de la cesta en el acto. Con <b>tarjeta, PayPal o USDT</b> el checkout solo deja el
 * pedido PENDIENTE —el dinero se cobra después, fuera—, y ahí la cesta no se toca: si se vaciara y el
 * pago se abandonara, la persona se quedaría sin pedido y sin cesta. Esa limpieza la hace el cobro al
 * confirmarse.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CheckoutCartEmptiedTest {

    @Mock
    com.nx036.dropshipping.domain.repository.OrderRepository orderRepository;
    @Mock
    com.nx036.dropshipping.infrastructure.persistence.repository.OrderRepository orderEntityRepository;
    @Mock
    ProductRepository productRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    ShopConnectionRepository shopConnectionRepository;
    @Mock
    UserAddressRepository userAddressRepository;
    @Mock
    WebhookDispatcherService webhooks;
    @Mock
    WalletUseCase walletUseCase;
    @Mock
    NotificationsPublisher notificationsPublisher;
    @Mock
    PricingService pricingService;
    @Mock
    AffiliateProgramService affiliateProgramService;
    @Mock
    StockService stockService;
    @Mock
    PaymentUseCase paymentUseCase;
    @Mock
    OrderEmailService orderEmailService;
    @Mock
    FulfillmentRouter router;
    @Mock
    CheckoutTotalsService checkoutTotalsService;
    @Mock
    OperatorCommissionService operatorCommissionService;
    @Mock
    PromotionService promotionService;
    @Mock
    SupplierPurchaseService supplierPurchaseService;
    @Mock
    OrderTrackingEventRepository trackingRepository;
    @Mock
    OrderIndexer orderIndexer;
    @Mock
    OrderSearchService orderSearchService;
    @Mock
    CartService cartService;

    private final UUID userId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private final UUID productId = UUID.fromString("55555555-5555-5555-5555-555555555555");

    /** Último pedido guardado: el checkout lo relee por id justo después de crearlo. */
    private final AtomicReference<Order> stored = new AtomicReference<>();

    private OrderUseCaseImpl subject;

    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    private final ProductPriceTierRepository tiers = mock(ProductPriceTierRepository.class);

    @BeforeEach
    void setUp() {
        subject = new OrderUseCaseImpl(orderRepository, orderEntityRepository, productRepository, variantRepository,
                userRepository, shopConnectionRepository, userAddressRepository, webhooks, walletUseCase,
                notificationsPublisher,
                mock(com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase.class), pricingService,
                tiers, affiliateProgramService, stockService, paymentUseCase, mock(OrderChargeService.class),
                orderEmailService, router, mock(FulfillmentProviderSelector.class), checkoutTotalsService, subsidies(),
                new CustomsDutyLinesService(null), mock(UnserviceableZoneService.class), operatorCommissionService,
                promotionService, supplierPurchaseService,
                mock(com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService.class),
                trackingRepository, orderIndexer, orderSearchService, cartService);

        ProductEntity p = new ProductEntity();
        p.setId(productId);
        p.setSlug("camisa-roja");
        p.setBasePrice(new BigDecimal("10.00"));
        p.setImages(new ArrayList<>());
        p.setStatus(ProductStatus.ACTIVE);
        when(productRepository.findById(productId)).thenReturn(Optional.of(p));
        when(pricingService.priceFor(any(), any(), anyInt(), any()))
                .thenReturn(new PricedAmount(new BigDecimal("10.00"), new BigDecimal("20.00"), null, "USD", "$", null,
                        null, null, null, null, null, null, null, null));

        when(router.anyReaches("ES")).thenReturn(true);
        when(router.quote(anyString(), any(), anyList())).thenReturn(new ShippingQuote(true, "ES", 0, "YunExpress",
                "Standard", 7, 15, "EU", List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        when(affiliateProgramService.referralDiscountCents(any(), anyLong())).thenReturn(0L);
        CheckoutTotalsService.CheckoutTotals totals = mock(CheckoutTotalsService.CheckoutTotals.class);
        when(totals.blocked()).thenReturn(false);
        when(totals.shippingCents()).thenReturn(0);
        when(totals.taxCents()).thenReturn(0);
        when(totals.totalCents(anyInt())).thenAnswer(i -> i.getArgument(0));
        when(checkoutTotalsService.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), anyList(),
                any(), any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(totals, inv.getArgument(4), null, 1));

        // El pedido guardado se recuerda para que el findById posterior del checkout devuelva ESE pedido.
        when(orderRepository.save(any())).thenAnswer(i -> {
            Order o = i.getArgument(0);
            if (o.getId() == null) {
                o.setId(UUID.randomUUID());
            }
            stored.set(o);
            return o;
        });
        when(orderRepository.findById(any())).thenAnswer(i -> Optional.ofNullable(stored.get()));
    }

    private static MeCheckoutDtoIn peticion(String paymentMethod, UUID productId) {
        MeCheckoutDtoIn req = new MeCheckoutDtoIn();
        req.setShippingAddressInline(new AddressInput("Nombre Apellido", "+34600000000", "cliente@example.com",
                "Calle 1", null, "Madrid", "Madrid", "28001", "ES"));
        req.setItems(List.of(new MeCheckoutDtoIn.Item(productId, null, 2)));
        req.setPaymentMethod(paymentMethod);
        return req;
    }

    /** El pedido que se le pasó a la cesta para limpiar (o el fallo del test si nunca se le pasó). */
    private Order clearedOrder() {
        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(cartService).removePurchased(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("pagando con saldo el pedido sale PAGADO y lo comprado sale de la cesta")
    void payingWithBalanceThePurchasedItemsLeaveTheCart() {
        Order order = subject.checkout(userId, peticion("WALLET", productId), "idem-1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        Order cleared = clearedOrder();
        assertThat(cleared.getUserId()).isEqualTo(userId);
        assertThat(cleared.getItems()).extracting(OrderItem::getProductId).containsExactly(productId);
    }

    /**
     * El cargo al monedero de un pedido lleva SIEMPRE la misma clave, venga por el checkout o por el pago
     * posterior del mismo pedido.
     *
     * <p>Son dos entradas al mismo cobro: {@code POST /me/orders/checkout} con método WALLET y
     * {@code POST /me/orders/{id}/payment-intent?wallet=true}. El monedero deduplica POR CLAVE, así que con
     * dos prefijos distintos —{@code checkout-} y {@code order-charge-}— no deduplica nada y el mismo
     * pedido se debita dos veces. El comentario de {@code PaymentUseCaseImpl} afirma que acotar la clave al
     * pedido hace que dos peticiones concurrentes deduplican; solo es cierto si las DOS usan la misma.
     *
     * <p>El guarda «un pedido ya PAGADO no se vuelve a cobrar» no cubre el solape: las dos transacciones
     * leen el estado antes de que la otra confirme.
     */
    @Test
    @DisplayName("el cargo del checkout con saldo usa la misma clave que el pago posterior del pedido")
    void walletChargeUsesTheOrderCanonicalKey() {
        Order order = subject.checkout(userId, peticion("WALLET", productId), "idem-9");

        ArgumentCaptor<String> clave = ArgumentCaptor.forClass(String.class);
        verify(walletUseCase).charge(any(), anyLong(), any(), clave.capture(), anyString());
        assertThat(clave.getValue()).isEqualTo(WalletUseCase.orderChargeKey(order.getId()));
    }

    /**
     * Con pago externo el pedido nace PENDIENTE: el dinero se cobra fuera y puede no llegar nunca. La
     * cesta se queda tal cual hasta que el cobro se confirme.
     */
    @Test
    @DisplayName("con pago externo el pedido queda PENDIENTE y la cesta no se toca")
    void withExternalPaymentTheCartIsUntouched() {
        Order order = subject.checkout(userId, peticion("CARD", productId), "idem-2");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(cartService, never()).removePurchased(any());
    }

    @Test
    @DisplayName("si el saldo no llega, no hay pedido pagado ni cesta vaciada")
    void ifBalanceIsNotEnoughTheCartIsNotEmptied() {
        doThrow(new BusinessException(ErrorCode.WALLET_INSUFFICIENT_BALANCE)).when(walletUseCase).charge(any(),
                anyLong(), any(), anyString(), anyString());
        MeCheckoutDtoIn req = peticion("WALLET", productId);

        assertThatThrownBy(() -> subject.checkout(userId, req, "idem-3")).isInstanceOf(BusinessException.class);

        verify(cartService, never()).removePurchased(any());
    }

    /**
     * El cobro manda: el saldo ya se ha debitado y el pedido está pagado. Un error limpiando la cesta se
     * registra y se sigue — dejar restos es un mal mucho menor que tumbar una compra ya cobrada.
     */
    @Test
    @DisplayName("un fallo al vaciar la cesta no tumba el checkout pagado con saldo")
    void aFailureEmptyingTheCartDoesNotBreakCheckout() {
        doThrow(new IllegalStateException("la base de datos no responde")).when(cartService).removePurchased(any());

        Order order = subject.checkout(userId, peticion("WALLET", productId), "idem-4");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        verify(walletUseCase).charge(any(), anyLong(), any(), anyString(), anyString());
    }

    /** La bolsa de subvención del envío, real y con su suelo puesto (mide importes, no puede ser un cero). */
    private static com.nx036.dropshipping.pricing.application.service.ProductSubsidyService subsidies() {
        com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService currency = org.mockito.Mockito
                .mock(com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService.class);
        org.mockito.Mockito.lenient()
                .when(currency.toUsd(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new java.math.BigDecimal("5.85"));
        // El país del precio cobra el cargo por partida (UE): el subsidio de arancel va en el precio.
        com.nx036.dropshipping.customs.application.service.CustomsValuationService customs = org.mockito.Mockito
                .mock(com.nx036.dropshipping.customs.application.service.CustomsValuationService.class);
        org.mockito.Mockito.lenient().when(customs.perArticleFeeUsdCents(org.mockito.ArgumentMatchers.any()))
                .thenReturn(500);
        return new com.nx036.dropshipping.pricing.application.service.ProductSubsidyService(currency, customs);
    }
}
