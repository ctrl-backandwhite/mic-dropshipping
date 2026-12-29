package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.AddressInput;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.CreateOrderRequest;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.OrderItemInput;
import com.nx036.dropshipping.orders.application.port.BuyerShops;
import com.nx036.dropshipping.orders.application.port.OrderCarriers;
import com.nx036.dropshipping.orders.application.port.OrderWebhooks;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.orders.application.port.SupplierPurchases;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.orders.application.service.OrderChargeService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.orders.application.usecase.impl.OrderUseCaseImpl;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderUseCaseImplTest {

    @Mock
    OrderRepository orderRepository;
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
    com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase notificationUseCase;
    @Mock
    PricingService pricingService;
    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    @Mock
    ProductPriceTierRepository priceTierRepository;
    @Mock
    ReferralProgram referralProgram;
    @Mock
    com.nx036.dropshipping.orders.application.service.StockService stockService;
    @Mock
    PaymentUseCase paymentUseCase;
    @Mock
    OrderChargeService orderChargeService;
    @Mock
    OrderEmailService orderEmailService;
    @Mock
    FulfillmentProvider cainiao;
    @Mock
    FulfillmentRouter router;
    @Mock
    OrderCarriers carriers;
    @Mock
    CheckoutTotalsService checkoutTotalsService;
    @Mock
    ProductSubsidyService productSubsidyService;

    @Mock
    com.nx036.dropshipping.orders.application.service.OperatorCommissionService operatorCommissionService;
    @Mock
    SupplierPurchases supplierPurchases;

    @org.mockito.Mock
    com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService declarationGroups;
    @Mock
    com.nx036.dropshipping.orders.infrastructure.integration.search.OrderIndexer orderIndexer;
    @Mock
    com.nx036.dropshipping.orders.infrastructure.integration.search.OrderSearchService orderSearchService;

    @org.mockito.Spy
    com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService customsDutyLinesService = new com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService(
            null);

    @InjectMocks
    OrderUseCaseImpl orderUseCase;

    @BeforeEach
    void setup() {
        // Sin bolsas asignadas: estas pruebas no miden la subvención, y un mock sin preparar devolvería
        // null donde el contrato dice que siempre hay dos importes.
        org.mockito.Mockito.lenient().when(productSubsidyService.bagsFor(org.mockito.ArgumentMatchers.any()))
                .thenReturn(com.nx036.dropshipping.pricing.application.service.ProductSubsidyService.Bags.NONE);
        // Por defecto, sin envío en los tests de billing (no altera el total = subtotal).
        lenient().when(router.quote(any(), any(ShippingCarrier.ParcelSpec.class), anyList()))
                .thenReturn(new ShippingQuote(true, "ES", 0, "YunExpress", "Standard", 7, 15, "EU",
                        List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        // Un carrito de más de 2 kg se cotiza en varios bultos (13-dic-2026): misma respuesta.
        lenient().when(router.quoteAllParcels(any(), anyList(), anyList()))
                .thenReturn(new ShippingQuote(true, "ES", 0, "YunExpress", "Standard", 7, 15, "EU",
                        List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        // El cerrojo relee la misma fila: aquí, lo que cada prueba diga que hay guardado.
        lenient().when(orderRepository.findByIdForUpdate(any()))
                .thenAnswer(inv -> orderRepository.findById(inv.getArgument(0)));
        // Por defecto, sin impuesto ni recargo de despacho: total = subtotal + envío, como en los
        // tests de billing existentes. El envío devuelto es el mismo que entra (sin handling fee).
        lenient()
                .when(checkoutTotalsService.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(),
                        anyList(), any(), any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(noCustomsTotals(inv.getArgument(5)),
                        inv.getArgument(4), null, List.of(), 0));
    }

    /**
     * Desglose neutro para los tests de billing: sin impuesto, sin recargo de despacho y sin umbral
     * superado, de modo que el envío cobrado es exactamente la tarifa cotizada.
     */
    private static CheckoutTotalsService.CheckoutTotals noCustomsTotals(int shippingBaseCents) {
        CustomsValuationService.CustomsValuation customs = new CustomsValuationService.CustomsValuation("XX",
                TaxMode.DDP, 0, false, OverThresholdPolicy.SURCHARGE, 0, false, "", false);
        return new CheckoutTotalsService.CheckoutTotals(shippingBaseCents, 0, shippingBaseCents, 0, 0, customs);
    }

    /** DROP-637: the checkout now bills the priced amount (retailUsd) from PricingService. */
    private static PricedAmount priced(String retail) {
        BigDecimal r = retail == null ? null : new BigDecimal(retail);
        return new PricedAmount(r, r, r, "USD", "$", null, null, BigDecimal.ZERO, r, BigDecimal.ZERO, BigDecimal.ZERO,
                null, null, null);
    }

    @Test
    void create_order_with_two_items_computes_totals() {
        UUID productId = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().status(ProductStatus.ACTIVE).basePrice(new BigDecimal("12.50"))
                .moq(1).titleZh("Widget").build();
        product.setId(productId);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(priced("12.50"));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        var req = new CreateOrderRequest("EXT-001",
                new AddressInput("John Doe", "555", "j@x.com", "Line 1", null, "Madrid", "M", "28001", "ES"), null,
                List.of(new OrderItemInput(productId, null, 3)), null);

        Order order = orderUseCase.createOrder(UUID.randomUUID(), null, req);

        assertThat(order.getItems()).hasSize(1);
        assertThat(order.getSubtotalCents()).isEqualTo(3750); // 12.50 * 3
        assertThat(order.getTotalCents()).isEqualTo(3750);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getOrderNumber()).startsWith("NX-");
    }

    /**
     * Destino cuya política aduanera prohíbe vender por encima de su umbral de importación: el pedido se
     * rechaza ANTES de cobrar, en vez de aceptar uno que costaría aranceles y despacho formal no
     * repercutidos al cliente.
     */
    @Test
    void create_order_rejected_when_destination_blocks_over_threshold() {
        UUID productId = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().status(ProductStatus.ACTIVE).basePrice(new BigDecimal("12.50"))
                .moq(1).titleZh("Widget").build();
        product.setId(productId);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(priced("12.50"));
        CustomsValuationService.CustomsValuation blocked = new CustomsValuationService.CustomsValuation("MX",
                TaxMode.DDP, 0, true, OverThresholdPolicy.BLOCK, 0, true, "150 EUR", false);
        when(checkoutTotalsService.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), anyList(),
                any(), any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(
                        new CheckoutTotalsService.CheckoutTotals(0, 0, 0, 0, 0, blocked), inv.getArgument(4), null,
                        List.of(), 0));

        var req = new CreateOrderRequest("EXT-002",
                new AddressInput("John Doe", "555", "j@x.com", "Line 1", null, "CDMX", null, "01000", "MX"), null,
                List.of(new OrderItemInput(productId, null, 3)), null);
        UUID userId = UUID.randomUUID();

        assertThatThrownBy(() -> orderUseCase.createOrder(userId, null, req)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("MX");
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void create_order_fails_if_product_has_no_price() {
        UUID productId = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().status(ProductStatus.ACTIVE).titleZh("noprice").moq(1).build();
        product.setId(productId);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(priced(null));

        var req = new CreateOrderRequest("EXT", new AddressInput("X", null, null, "L1", null, "C", null, "00000", "ES"),
                null, List.of(new OrderItemInput(productId, null, 1)), null);

        UUID partnerAppId = UUID.randomUUID();
        assertThatThrownBy(() -> orderUseCase.createOrder(partnerAppId, null, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", OrderErrorCode.PRODUCT_WITHOUT_PRICE);
    }

    @Test
    void create_order_fails_if_product_missing() {
        UUID productId = UUID.randomUUID();
        when(productRepository.findById(productId)).thenReturn(Optional.empty());

        var req = new CreateOrderRequest("EXT", new AddressInput("X", null, null, "L1", null, "C", null, "00000", "ES"),
                null, List.of(new OrderItemInput(productId, null, 1)), null);

        UUID partnerAppId = UUID.randomUUID();
        assertThatThrownBy(() -> orderUseCase.createOrder(partnerAppId, null, req))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void variant_price_overrides_product_price() {
        UUID productId = UUID.randomUUID();
        UUID variantId = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().status(ProductStatus.ACTIVE).basePrice(new BigDecimal("10"))
                .moq(1).titleZh("p").build();
        product.setId(productId);
        ProductVariantEntity variant = ProductVariantEntity.builder().product(product).price(new BigDecimal("15"))
                .sku("V1").stock(10).active(true).build();
        variant.setId(variantId);

        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(variantRepository.findById(variantId)).thenReturn(Optional.of(variant));
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(priced("15"));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        var req = new CreateOrderRequest("EXT", new AddressInput("X", null, null, "L1", null, "C", null, "00000", "ES"),
                null, List.of(new OrderItemInput(productId, variantId, 2)), null);

        Order order = orderUseCase.createOrder(UUID.randomUUID(), null, req);
        assertThat(order.getSubtotalCents()).isEqualTo(3000); // priced retailUsd 15 * 2 * 100
    }

    @Test
    void createOrder_whenVariantMissing_throwsCartItemUnavailableWithVariantId() {
        // Carrito obsoleto: la variante fue re-importada con otro ID y ya no existe. El checkout debe
        // devolver el código específico CART_ITEM_UNAVAILABLE + el variantId en detail (no un 404 genérico),
        // para que el front identifique y quite la línea rota.
        UUID productId = UUID.randomUUID();
        UUID staleVariantId = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().status(ProductStatus.ACTIVE).basePrice(new BigDecimal("10"))
                .moq(1).titleZh("p").build();
        product.setId(productId);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        when(variantRepository.findById(staleVariantId)).thenReturn(Optional.empty());

        var req = new CreateOrderRequest("EXT", new AddressInput("X", null, null, "L1", null, "C", null, "00000", "ES"),
                null, List.of(new OrderItemInput(productId, staleVariantId, 1)), null);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> orderUseCase.createOrder(UUID.randomUUID(), null, req))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> {
                    org.assertj.core.api.Assertions.assertThat(ex.getCode()).isEqualTo("CART_ITEM_UNAVAILABLE");
                    org.assertj.core.api.Assertions.assertThat(ex.getDetail())
                            .containsExactly(staleVariantId.toString());
                });
    }

    @Test
    void forwardOrder_setsForwardedAndPublishesWebhook() {
        UUID id = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderUseCase.forwardOrder(id);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.FORWARDED);
        verify(orderRepository).save(order);
        verify(webhooks).publish(org.mockito.ArgumentMatchers.eq("order.forwarded"),
                org.mockito.ArgumentMatchers.eq(id.toString()), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void refundOrder_creditsWalletAndMarksRefunded() {
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-1").totalCents(2500)
                .build();
        order.setId(id);
        when(orderChargeService.paidWithBalance(id)).thenReturn(true);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderUseCase.refundOrder(id);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        verify(walletUseCase).deposit(org.mockito.ArgumentMatchers.eq(buyer), org.mockito.ArgumentMatchers.eq(2500L),
                org.mockito.ArgumentMatchers.eq(id), org.mockito.ArgumentMatchers.eq("order-refund-" + id),
                org.mockito.ArgumentMatchers.anyString());
    }

    // ---------------- cancelación por el cliente (cancelMyOrder) ----------------

    @Test
    void cancelMyOrder_paidByWallet_creditsTheWalletAndCancels() {
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-9").totalCents(1500)
                .build();
        order.setId(id);
        when(orderChargeService.paidWithBalance(id)).thenReturn(true);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderUseCase.cancelMyOrder(buyer, id); // sin pago externo: vuelve a la billetera, al instante

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(walletUseCase).deposit(org.mockito.ArgumentMatchers.eq(buyer), org.mockito.ArgumentMatchers.eq(1500L),
                org.mockito.ArgumentMatchers.eq(id), org.mockito.ArgumentMatchers.eq("order-refund-" + id),
                org.mockito.ArgumentMatchers.anyString());
    }

    // El comprador ya no elige destino: lo pagado con tarjeta vuelve a la tarjeta, como cuando cancela el
    // administrador. En preproducción (19-nov-2026) una cancelación pagada con tarjeta se abonó en la
    // billetera porque la pantalla lo preguntaba con «Confirmar/Cancelar», y Stripe seguía con el cobro.
    @Test
    void cancelMyOrder_paidByCard_refundsAtProviderAndLeavesWalletUntouched() {
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-8").totalCents(4000)
                .build();
        order.setId(id);
        com.nx036.dropshipping.orders.domain.model.Payment card = com.nx036.dropshipping.orders.domain.model.Payment
                .builder().id(paymentId).status(com.nx036.dropshipping.orders.domain.enums.PaymentStatus.SUCCEEDED)
                .provider("stripe").build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentUseCase.listOrderPayments(id)).thenReturn(List.of(card));

        orderUseCase.cancelMyOrder(buyer, id);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(paymentUseCase).refundOrderPayment(id, paymentId, 0);
        verify(walletUseCase, never()).deposit(any(), org.mockito.ArgumentMatchers.anyLong(), any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void cancelMyOrder_rejectsWhenNotOwner() {
        UUID id = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(UUID.randomUUID()).build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        UUID otherUser = UUID.randomUUID();
        assertThatThrownBy(() -> orderUseCase.cancelMyOrder(otherUser, id)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void cancelMyOrder_rejectsWhenAlreadyForwarded() {
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.FORWARDED).userId(buyer).build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> orderUseCase.cancelMyOrder(buyer, id)).isInstanceOf(BusinessException.class);
    }

    @Test
    void cancelMyOrder_rejectsWhenSupplierAlreadyBought() {
        // Lo que se vio el 20-ago-2026: el tablero de compras marcaba «COMPRADO» y el pedido seguía
        // ofreciendo «Cancelar pedido», porque el estado del PEDIDO sigue siendo PAGADO hasta que salen
        // TODAS las compras. Cancelar ahí devuelve el dinero al cliente con el género ya pagado en 1688:
        // la pérdida es íntegra y no hay a quién reclamarla.
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-6").totalCents(1500)
                .build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(supplierPurchases.anyBought(id)).thenReturn(true);

        assertThatThrownBy(() -> orderUseCase.cancelMyOrder(buyer, id)).isInstanceOf(BusinessException.class)
                // El CÓDIGO es el contrato: es lo que el front traduce al idioma del comprador.
                .hasFieldOrPropertyWithValue("code", "ORDER_NOT_CANCELLABLE").hasMessageContaining("already purchased");

        assertThat(order.getStatus()).as("el pedido no se toca").isEqualTo(OrderStatus.PAID);
        verify(walletUseCase, never()).deposit(any(), org.mockito.ArgumentMatchers.anyLong(), any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void cancelMyOrder_allowsWhenNothingBoughtYet() {
        // Mientras la compra siga en «por comprar» no se ha gastado nada: el cliente puede echarse atrás.
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-5").totalCents(1500)
                .build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(supplierPurchases.anyBought(id)).thenReturn(false);

        orderUseCase.cancelMyOrder(buyer, id);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void cancelMyOrder_removesPurchasesFromTheBoard() {
        // El tablero de compras se pinta por el estado de la COMPRA, no por el del pedido: si al
        // cancelar no se retiran, el admin sigue viendo la tarjeta y compra en 1688 género de una venta
        // que ya no existe.
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-8").totalCents(1500)
                .build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(supplierPurchases.anyBought(id)).thenReturn(false);

        orderUseCase.cancelMyOrder(buyer, id);

        verify(supplierPurchases).cancelUnbought(org.mockito.ArgumentMatchers.eq(id),
                org.mockito.ArgumentMatchers.anyString());
    }

    // ---------------- cancelación por el admin (cancelOrder): reembolsa si estaba pagado ----------------

    @Test
    void cancelOrder_refundsWhenOrderWasPaid() {
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-7").totalCents(3000)
                .build();
        order.setId(id);
        when(orderChargeService.paidWithBalance(id)).thenReturn(true);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderUseCase.cancelOrder(id);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(walletUseCase).deposit(org.mockito.ArgumentMatchers.eq(buyer), org.mockito.ArgumentMatchers.eq(3000L),
                org.mockito.ArgumentMatchers.eq(id), org.mockito.ArgumentMatchers.eq("order-refund-" + id),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("el correo de reembolso dice la moneda y el método con que se cobró, aunque el pago ya figure reembolsado")
    void cancelOrder_refundEmailUsesTheAlreadyRefundedPayment() {
        // Lo que se rompía (visto en preproducción el 19-nov-2026): un pedido de 19,23 EUR pagado con
        // tarjeta se devolvió a la tarjeta, y el correo decía «$21.18 · Billetera (inmediato)». El correo
        // buscaba el pago SUCCEEDED para saber método y moneda, pero para entonces el reembolso ya lo
        // había pasado a REFUNDED: no lo encontraba y caía a los valores por defecto. El comprador leía
        // que el dinero estaba en un saldo que no tenía, y en otra moneda.
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-19").totalCents(2118)
                .currency("USD").build();
        order.setId(id);
        com.nx036.dropshipping.orders.domain.model.Payment charged = com.nx036.dropshipping.orders.domain.model.Payment
                .builder().id(paymentId).status(com.nx036.dropshipping.orders.domain.enums.PaymentStatus.SUCCEEDED)
                .provider("stripe").method(com.nx036.dropshipping.orders.domain.enums.PaymentMethod.CARD)
                .settlementCurrency("EUR").build();
        com.nx036.dropshipping.orders.domain.model.Payment refunded = com.nx036.dropshipping.orders.domain.model.Payment
                .builder().id(paymentId).status(com.nx036.dropshipping.orders.domain.enums.PaymentStatus.REFUNDED)
                .provider("stripe").method(com.nx036.dropshipping.orders.domain.enums.PaymentMethod.CARD)
                .settlementCurrency("EUR").build();
        com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity orderBuyer = new com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity();
        orderBuyer.setEmail("comprador@example.com");
        orderBuyer.setLanguage("es");
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        // Primero el pago está cobrado; tras el reembolso en el proveedor, ya figura reembolsado.
        when(paymentUseCase.listOrderPayments(id)).thenReturn(List.of(charged)).thenReturn(List.of(refunded));
        when(userRepository.findById(buyer)).thenReturn(Optional.of(orderBuyer));

        orderUseCase.cancelOrder(id);

        verify(paymentUseCase).refundOrderPayment(id, paymentId, 0);
        verify(orderEmailService).refunded(order, "comprador@example.com", "es", false, "EUR", "CARD");
        // Y el mismo hecho en el buzón de la app (categoría PEDIDO, con el pedido): antes solo había correo.
        verify(notificationUseCase).orderRefunded(buyer, id, "NX-19", "es");
    }

    /** Un buzón caído no puede deshacer una cancelación ya reembolsada. */
    @Test
    void cancelOrder_anInboxFailureDoesNotPreventTheRefund() {
        UUID id = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-20").totalCents(1000)
                .currency("USD").build();
        order.setId(id);
        com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity orderBuyer = new com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity();
        orderBuyer.setEmail("comprador@example.com");
        orderBuyer.setLanguage("es");
        when(orderChargeService.paidWithBalance(id)).thenReturn(true);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentUseCase.listOrderPayments(id)).thenReturn(List.of());
        when(userRepository.findById(buyer)).thenReturn(Optional.of(orderBuyer));
        org.mockito.Mockito.doThrow(new IllegalStateException("buzon caido")).when(notificationUseCase)
                .orderRefunded(any(), any(), any(), any());

        orderUseCase.cancelOrder(id);

        verify(orderEmailService).refunded(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(),
                any());
    }

    // ------- cancelar la compra al proveedor = cancelar el pedido (regla del titular, 5-dic-2026) -------

    /**
     * Una compra a proveedor es la compra de TODO el pedido: cancelarla es cancelar el pedido. En PRE
     * (4 y 5-dic-2026) se cancelaron compras desde el tablero y los pedidos siguieron «Pagado», con el
     * cobro intacto y sin reembolso.
     */
    @Test
    void cancellingThePurchaseCancelsAndRefundsTheOrderAndKeepsTheReason() {
        UUID id = UUID.randomUUID();
        UUID purchase = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).orderNumber("NX-4192").totalCents(1736)
                .build();
        order.setId(id);
        when(supplierPurchases.orderIdOf(purchase)).thenReturn(id);
        when(orderChargeService.paidWithBalance(id)).thenReturn(true);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        Order cancelled = orderUseCase.cancelOrderFromPurchase(purchase, "Prueba");

        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(walletUseCase, org.mockito.Mockito.times(1)).deposit(org.mockito.ArgumentMatchers.eq(buyer),
                org.mockito.ArgumentMatchers.eq(1736L), org.mockito.ArgumentMatchers.eq(id),
                org.mockito.ArgumentMatchers.eq("order-refund-" + id), org.mockito.ArgumentMatchers.anyString());
        verify(supplierPurchases).cancelUnbought(org.mockito.ArgumentMatchers.eq(id),
                org.mockito.ArgumentMatchers.anyString());
        // El motivo del admin se queda en ESTA compra, no el genérico del pedido.
        verify(supplierPurchases).cancelPurchase(purchase, "Prueba");
    }

    /**
     * Las compras canceladas antes de esta regla dejaron pedidos cobrados; volver a cancelarlas los cierra.
     * Pero un pedido ya cancelado no se reembolsa dos veces.
     */
    @Test
    void cancellingPurchaseOfACancelledOrderDoesNotRefundAgain() {
        UUID id = UUID.randomUUID();
        UUID purchase = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.CANCELLED).userId(UUID.randomUUID()).totalCents(1736).build();
        order.setId(id);
        when(supplierPurchases.orderIdOf(purchase)).thenReturn(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        orderUseCase.cancelOrderFromPurchase(purchase, "otra vez");

        org.mockito.Mockito.verifyNoInteractions(walletUseCase);
        verify(paymentUseCase, org.mockito.Mockito.never()).refundOrderPayment(any(), any(),
                org.mockito.ArgumentMatchers.anyLong());
        verify(supplierPurchases).cancelPurchase(purchase, "otra vez");
    }

    /** Un pedido ya reembolsado tampoco: pasarlo por cancelOrder lo volvería CANCELLED y perdería el dato. */
    @Test
    void cancellingPurchaseOfARefundedOrderNeitherTouchesNorRefundsIt() {
        UUID id = UUID.randomUUID();
        UUID purchase = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.REFUNDED).userId(UUID.randomUUID()).totalCents(1736).build();
        order.setId(id);
        when(supplierPurchases.orderIdOf(purchase)).thenReturn(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        Order result = orderUseCase.cancelOrderFromPurchase(purchase, "x");

        assertThat(result.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        org.mockito.Mockito.verifyNoInteractions(walletUseCase);
        verify(orderRepository, org.mockito.Mockito.never()).save(any(Order.class));
        verify(supplierPurchases).cancelPurchase(purchase, "x");
    }

    /**
     * Si el reembolso falla, la compra NO se marca: quedaría cancelada con el pedido cobrado, que es
     * justo lo que esta regla viene a evitar. La transacción revierte el resto.
     */
    @Test
    void ifTheRefundFailsThePurchaseIsNotCancelled() {
        UUID id = UUID.randomUUID();
        UUID purchase = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PAID).userId(buyer).totalCents(1736).build();
        order.setId(id);
        when(supplierPurchases.orderIdOf(purchase)).thenReturn(id);
        when(orderChargeService.paidWithBalance(id)).thenReturn(true);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(walletUseCase.deposit(any(), org.mockito.ArgumentMatchers.anyLong(), any(), any(), any()))
                .thenThrow(new IllegalStateException("Stripe caído"));

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> orderUseCase.cancelOrderFromPurchase(purchase, "Prueba"))
                .isInstanceOf(IllegalStateException.class);

        verify(supplierPurchases, org.mockito.Mockito.never()).cancelPurchase(any(), any());
    }

    @Test
    void cancelOrder_noRefundWhenUnpaid() {
        UUID id = UUID.randomUUID();
        Order order = Order.builder().status(OrderStatus.PENDING).userId(UUID.randomUUID()).totalCents(1000).build();
        order.setId(id);
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        orderUseCase.cancelOrder(id);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        org.mockito.Mockito.verifyNoInteractions(walletUseCase);
    }

    /* ======================= pedido mínimo por producto (lote mixto) ======================= */

    /**
     * Producto con el mínimo que se le indique, listo para pedir.
     *
     * <p>Los dobles van en modo indulgente porque los casos de rechazo cortan antes de tarificar ni
     * guardar: exigir que se usen convertiría «se rechazó pronto» en un fallo del test.
     */
    private UUID productWithMoq(int moq) {
        UUID id = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().status(ProductStatus.ACTIVE).basePrice(new BigDecimal("10.00"))
                .moq(moq).titleZh("Lote").build();
        product.setId(id);
        lenient().when(productRepository.findById(id)).thenReturn(Optional.of(product));
        lenient().when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(priced("10.00"));
        lenient().when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        return id;
    }

    /** Variante comprable de un producto, para componer lotes mixtos. */
    private UUID variantOf(UUID productId, String sku) {
        UUID id = UUID.randomUUID();
        ProductVariantEntity variant = ProductVariantEntity.builder()
                .product(productRepository.findById(productId).orElseThrow()).price(new BigDecimal("10")).sku(sku)
                .stock(10).active(true).build();
        variant.setId(id);
        lenient().when(variantRepository.findById(id)).thenReturn(Optional.of(variant));
        return id;
    }

    private CreateOrderRequest orderWith(List<OrderItemInput> items) {
        return new CreateOrderRequest("EXT-MOQ",
                new AddressInput("John Doe", "555", "j@x.com", "Line 1", null, "Madrid", "M", "28001", "ES"), null,
                items, null);
    }

    /**
     * El mínimo se cumple sumando variantes distintas, como el lote mixto de 1688.
     *
     * <p>Dos colores de una unidad cada uno cubren un mínimo de dos: al proveedor le da igual el reparto,
     * solo mira el total. Exigirlo por variante obligaría a comprar el doble de lo necesario.
     */
    @Test
    void minimumIsMetByMixingVariants() {
        UUID product = productWithMoq(2);

        Order order = orderUseCase.createOrder(UUID.randomUUID(), null,
                orderWith(List.of(new OrderItemInput(product, variantOf(product, "ROJO-M"), 1),
                        new OrderItemInput(product, variantOf(product, "AZUL-L"), 1))));

        assertThat(order.getItems()).hasSize(2);
    }

    /** Justo en el mínimo con una sola línea: pasa. Es el borde exacto. */
    @Test
    void exactlyTheMinimumIsAccepted() {
        UUID product = productWithMoq(3);

        Order order = orderUseCase.createOrder(UUID.randomUUID(), null,
                orderWith(List.of(new OrderItemInput(product, null, 3))));

        assertThat(order.getItems()).hasSize(1);
    }

    /** Una unidad por debajo del mínimo: se rechaza antes de cobrar. */
    @Test
    void oneUnitBelowTheMinimumIsRejected() {
        UUID product = productWithMoq(3);

        assertThatThrownBy(() -> orderUseCase.createOrder(UUID.randomUUID(), null,
                orderWith(List.of(new OrderItemInput(product, null, 2))))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("mínimo");
    }

    /**
     * El mínimo es de cada producto por separado.
     *
     * <p>Dos productos distintos con una unidad cada uno suman dos, pero ninguno llega a su propio
     * mínimo: contar el total del pedido dejaría pasar compras que el proveedor rechaza.
     */
    @Test
    void minimumIsNotSharedAcrossDifferentProducts() {
        UUID one = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        for (UUID id : List.of(one, other)) {
            ProductEntity p = ProductEntity.builder().status(ProductStatus.ACTIVE).basePrice(new BigDecimal("10.00"))
                    .moq(2).titleZh("Lote").build();
            p.setId(id);
            lenient().when(productRepository.findById(id)).thenReturn(Optional.of(p));
        }
        lenient().when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(priced("10.00"));
        lenient().when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> orderUseCase.createOrder(UUID.randomUUID(), null,
                orderWith(List.of(new OrderItemInput(one, null, 1), new OrderItemInput(other, null, 1)))))
                .isInstanceOf(BusinessException.class);
    }

    /** Un producto sin mínimo (moq = 1) no impone nada: una unidad basta. */
    @Test
    void withoutMinimumOneUnitIsEnough() {
        UUID product = productWithMoq(1);

        Order order = orderUseCase.createOrder(UUID.randomUUID(), null,
                orderWith(List.of(new OrderItemInput(product, null, 1))));

        assertThat(order.getItems()).hasSize(1);
    }

    /** Pasarse del mínimo no es problema: el mínimo es suelo, no cupo. */
    @Test
    void exceedingTheMinimumIsAccepted() {
        UUID product = productWithMoq(2);

        Order order = orderUseCase.createOrder(UUID.randomUUID(), null,
                orderWith(List.of(new OrderItemInput(product, null, 50))));

        assertThat(order.getItems()).hasSize(1);
    }

    /* ======================= seguridad: lo que se vende y lo que se devuelve ======================= */

    /**
     * El precio y el peso de la línea salen de la VARIANTE. Aceptar la de otro producto dejaba comprar un
     * artículo caro al precio de uno barato (auditoría del 22-dic-2026, crítica).
     */
    @Test
    void aVariantOfAnotherProductIsNotSold() {
        UUID expensive = productWithMoq(1);
        UUID cheap = variantOf(productWithMoq(1), "BARATA");
        CreateOrderRequest req = orderWith(List.of(new OrderItemInput(expensive, cheap, 1)));

        assertThatThrownBy(() -> orderUseCase.createOrder(null, null, req)).isInstanceOf(NotFoundException.class)
                .hasFieldOrPropertyWithValue("code", "CART_ITEM_UNAVAILABLE");
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void aWithdrawnVariantIsNotSold() {
        UUID product = productWithMoq(1);
        UUID variant = variantOf(product, "RETIRADA");
        variantRepository.findById(variant).orElseThrow().setActive(false);
        CreateOrderRequest req = orderWith(List.of(new OrderItemInput(product, variant, 1)));

        assertThatThrownBy(() -> orderUseCase.createOrder(null, null, req)).isInstanceOf(NotFoundException.class);
    }

    private Order savedOrder(OrderStatus status) {
        Order order = Order.builder().status(status).userId(UUID.randomUUID()).orderNumber("NX-S").totalCents(3000)
                .build();
        order.setId(UUID.randomUUID());
        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        lenient().when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        return order;
    }

    /** Un pedido que avanzó sin cobrarse no tiene nada que devolver: abonarlo regalaba saldo. */
    @Test
    void cancellingAShippedUnpaidOrderGivesNoFreeBalance() {
        Order order = savedOrder(OrderStatus.SHIPPED);

        orderUseCase.cancelOrder(order.getId());

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        org.mockito.Mockito.verifyNoInteractions(walletUseCase);
    }

    @Test
    void refundingAnUnpaidOrderIsRejected() {
        Order order = savedOrder(OrderStatus.PENDING);
        UUID id = order.getId();

        assertThatThrownBy(() -> orderUseCase.refundOrder(id)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", "ORDER_NOT_CHARGED");
        org.mockito.Mockito.verifyNoInteractions(walletUseCase);
    }

    /** Cancelar lo ya reembolsado devolvería el dinero otra vez. */
    @Test
    void cancellingARefundedOrderDoesNotReturnMoneyAgain() {
        Order order = savedOrder(OrderStatus.REFUNDED);
        lenient().when(orderChargeService.paidWithBalance(order.getId())).thenReturn(true);

        assertThat(orderUseCase.cancelOrder(order.getId()).getStatus()).isEqualTo(OrderStatus.REFUNDED);
        org.mockito.Mockito.verifyNoInteractions(walletUseCase);
    }

    /** Los pagos se bloquean ANTES que el pedido, como al confirmar un cobro: al revés se bloquean entre ellos. */
    @Test
    void refundLocksPaymentsFirstAndThenTheOrder() {
        Order order = savedOrder(OrderStatus.PENDING);

        orderUseCase.cancelOrder(order.getId());

        org.mockito.InOrder callOrder = org.mockito.Mockito.inOrder(paymentUseCase, orderRepository);
        callOrder.verify(paymentUseCase).lockPayments(order.getId());
        callOrder.verify(orderRepository).findByIdForUpdate(order.getId());
    }

    /** Un operador despachaba un pedido impagado, gastaba su guía y cobraba la comisión de la entrega. */
    @Test
    void onlyTheAdminAdvancesAnUnchargedOrder() {
        UUID id = savedOrder(OrderStatus.PENDING).getId();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("op", "x",
                List.of(new SimpleGrantedAuthority("ROLE_OPERATOR"))));
        try {
            assertThatThrownBy(() -> orderUseCase.forwardOrder(id)).isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", "ORDER_NOT_CHARGED");
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("ad", "x",
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
            assertThat(orderUseCase.forwardOrder(id).getStatus()).isEqualTo(OrderStatus.FORWARDED);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
