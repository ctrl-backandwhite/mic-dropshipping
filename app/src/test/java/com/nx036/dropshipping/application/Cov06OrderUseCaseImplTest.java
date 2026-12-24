package com.nx036.dropshipping.application;

import com.nx036.dropshipping.api.dto.PartnerDtos.AddressInput;
import com.nx036.dropshipping.api.dto.PartnerDtos.CreateOrderRequest;
import com.nx036.dropshipping.api.dto.PartnerDtos.OrderItemInput;
import com.nx036.dropshipping.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.application.service.AffiliateProgramService;
import com.nx036.dropshipping.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.application.service.FulfillmentProviderSelector;
import com.nx036.dropshipping.application.service.OperatorCommissionService;
import com.nx036.dropshipping.application.service.OrderEmailService;
import com.nx036.dropshipping.application.service.StockService;
import com.nx036.dropshipping.application.service.WebhookDispatcherService;
import com.nx036.dropshipping.application.usecase.OrderUseCase;
import com.nx036.dropshipping.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.application.usecase.WalletUseCase;
import com.nx036.dropshipping.application.usecase.impl.OrderUseCaseImpl;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.domain.enums.OrderStatus;
import com.nx036.dropshipping.domain.model.Order;
import com.nx036.dropshipping.domain.model.OrderItem;
import com.nx036.dropshipping.domain.repository.OrderRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserAddressEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.infrastructure.integration.search.OrderIndexer;
import com.nx036.dropshipping.infrastructure.integration.search.OrderSearchService;
import com.nx036.dropshipping.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.infrastructure.persistence.entity.ShopConnectionEntity;
import com.nx036.dropshipping.infrastructure.persistence.repository.ShopConnectionRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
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
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pedidos: compra desde la web (checkout), transiciones de estado y listados del panel. Lo que se fija
 * aquí es dinero y confianza — lo que se cobra, cuándo se puede cancelar y qué pedidos ve cada uno.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov06OrderUseCaseImplTest {

    @Mock
    OrderRepository orderRepository;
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
    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    @Mock
    ProductPriceTierRepository priceTierRepository;
    @Mock
    AffiliateProgramService affiliateProgramService;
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
    FulfillmentProviderSelector carriers;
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
    com.nx036.dropshipping.application.service.SupplierPurchaseService supplierPurchaseService;

    @org.mockito.Mock
    com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService declarationGroups;

    @org.mockito.Spy
    com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService customsDutyLinesService = new com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService(
            null);
    @org.mockito.Mock
    com.nx036.dropshipping.shipping.application.service.UnserviceableZoneService unserviceableZoneService;

    @Mock
    com.nx036.dropshipping.application.service.OrderChargeService orderChargeService;

    @InjectMocks
    OrderUseCaseImpl useCase;

    /** Almacén en memoria que hace que save()/findById() se comporten como el adaptador real. */
    private final Map<UUID, Order> storedOnes = new HashMap<>();

    @BeforeEach
    void prepare() {
        // Sin bolsas asignadas: estas pruebas no miden la subvención, y un mock sin preparar devolvería
        // null donde el contrato dice que siempre hay dos importes.
        org.mockito.Mockito.lenient().when(productSubsidyService.bagsFor(org.mockito.ArgumentMatchers.any()))
                .thenReturn(com.nx036.dropshipping.pricing.application.service.ProductSubsidyService.Bags.NONE);
        when(router.anyReaches(anyString())).thenReturn(true);
        when(router.quote(any(), any(ShippingCarrier.ParcelSpec.class), anyList()))
                .thenReturn(new ShippingQuote(true, "ES", 0, "YunExpress", "Standard", 7, 15, "EU",
                        List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        when(checkoutTotalsService.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), anyList(),
                any(), any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(neutralTotals(inv.getArgument(5)),
                        inv.getArgument(4), null, 1));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            if (o.getId() == null) {
                o.setId(UUID.randomUUID());
            }
            storedOnes.put(o.getId(), o);
            return o;
        });
        when(orderRepository.findById(any()))
                .thenAnswer(inv -> Optional.ofNullable(storedOnes.get(inv.getArgument(0))));
        when(orderRepository.findByIdForUpdate(any())).thenAnswer(inv -> orderRepository.findById(inv.getArgument(0)));
    }

    /* ============================ checkout ============================ */

    /**
     * Pago con el saldo del monedero: se cobra el total del pedido y la orden nace ya PAGADA, con su
     * correo de confirmación. Es el único método que cobra aquí; los demás salen a la pasarela.
     */
    @Test
    void walletCheckoutChargesTheTotalAndLeavesTheOrderPaid() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("12.50");
        prepareCatalog(product, "12.50");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("comprador@x.com", "es")));

        Order order = useCase.checkout(userId, checkout(product.getId(), 2, "WALLET"), "idem-1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        // La clave de idempotencia del cargo va ACOTADA AL PEDIDO, no a la del cliente: así no se puede
        // reutilizar la misma clave entre pedidos distintos para colar cargos a cero. Y la compone
        // WalletUseCase, no este camino: el pago posterior del mismo pedido entra por otro sitio y antes
        // cada uno usaba su prefijo, de modo que el monedero no deduplicaba y se debitaba dos veces.
        verify(walletUseCase).charge(eq(userId), eq(2500L), any(), eq(WalletUseCase.orderChargeKey(order.getId())),
                anyString());
        // El dinero está cobrado → la mercancía entra en la cola de compras de 1688. Sin esta llamada el
        // freno veía cero compras, trataba el pedido como antiguo y dejaba emitir la guía sin comprar.
        verify(supplierPurchaseService).planPurchases(any(Order.class));
        verify(orderEmailService).paymentConfirmed(any(Order.class), eq("comprador@x.com"), eq("es"), eq("WALLET"));
    }

    /** Tarjeta/PayPal: el pedido queda PENDIENTE y NO se toca el monedero (el cobro va por la pasarela). */
    @Test
    void cardCheckoutDoesNotChargeTheWallet() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("12.50");
        prepareCatalog(product, "12.50");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("comprador@x.com", "es")));

        Order order = useCase.checkout(userId, checkout(product.getId(), 1, "CARD"), null);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
        verify(orderEmailService, never()).paymentConfirmed(any(), anyString(), anyString(), anyString());
        // NO se avisa de nada todavía (15-oct-2026). Decirle «hemos recibido tu pedido» a quien aún no
        // ha pagado anuncia algo que no ha ocurrido: el correo le llegaba mientras seguía en la
        // pantalla de pago, y si abandonaba se quedaba con un aviso de un pedido que nunca existió.
        verify(orderEmailService, never()).placedAwaitingPayment(any(), anyString(), anyString());
        // Y NO se planifican compras todavía: aún no hay dinero cobrado.
        verify(supplierPurchaseService, never()).planPurchases(any());
    }

    /**
     * Mismo carrito reintentado con la MISMA clave de idempotencia: se reutiliza la orden sin pagar en vez
     * de crear un duplicado, no se vuelve a avisar de "pedido recibido" y no se registra otra vez la
     * comisión del afiliado. Sin esto, abandonar la pasarela y reintentar dejaba dos pedidos.
     */
    @Test
    void retryingTheSameCartReusesTheOrderAndDoesNotDuplicateNotices() {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ProductEntity product = producto("12.50");
        Order existing = Order.builder().id(orderId).orderNumber("NX-1").status(OrderStatus.PENDING).currency("USD")
                .subtotalCents(1250).totalCents(1250).items(new ArrayList<>()).build();
        CustomerOrderEntity entity = new CustomerOrderEntity();
        entity.setId(orderId);
        when(orderEntityRepository.findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(eq(userId),
                eq("idem-1"), any())).thenReturn(Optional.of(entity));
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(existing));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("comprador@x.com", "es")));

        useCase.checkout(userId, checkout(product.getId(), 1, "CARD"), "idem-1");

        verify(productRepository, never()).findById(any());
        verify(notificationsPublisher, never()).orderPlaced(any(), anyString(), anyString(), anyString(), anyString(),
                anyString());
        verify(affiliateProgramService, never()).onOrderPlaced(any(), any(), anyLong(), anyString());
    }

    /** La clave de idempotencia se sella en el pedido nuevo; si no, el reintento crearía un duplicado. */
    @Test
    void checkoutStampsTheIdempotencyKeyOnTheNewOrder() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("12.50");
        prepareCatalog(product, "12.50");
        CustomerOrderEntity entity = new CustomerOrderEntity();
        when(orderEntityRepository.findById(any())).thenReturn(Optional.of(entity));

        useCase.checkout(userId, checkout(product.getId(), 1, "CARD"), "  idem-7  ");

        assertThat(entity.getIdempotencyKey()).isEqualTo("idem-7"); // recortada
        verify(orderEntityRepository).save(entity);
    }

    /**
     * La comisión del afiliado se calcula sobre lo que el cliente paga POR EL PRODUCTO (subtotal menos su
     * descuento de referido), nunca sobre envío ni impuestos: si no, se pagaría comisión sobre dinero que
     * la plataforma no ingresa.
     */
    @Test
    void theAffiliateCommissionIsComputedOnTheProductWithoutShippingOrTax() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("100.00");
        prepareCatalog(product, "100.00");
        when(affiliateProgramService.referralDiscountCents(userId, 10000L)).thenReturn(1000L);
        when(router.quote(any(), any(ShippingCarrier.ParcelSpec.class), anyList()))
                .thenReturn(new ShippingQuote(true, "ES", 500, "YUN", "STD", 5, 10, "EU",
                        List.of(new ShippingOption("THPHR", "Global line", 500, 5, 10, "YUNEXPRESS"))));

        useCase.checkout(userId, checkout(product.getId(), 1, "CARD"), null);

        verify(affiliateProgramService).onOrderPlaced(any(), eq(userId), eq(9000L), eq("USD"));
    }

    /** Una dirección guardada de OTRO usuario se responde 404: un 403 confirmaría que existe. */
    @Test
    void anotherUsersSavedAddressIsNotLeakedOrConfirmed() {
        UUID userId = UUID.randomUUID();
        UUID addressId = UUID.randomUUID();
        UserAddressEntity foreign = new UserAddressEntity();
        foreign.setUser(user("otro@x.com", "es"));
        foreign.setCountry("ES");
        when(userAddressRepository.findById(addressId)).thenReturn(Optional.of(foreign));
        MeCheckoutDtoIn req = checkout(UUID.randomUUID(), 1, "CARD");
        req.setShippingAddressInline(null);
        req.setShippingAddressId(addressId);

        assertThatThrownBy(() -> useCase.checkout(userId, req, null)).isInstanceOf(NotFoundException.class);
        verify(orderRepository, never()).save(any(Order.class));
    }

    /** Desde una direccion guardada, el numero de casa y el email de la direccion pasan al pedido. */
    @Test
    void checkoutFromASavedAddressCopiesTheHouseNumberAndItsEmail() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("12.50");
        prepareCatalog(product, "12.50");
        UserEntity account = user("cuenta@x.com", "es");
        account.setId(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(account));
        UUID addressId = UUID.randomUUID();
        UserAddressEntity stored = savedAddress(account, "destinatario@x.com");
        when(userAddressRepository.findById(addressId)).thenReturn(Optional.of(stored));
        MeCheckoutDtoIn req = checkout(product.getId(), 1, "WALLET");
        req.setShippingAddressInline(null);
        req.setShippingAddressId(addressId);

        Order order = useCase.checkout(userId, req, "idem-casa");

        assertThat(order.getShippingHouseNumber()).isEqualTo("221B");
        assertThat(order.getShippingLine1()).isEqualTo("Calle Mayor");
        assertThat(order.getShippingEmail()).isEqualTo("destinatario@x.com");
    }

    /** Una direccion guardada sin email (anterior al campo) usa el de la cuenta del comprador. */
    @Test
    void aSavedAddressWithoutEmailUsesTheBuyerAccountEmail() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("12.50");
        prepareCatalog(product, "12.50");
        UserEntity account = user("cuenta@x.com", "es");
        account.setId(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(account));
        UUID addressId = UUID.randomUUID();
        when(userAddressRepository.findById(addressId)).thenReturn(Optional.of(savedAddress(account, null)));
        MeCheckoutDtoIn req = checkout(product.getId(), 1, "WALLET");
        req.setShippingAddressInline(null);
        req.setShippingAddressId(addressId);

        Order order = useCase.checkout(userId, req, "idem-casa-2");

        assertThat(order.getShippingEmail()).isEqualTo("cuenta@x.com");
    }

    private static UserAddressEntity savedAddress(UserEntity owner, String email) {
        UserAddressEntity stored = new UserAddressEntity();
        stored.setUser(owner);
        stored.setFullName("Ana Pérez");
        stored.setLine1("Calle Mayor");
        stored.setHouseNumber("221B");
        stored.setEmail(email);
        stored.setCity("Madrid");
        stored.setPostalCode("28001");
        stored.setCountry("ES");
        return stored;
    }

    @Test
    void checkoutWithoutShippingAddressIsRejected() {
        UUID userId = UUID.randomUUID();
        MeCheckoutDtoIn req = checkout(UUID.randomUUID(), 1, "CARD");
        req.setShippingAddressInline(null);

        assertThatThrownBy(() -> useCase.checkout(userId, req, null)).isInstanceOf(BusinessException.class);
    }

    /**
     * Destino sin transporte: se rechaza ANTES de crear y cobrar. Descubrirlo después dejaría un cobro
     * hecho que habría que reembolsar a mano.
     */
    @Test
    void nothingIsCreatedOrChargedForADestinationWithoutShipping() {
        UUID userId = UUID.randomUUID();
        when(router.anyReaches("CU")).thenReturn(false);
        MeCheckoutDtoIn req = checkout(UUID.randomUUID(), 1, "WALLET");
        req.setShippingAddressInline(address("CU"));

        assertThatThrownBy(() -> useCase.checkout(userId, req, null)).isInstanceOf(BusinessException.class);
        verify(orderRepository, never()).save(any(Order.class));
        verify(walletUseCase, never()).charge(any(), anyLong(), any(), anyString(), anyString());
    }

    /* ============================ creación de líneas ============================ */

    /**
     * Cota de cantidad por línea: sin ella, {@code precio * cantidad} desbordaba el entero y el pedido se
     * cobraba por una fracción de su valor. Se valida en el dominio, no solo en el DTO.
     */
    @Test
    void anOutOfRangeQuantityPerLineIsRejected() {
        ProductEntity product = producto("10.00");
        CreateOrderRequest cero = orderOf(product.getId(), 0);
        CreateOrderRequest overflowing = orderOf(product.getId(), 100_001);

        assertThatThrownBy(() -> useCase.createOrder(null, null, cero)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("cantidad por línea");
        assertThatThrownBy(() -> useCase.createOrder(null, null, overflowing)).isInstanceOf(BusinessException.class);
        verify(productRepository, never()).findById(any());
    }

    @Test
    void anOrderWithoutLinesIsRejected() {
        CreateOrderRequest empty = new CreateOrderRequest("EXT", address("ES"), null, List.of(), null);

        assertThatThrownBy(() -> useCase.createOrder(null, null, empty)).isInstanceOf(BusinessException.class);
    }

    /**
     * La foto congelada en la línea es la de la VARIANTE comprada (el color que se pidió), y de ella la ya
     * espejada en nuestro almacenamiento antes que la del proveedor, que caduca.
     */
    @Test
    void theLineFreezesTheVariantPhotoBeforeTheProductPhoto() {
        ProductEntity product = producto("10.00");
        product.setImages(new ArrayList<>(List.of(imagen("https://1688/producto.jpg"))));
        ProductVariantEntity variant = ProductVariantEntity.builder().product(product).sku("V1")
                .price(new BigDecimal("10.00")).active(true).imageCdnUrl("https://cdn/variante.jpg")
                .imageSourceUrl("https://1688/variante.jpg").build();
        variant.setId(UUID.randomUUID());
        prepareCatalog(product, "10.00");
        when(variantRepository.findById(variant.getId())).thenReturn(Optional.of(variant));

        Order order = useCase.createOrder(null, null, new CreateOrderRequest("EXT", address("ES"), null,
                List.of(new OrderItemInput(product.getId(), variant.getId(), 1)), null));

        assertThat(order.getItems().get(0).getImageUrlSnapshot()).isEqualTo("https://cdn/variante.jpg");
    }

    /** Sin variante (o sin foto en ella) se congela la primera imagen del producto. */
    @Test
    void withoutVariantTheFirstProductImageIsFrozen() {
        ProductEntity product = producto("10.00");
        product.setImages(new ArrayList<>(List.of(imagen("https://1688/producto.jpg"))));
        prepareCatalog(product, "10.00");

        Order order = useCase.createOrder(null, null, orderOf(product.getId(), 1));

        assertThat(order.getItems().get(0).getImageUrlSnapshot()).isEqualTo("https://1688/producto.jpg");
    }

    /**
     * El título se congela en el idioma del COMPRADOR (no en chino), para que la factura y el correo
     * salgan en un solo idioma coherente.
     */
    @Test
    void theTitleIsFrozenInTheBuyerLanguage() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("10.00");
        product.setTranslations(new ArrayList<>(
                List.of(traduccion(product, "en", "Blue jacket"), traduccion(product, "fr", "Veste bleue"))));
        prepareCatalog(product, "10.00");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("fr@x.com", "fr")));

        Order order = useCase.createOrder(null, userId, orderOf(product.getId(), 1));

        assertThat(order.getItems().get(0).getTitleSnapshot()).isEqualTo("Veste bleue");
    }

    /** Sin traducción en el idioma del comprador se cae a inglés antes que al chino. */
    @Test
    void withoutTranslationInTheirLanguageTheTitleFallsBackToEnglish() {
        UUID userId = UUID.randomUUID();
        ProductEntity product = producto("10.00");
        product.setTranslations(new ArrayList<>(List.of(traduccion(product, "en", "Blue jacket"))));
        prepareCatalog(product, "10.00");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("nl@x.com", "nl")));

        Order order = useCase.createOrder(null, userId, orderOf(product.getId(), 1));

        assertThat(order.getItems().get(0).getTitleSnapshot()).isEqualTo("Blue jacket");
    }

    /** Sin ninguna traducción queda el título chino: es lo único que hay, pero nunca se guarda vacío. */
    @Test
    void withoutAnyTranslationTheChineseTitleRemains() {
        ProductEntity product = producto("10.00");
        prepareCatalog(product, "10.00");

        Order order = useCase.createOrder(null, null, orderOf(product.getId(), 1));

        assertThat(order.getItems().get(0).getTitleSnapshot()).isEqualTo("蓝色外套");
    }

    /* ============================ transiciones de estado ============================ */

    /** "En camino" solo desde "enviado al proveedor": marcarlo antes mentiría al cliente. */
    @Test
    void onlyAnOrderSentToTheSupplierCanBeMarkedOnTheWay() {
        UUID id = UUID.randomUUID();
        Order paid = Order.builder().id(id).status(OrderStatus.PAID).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(paid));

        assertThatThrownBy(() -> useCase.shipOrder(id)).isInstanceOf(BusinessException.class);
        verify(orderRepository, never()).save(any(Order.class));
    }

    /** La entrega solo desde "en camino", y al entregar se acredita la comisión del operador. */
    @Test
    void deliveryCreditsTheOperatorCommission() {
        UUID id = UUID.randomUUID();
        Order enCamino = Order.builder().id(id).status(OrderStatus.SHIPPED).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(enCamino));

        useCase.deliverOrder(id);

        assertThat(enCamino.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(enCamino.getDeliveredAt()).isNotNull();
        verify(operatorCommissionService).recordDelivery(enCamino);
    }

    @Test
    void anOrderNotOnTheWayCannotBeDelivered() {
        UUID id = UUID.randomUUID();
        Order resent = Order.builder().id(id).status(OrderStatus.FORWARDED).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(resent));

        assertThatThrownBy(() -> useCase.deliverOrder(id)).isInstanceOf(BusinessException.class);
        verify(operatorCommissionService, never()).recordDelivery(any());
    }

    /** Cancelar dos veces no reembolsa dos veces: la segunda llamada es un no-op. */
    @Test
    void cancellingACancelledOrderDoesNotRefundAgain() {
        UUID id = UUID.randomUUID();
        Order cancelled = Order.builder().id(id).status(OrderStatus.CANCELLED).userId(UUID.randomUUID())
                .totalCents(1000).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(cancelled));

        useCase.cancelOrder(id);

        verify(orderRepository, never()).save(any(Order.class));
        verify(walletUseCase, never()).deposit(any(), anyLong(), any(), anyString(), anyString());
    }

    /** Reembolsar dos veces tampoco: el segundo intento no genera otro abono. */
    @Test
    void refundingARefundedOrderIsIdempotent() {
        UUID id = UUID.randomUUID();
        Order refunded = Order.builder().id(id).status(OrderStatus.REFUNDED).userId(UUID.randomUUID()).totalCents(1000)
                .build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(refunded));

        useCase.refundOrder(id);

        verify(walletUseCase, never()).deposit(any(), anyLong(), any(), anyString(), anyString());
    }

    /** Un pedido cancelado ya no se reembolsa: el dinero se devolvió al cancelarlo. */
    @Test
    void aCancelledOrderIsNotRefunded() {
        UUID id = UUID.randomUUID();
        Order cancelled = Order.builder().id(id).status(OrderStatus.CANCELLED).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(cancelled));

        assertThatThrownBy(() -> useCase.refundOrder(id)).isInstanceOf(BusinessException.class);
    }

    /** Al cancelar se anula la comisión de afiliado: no se paga comisión por una venta que no existió. */
    @Test
    void cancellingVoidsTheAffiliateCommission() {
        UUID id = UUID.randomUUID();
        Order pending = Order.builder().id(id).status(OrderStatus.PENDING).userId(UUID.randomUUID()).totalCents(1000)
                .build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(pending));

        useCase.cancelOrder(id);

        verify(affiliateProgramService).rejectForOrder(id);
    }

    /* ============================ listados del panel ============================ */

    /** El buscador del panel encuentra por número de pedido, id externo o nombre del destinatario. */
    @Test
    void thePanelSearchLooksAtNumberExternalIdAndRecipient() {
        Order byNumber = adminOrder("NX-100", null, null, OrderStatus.PAID, Instant.now());
        Order byExternalId = adminOrder("NX-200", "SHOPIFY-77", null, OrderStatus.PAID, Instant.now());
        Order byName = adminOrder("NX-300", null, "Ana Pérez", OrderStatus.PAID, Instant.now());
        // Índice caído: el filtrado por texto lo hace el fallback de base de datos, que es donde vive.
        when(orderSearchService.pageIds(any(), any(), any(), anyInt(), anyInt())).thenReturn(Optional.empty());
        when(orderRepository.findAll()).thenReturn(List.of(byNumber, byExternalId, byName));

        assertThat(useCase.pageAdminOrders(null, "nx-100", null, 0, 50).items()).containsExactly(byNumber);
        assertThat(useCase.pageAdminOrders(null, "shopify", null, 0, 50).items()).containsExactly(byExternalId);
        assertThat(useCase.pageAdminOrders(null, "ana", null, 0, 50).items()).containsExactly(byName);
    }

    /** El filtro de estado no distingue mayúsculas y el listado sale del más reciente al más antiguo. */
    @Test
    void thePanelFiltersByStatusAndSortsNewestFirst() {
        Instant now = Instant.now();
        Order old = adminOrder("NX-1", null, null, OrderStatus.PAID, now.minusSeconds(600));
        Order recent = adminOrder("NX-2", null, null, OrderStatus.PAID, now);
        Order otherStatus = adminOrder("NX-3", null, null, OrderStatus.CANCELLED, now);
        when(orderSearchService.pageIds(any(), any(), any(), anyInt(), anyInt())).thenReturn(Optional.empty());
        when(orderRepository.findAll()).thenReturn(List.of(old, recent, otherStatus));

        List<Order> result = useCase.pageAdminOrders("paid", null, null, 0, 50).items();

        assertThat(result).containsExactly(recent, old);
    }

    /** Con el índice disponible la página se sirve de sus ids, respetando su orden y su total. */
    @Test
    void thePanelPageIsServedFromTheIndexWhenAvailable() {
        UUID primero = UUID.randomUUID();
        UUID segundo = UUID.randomUUID();
        Order a = Order.builder().id(primero).status(OrderStatus.PAID).build();
        Order b = Order.builder().id(segundo).status(OrderStatus.PAID).build();
        when(orderSearchService.pageIds(null, null, null, 0, 2))
                .thenReturn(Optional.of(new OrderSearchService.IdPage(List.of(primero, segundo), 57)));
        when(orderRepository.findById(primero)).thenReturn(Optional.of(a));
        when(orderRepository.findById(segundo)).thenReturn(Optional.of(b));

        OrderUseCase.OrderPage pagina = useCase.pageAdminOrders(null, null, null, 0, 2);

        assertThat(pagina.items()).containsExactly(a, b);
        assertThat(pagina.total()).isEqualTo(57);
        verify(orderRepository, never()).findAll();
    }

    /** Un id del índice que ya no está en la base de datos se descarta en vez de romper la página. */
    @Test
    void anIndexIdThatNoLongerExistsIsDiscarded() {
        UUID live = UUID.randomUUID();
        UUID deleted = UUID.randomUUID();
        Order a = Order.builder().id(live).status(OrderStatus.PAID).build();
        when(orderSearchService.pageIds(null, null, null, 0, 10))
                .thenReturn(Optional.of(new OrderSearchService.IdPage(List.of(live, deleted), 2)));
        when(orderRepository.findById(live)).thenReturn(Optional.of(a));
        when(orderRepository.findById(deleted)).thenReturn(Optional.empty());

        assertThat(useCase.pageAdminOrders(null, null, null, 0, 10).items()).containsExactly(a);
    }

    /**
     * Con un filtro calculado el índice NO sirve: no conoce lo que decide el contrato de cada canal. Se
     * filtra en el servidor sobre la lista de la base de datos y la página y el total salen de ESE
     * resultado, no de los del índice.
     */
    @Test
    void aComputedFilterIsPagedOnTheServerWithoutTheIndex() {
        Order withoutChannel = adminOrder("NX-1", null, null, OrderStatus.PAID, Instant.now());
        Order withChannel = adminOrder("NX-2", null, null, OrderStatus.PAID, Instant.now().minusSeconds(60));
        withChannel.setShippingChannelCode("FZZXR");
        Order otherWithoutChannel = adminOrder("NX-3", null, null, OrderStatus.PAID, Instant.now().minusSeconds(120));
        when(orderRepository.findAll()).thenReturn(List.of(withoutChannel, withChannel, otherWithoutChannel));

        OrderUseCase.OrderPage pagina = useCase.pageAdminOrders(null, null, null,
                o -> o.getShippingChannelCode() == null, 0, 1);

        assertThat(pagina.items()).containsExactly(withoutChannel);
        assertThat(pagina.total()).as("el total es el del filtro completo, no el de la página").isEqualTo(2);
        verify(orderSearchService, never()).pageIds(any(), any(), any(), anyInt(), anyInt());
    }

    /** Índice caído: se pagina en memoria y una página fuera de rango devuelve vacío, no una excepción. */
    @Test
    void withoutIndexPagingIsInMemoryAndAnOutOfRangePageIsEmpty() {
        Order one = adminOrder("NX-1", null, null, OrderStatus.PAID, Instant.now());
        when(orderSearchService.pageIds(any(), any(), any(), anyInt(), anyInt())).thenReturn(Optional.empty());
        when(orderRepository.findAll()).thenReturn(List.of(one));

        assertThat(useCase.pageAdminOrders(null, null, null, 0, 10).items()).containsExactly(one);
        assertThat(useCase.pageAdminOrders(null, null, null, 9, 10).items()).isEmpty();
    }

    /**
     * Índice caído: el filtro por componentes de fecha también se aplica en el fallback, con la MISMA
     * semántica que el panel —el «día 15» trae el 15 de cualquier mes, sin exigir año ni mes—. Si el
     * fallback no replicara esto, apagar OpenSearch cambiaría los resultados del filtro.
     */
    @Test
    void withoutIndexTheDayFilterBringsThatDayOfAnyMonth() {
        Order january15 = adminOrder("NX-1", null, null, OrderStatus.PAID, Instant.parse("2026-01-15T10:00:00Z"));
        Order march15 = adminOrder("NX-2", null, null, OrderStatus.PAID, Instant.parse("2026-03-15T10:00:00Z"));
        Order sixteen = adminOrder("NX-3", null, null, OrderStatus.PAID, Instant.parse("2026-03-16T10:00:00Z"));
        when(orderSearchService.pageIds(any(), any(), any(), anyInt(), anyInt())).thenReturn(Optional.empty());
        when(orderRepository.findAll()).thenReturn(List.of(january15, march15, sixteen));

        OrderUseCase.AdminOrderDateFilter onlyDay15 = new OrderUseCase.AdminOrderDateFilter(null, null, null, null, 15);
        List<Order> r = useCase.pageAdminOrders(null, null, onlyDay15, 0, 50).items();

        // Ambos son día 15; se excluye el 16. Orden reciente→antiguo: marzo antes que enero.
        assertThat(r).containsExactly(march15, january15);
    }

    /** Índice caído: el intervalo [desde,hasta] y la combinación año+mes acotan la fecha en el fallback. */
    @Test
    void withoutIndexTheIntervalAndYearMonthBoundTheDate() {
        Order january = adminOrder("NX-1", null, null, OrderStatus.PAID, Instant.parse("2026-01-10T10:00:00Z"));
        Order march = adminOrder("NX-2", null, null, OrderStatus.PAID, Instant.parse("2026-03-10T10:00:00Z"));
        Order march2025 = adminOrder("NX-3", null, null, OrderStatus.PAID, Instant.parse("2025-03-10T10:00:00Z"));
        when(orderSearchService.pageIds(any(), any(), any(), anyInt(), anyInt())).thenReturn(Optional.empty());
        when(orderRepository.findAll()).thenReturn(List.of(january, march, march2025));

        OrderUseCase.AdminOrderDateFilter interval = new OrderUseCase.AdminOrderDateFilter(
                LocalDate.parse("2026-02-01"), LocalDate.parse("2026-04-30"), null, null, null);
        assertThat(useCase.pageAdminOrders(null, null, interval, 0, 50).items()).containsExactly(march);

        OrderUseCase.AdminOrderDateFilter yearMonth = new OrderUseCase.AdminOrderDateFilter(null, null, 2026, 3, null);
        assertThat(useCase.pageAdminOrders(null, null, yearMonth, 0, 50).items()).containsExactly(march);
    }

    /* ============================ detalle ============================ */

    /**
     * Dos líneas del mismo producto y mismo precio se funden en una sumando cantidades, y se conserva el
     * SKU resuelto: era el artefacto que inflaba el número de artículos del pedido en el panel.
     */
    @Test
    void theAdminDetailMergesDuplicateLinesOfTheSameProduct() {
        UUID id = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        OrderItem withoutSku = OrderItem.builder().productId(productId).unitPriceCents(1000).quantity(1)
                .lineTotalCents(1000).titleSnapshot("sin sku").build();
        OrderItem withSku = OrderItem.builder().productId(productId).unitPriceCents(1000).quantity(2)
                .lineTotalCents(2000).skuSnapshot("SKU-A").titleSnapshot("con sku").build();
        Order order = Order.builder().id(id).status(OrderStatus.PAID)
                .items(new ArrayList<>(List.of(withoutSku, withSku))).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        Order detail = useCase.getAdminOrderDetail(id, "es");

        assertThat(detail.getItems()).hasSize(1);
        assertThat(detail.getItems().get(0).getQuantity()).isEqualTo(3);
        assertThat(detail.getItems().get(0).getLineTotalCents()).isEqualTo(3000);
        assertThat(detail.getItems().get(0).getSkuSnapshot()).isEqualTo("SKU-A");
    }

    /** Precios distintos = artículos distintos: fundirlos cambiaría el importe del pedido. */
    @Test
    void linesWithDifferentPriceAreNotMerged() {
        UUID id = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        OrderItem cheap = OrderItem.builder().productId(productId).unitPriceCents(1000).quantity(1).build();
        OrderItem cara = OrderItem.builder().productId(productId).unitPriceCents(1500).quantity(1).build();
        Order order = Order.builder().id(id).status(OrderStatus.PAID).items(new ArrayList<>(List.of(cheap, cara)))
                .build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        assertThat(useCase.getAdminOrderDetail(id, "es").getItems()).hasSize(2);
    }

    /** El título de cada línea se resuelve al idioma pedido; si no existe, inglés y luego lo congelado. */
    @Test
    void theLineTitleResolvesToTheRequestedLanguageWithItsFallbackChain() {
        UUID id = UUID.randomUUID();
        OrderItem inTheirLanguage = OrderItem.builder().productId(UUID.randomUUID()).unitPriceCents(100)
                .productTitles(Map.of("es", "Chaqueta", "en", "Jacket")).build();
        OrderItem soloIngles = OrderItem.builder().productId(UUID.randomUUID()).unitPriceCents(200)
                .productTitles(Map.of("en", "Jacket")).build();
        OrderItem onlyFrozen = OrderItem.builder().productId(UUID.randomUUID()).unitPriceCents(300)
                .titleSnapshot("Congelado").build();
        OrderItem soloChino = OrderItem.builder().productId(UUID.randomUUID()).unitPriceCents(400)
                .productTitleZh("蓝色外套").build();
        Order order = Order.builder().id(id).userId(UUID.randomUUID()).status(OrderStatus.PAID)
                .items(new ArrayList<>(List.of(inTheirLanguage, soloIngles, onlyFrozen, soloChino))).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));

        Order detail = useCase.getMyOrderDetail(order.getUserId(), id, "ES");

        assertThat(detail.getItems()).extracting(OrderItem::getTitleSnapshot).containsExactly("Chaqueta", "Jacket",
                "Congelado", "蓝色外套");
    }

    /** El detalle de un pedido AJENO se responde 404: no se filtra la existencia de pedidos de otros. */
    @Test
    void theDetailOfAnotherUsersOrderIs404() {
        UUID id = UUID.randomUUID();
        Order someoneElses = Order.builder().id(id).userId(UUID.randomUUID()).items(new ArrayList<>()).build();
        when(orderRepository.findById(id)).thenReturn(Optional.of(someoneElses));
        UUID intruder = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.getMyOrderDetail(intruder, id, "es")).isInstanceOf(NotFoundException.class);
    }

    /**
     * Cada cliente solo ve SUS pedidos, del más reciente al más antiguo, y se piden POR USUARIO: antes era
     * {@code findAll()} de la tienda entera filtrado en memoria, y cada visita a «Mis pedidos» leía toda la
     * tabla.
     */
    @Test
    void eachCustomerOnlySeesOwnOrdersNewestFirst() {
        UUID userId = UUID.randomUUID();
        Instant now = Instant.now();
        Order mine1 = Order.builder().id(UUID.randomUUID()).userId(userId).placedAt(now.minusSeconds(60)).build();
        Order mine2 = Order.builder().id(UUID.randomUUID()).userId(userId).placedAt(now).build();
        when(orderRepository.findByUserId(userId)).thenReturn(List.of(mine1, mine2));

        assertThat(useCase.listMyOrders(userId)).containsExactly(mine2, mine1);
        verify(orderRepository, never()).findAll();
    }

    /**
     * Los intentos que nunca se cobraron no salen en «Mis pedidos»: PENDING y CANCELLED sin dinero movido.
     * Qué se rompía en PRO (18-dic): el comprador veía cuatro pedidos de la misma cesta, tres de ellos
     * abandonados en PayPal, y no sabía cuál era el bueno. Un AWAITING_PAYMENT (USDT esperando su depósito)
     * sí se enseña, y un CANCELLED que sí movió dinero (pagado y reembolsado) tampoco puede desaparecer.
     */
    @Test
    void myOrdersHidesThoseNeverChargedAndKeepsTheChargedOnes() {
        UUID userId = UUID.randomUUID();
        Order pending = myOrder(userId, "NX-PEND", OrderStatus.PENDING, "2026-12-01T10:00:00Z");
        Order replaced = myOrder(userId, "NX-SUST", OrderStatus.CANCELLED, "2026-12-02T10:00:00Z");
        Order refunded = myOrder(userId, "NX-REEM", OrderStatus.CANCELLED, "2026-12-03T10:00:00Z");
        Order awaitingUsdt = myOrder(userId, "NX-USDT", OrderStatus.AWAITING_PAYMENT, "2026-12-04T10:00:00Z");
        Order paid = myOrder(userId, "NX-PAGO", OrderStatus.PAID, "2026-12-05T10:00:00Z");
        when(orderRepository.findByUserId(userId)).thenReturn(List.of(pending, replaced, refunded, awaitingUsdt, paid));
        when(orderRepository.findIdsWithMoneyMoved(any())).thenReturn(List.of(refunded.getId()));

        assertThat(useCase.listMyOrders(userId)).extracting(Order::getOrderNumber).containsExactly("NX-PAGO", "NX-USDT",
                "NX-REEM");
    }

    /**
     * La exportación de datos personales entrega TODO lo que guardamos del comprador, también los intentos sin
     * cobrar que «Mis pedidos» oculta: ocultar no es borrar.
     */
    @Test
    void theDataExportAlsoSeesTheAttemptsThatMyOrdersHides() {
        UUID userId = UUID.randomUUID();
        Order pending = myOrder(userId, "NX-PEND", OrderStatus.PENDING, "2026-12-01T10:00:00Z");
        Order replaced = myOrder(userId, "NX-SUST", OrderStatus.CANCELLED, "2026-12-02T10:00:00Z");
        Order paid = myOrder(userId, "NX-PAGO", OrderStatus.PAID, "2026-12-05T10:00:00Z");
        when(orderRepository.findByUserId(userId)).thenReturn(List.of(pending, replaced, paid));

        assertThat(useCase.listAllMyOrders(userId)).extracting(Order::getOrderNumber).containsExactly("NX-PAGO",
                "NX-SUST", "NX-PEND");
        verify(orderRepository, never()).findIdsWithMoneyMoved(any());
    }

    @Test
    void thePageAndYearsOfMyOrdersDoNotCountHiddenOnesEither() {
        // Un desplegable con un año en el que solo hay pedidos ocultos llevaría a una lista vacía.
        UUID userId = UUID.randomUUID();
        when(orderRepository.findByUserId(userId))
                .thenReturn(List.of(myOrder(userId, "NX-A", OrderStatus.PAID, "2026-03-01T10:00:00Z"),
                        myOrder(userId, "NX-B", OrderStatus.PENDING, "2025-03-01T10:00:00Z"),
                        myOrder(userId, "NX-C", OrderStatus.CANCELLED, "2024-03-01T10:00:00Z")));
        when(orderRepository.findIdsWithMoneyMoved(any())).thenReturn(List.of());

        OrderUseCase.MyOrderPage p = useCase.pageMyOrders(userId, null, null, null, null, 0, 50);

        assertThat(p.total()).isEqualTo(1);
        assertThat(p.years()).containsExactly(2026);
    }

    @Test
    void theDetailOfAHiddenOrderIsStillAccessibleById() {
        // La página de vuelta del pago consulta el pedido por id aunque ya esté cerrado.
        UUID userId = UUID.randomUUID();
        Order cancelled = Order.builder().id(UUID.randomUUID()).userId(userId).status(OrderStatus.CANCELLED)
                .items(new ArrayList<>()).build();
        when(orderRepository.findById(cancelled.getId())).thenReturn(Optional.of(cancelled));

        assertThat(useCase.getMyOrderDetail(userId, cancelled.getId(), "es")).isSameAs(cancelled);
    }

    /* ============================ «Mis pedidos» paginado ============================ */

    private Order myOrder(UUID userId, String numero, OrderStatus status, String instant) {
        return Order.builder().id(UUID.randomUUID()).userId(userId).orderNumber(numero).status(status)
                .placedAt(Instant.parse(instant)).build();
    }

    @Test
    void theMyOrdersPageBringsOnlyTheRequestedSliceAndTheRealTotal() {
        UUID userId = UUID.randomUUID();
        List<Order> mine = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            mine.add(myOrder(userId, "NX-" + i, OrderStatus.PAID,
                    Instant.parse("2026-01-01T00:00:00Z").plusSeconds(i * 3600L).toString()));
        }
        when(orderRepository.findByUserId(userId)).thenReturn(mine);

        OrderUseCase.MyOrderPage third = useCase.pageMyOrders(userId, null, null, null, null, 2, 50);

        // 120 pedidos de 50 en 50: la tercera página tiene los 20 más antiguos.
        assertThat(third.total()).isEqualTo(120);
        assertThat(third.items()).hasSize(20);
        assertThat(third.items().get(0).getOrderNumber()).isEqualTo("NX-19");
    }

    @Test
    void statusAndTextFiltersApplyBeforePagingAndTheTotalIsFiltered() {
        UUID userId = UUID.randomUUID();
        when(orderRepository.findByUserId(userId))
                .thenReturn(List.of(myOrder(userId, "NX-1792096047-9325", OrderStatus.PAID, "2026-10-15T20:27:00Z"),
                        myOrder(userId, "NX-1795086394-2785", OrderStatus.CANCELLED, "2026-11-19T11:06:00Z"),
                        myOrder(userId, "NX-1795101894-5642", OrderStatus.CANCELLED, "2026-11-19T15:24:00Z")));
        // Estos dos cancelados SÍ se cobraron (y se reembolsaron): por eso siguen en el historial.
        when(orderRepository.findIdsWithMoneyMoved(any())).thenAnswer(i -> List.copyOf(i.getArgument(0)));

        assertThat(useCase.pageMyOrders(userId, "CANCELLED", null, null, null, 0, 50).total()).isEqualTo(2);
        assertThat(useCase.pageMyOrders(userId, "paid", null, null, null, 0, 50).total()).isEqualTo(1);
        OrderUseCase.MyOrderPage byText = useCase.pageMyOrders(userId, null, " 9325 ", null, null, 0, 50);
        assertThat(byText.items()).extracting(Order::getOrderNumber).containsExactly("NX-1792096047-9325");
        assertThat(useCase.pageMyOrders(userId, "CANCELLED", "9325", null, null, 0, 50).total()).isZero();
    }

    @Test
    void datesAreReadInTheViewersTimeZone() {
        // Las 23:30 del 3 de diciembre en Bogotá son las 04:30 del 4 en UTC. Para quien compra en Colombia,
        // ese pedido es «del día 3»; leído en UTC aparecía en el día siguiente y el filtro no lo encontraba.
        UUID userId = UUID.randomUUID();
        when(orderRepository.findByUserId(userId))
                .thenReturn(List.of(myOrder(userId, "NX-1", OrderStatus.PAID, "2026-12-04T04:30:00Z")));
        OrderUseCase.AdminOrderDateFilter day3 = new OrderUseCase.AdminOrderDateFilter(null, null, 2026, 12, 3);
        OrderUseCase.AdminOrderDateFilter upTo3 = new OrderUseCase.AdminOrderDateFilter(null, LocalDate.of(2026, 12, 3),
                null, null, null);

        assertThat(useCase.pageMyOrders(userId, null, null, day3, ZoneId.of("America/Bogota"), 0, 50).total())
                .isEqualTo(1);
        assertThat(useCase.pageMyOrders(userId, null, null, upTo3, ZoneId.of("America/Bogota"), 0, 50).total())
                .isEqualTo(1);
        assertThat(useCase.pageMyOrders(userId, null, null, day3, null, 0, 50).total()).isZero();
    }

    @Test
    void theDropdownYearsComeFromAllOrdersNotFromThePage() {
        UUID userId = UUID.randomUUID();
        when(orderRepository.findByUserId(userId))
                .thenReturn(List.of(myOrder(userId, "NX-A", OrderStatus.PAID, "2026-03-01T10:00:00Z"),
                        myOrder(userId, "NX-B", OrderStatus.PAID, "2025-03-01T10:00:00Z"),
                        myOrder(userId, "NX-C", OrderStatus.CANCELLED, "2026-05-01T10:00:00Z")));
        when(orderRepository.findIdsWithMoneyMoved(any())).thenAnswer(i -> List.copyOf(i.getArgument(0)));

        // Filtrando por «cancelado» la página solo trae uno de 2026, pero el desplegable sigue ofreciendo 2025.
        OrderUseCase.MyOrderPage p = useCase.pageMyOrders(userId, "CANCELLED", null, null, null, 0, 50);

        assertThat(p.items()).hasSize(1);
        assertThat(p.years()).containsExactly(2026, 2025);
    }

    @Test
    void aPageBeyondTheEndIsEmptyWithTheTotal() {
        UUID userId = UUID.randomUUID();
        when(orderRepository.findByUserId(userId))
                .thenReturn(List.of(myOrder(userId, "NX-1", OrderStatus.PAID, "2026-03-01T10:00:00Z")));

        OrderUseCase.MyOrderPage p = useCase.pageMyOrders(userId, null, null, null, null, 7, 50);

        assertThat(p.items()).isEmpty();
        assertThat(p.total()).isEqualTo(1);
    }

    /* ============================ enriquecido y varios ============================ */

    /** El panel enseña el email del cliente y su tienda conectada, que viven en otros agregados. */
    @Test
    void theOrderIsEnrichedWithTheCustomerEmailAndStore() {
        UUID id = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Order order = Order.builder().id(id).userId(userId).status(OrderStatus.PAID).build();
        ShopConnectionEntity store = new ShopConnectionEntity();
        store.setShopHandle("mi-tienda");
        when(orderRepository.findById(id)).thenReturn(Optional.of(order));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("cliente@x.com", "es")));
        when(shopConnectionRepository.findByUser_IdOrderByCreatedAtDesc(userId)).thenReturn(List.of(store));

        Order detail = useCase.getAdminOrderDetail(id, "es");

        assertThat(detail.getCustomerEmail()).isEqualTo("cliente@x.com");
        assertThat(detail.getShopName()).isEqualTo("mi-tienda");
        assertThat(detail.getShopHandle()).isEqualTo("mi-tienda");
    }

    /** Alta manual del admin con un email que no existe: 404 en vez de crear el pedido sin cliente. */
    @Test
    void manualCreationWithUnknownEmailIs404() {
        when(userRepository.findByEmail("nadie@x.com")).thenReturn(Optional.empty());
        CreateOrderRequest req = orderOf(UUID.randomUUID(), 1);

        assertThatThrownBy(() -> useCase.createManualOrder("nadie@x.com", req)).isInstanceOf(NotFoundException.class);
        verify(orderRepository, never()).save(any(Order.class));
    }

    /** Los pedidos de demostración están prohibidos salvo que el entorno los habilite expresamente. */
    @Test
    void demoOrdersAreForbiddenByDefault() {
        assertThatThrownBy(() -> useCase.createDemoOrder()).isInstanceOf(AccessDeniedException.class);
        verify(productRepository, never()).findAll();
    }

    /** Habilitados pero sin catálogo activo, se avisa de que no hay producto en vez de crear un pedido vacío. */
    @Test
    void withoutActiveProductNoDemoOrderIsCreated() {
        ReflectionTestUtils.setField(useCase, "demoOrdersEnabled", true);
        when(productRepository.findAll()).thenReturn(List.of());

        assertThatThrownBy(() -> useCase.createDemoOrder()).isInstanceOf(NotFoundException.class);
    }

    /* ============================ helpers ============================ */

    /** Desglose neutro: sin impuesto ni recargo de despacho, para que el total sea subtotal + envío. */
    private static CheckoutTotalsService.CheckoutTotals neutralTotals(int shippingCents) {
        CustomsValuationService.CustomsValuation customs = new CustomsValuationService.CustomsValuation("XX",
                TaxMode.DDP, 0, false, OverThresholdPolicy.SURCHARGE, 0, false, "", false);
        return new CheckoutTotalsService.CheckoutTotals(shippingCents, 0, shippingCents, 0, 0, customs);
    }

    private static PricedAmount precio(String retail) {
        BigDecimal r = new BigDecimal(retail);
        return new PricedAmount(r, r, r, "USD", "$", null, null, BigDecimal.ZERO, r, BigDecimal.ZERO, BigDecimal.ZERO,
                null, null, null);
    }

    private static ProductEntity producto(String priceCny) {
        ProductEntity p = ProductEntity.builder().status(ProductStatus.ACTIVE).slug("chaqueta").titleZh("蓝色外套").moq(1)
                .basePrice(new BigDecimal(priceCny)).images(new ArrayList<>()).translations(new ArrayList<>()).build();
        p.setId(UUID.randomUUID());
        return p;
    }

    private void prepareCatalog(ProductEntity product, String retailUsd) {
        when(productRepository.findById(product.getId())).thenReturn(Optional.of(product));
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenReturn(precio(retailUsd));
    }

    private static ProductImageEntity imagen(String sourceUrl) {
        return ProductImageEntity.builder().sourceUrl(sourceUrl).position(0).build();
    }

    private static ProductTranslationEntity traduccion(ProductEntity p, String lang, String title) {
        return ProductTranslationEntity.builder().product(p).language(lang).title(title).build();
    }

    private static UserEntity user(String email, String language) {
        UserEntity u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setEmail(email);
        u.setLanguage(language);
        return u;
    }

    private static AddressInput address(String pais) {
        return new AddressInput("Ana Pérez", "555", "ana@x.com", "Calle 1", null, "Madrid", "M", "28001", pais);
    }

    private static CreateOrderRequest orderOf(UUID productId, int quantity) {
        return new CreateOrderRequest("EXT", address("ES"), null,
                List.of(new OrderItemInput(productId, null, quantity)), null);
    }

    private static MeCheckoutDtoIn checkout(UUID productId, int quantity, String method) {
        MeCheckoutDtoIn req = new MeCheckoutDtoIn();
        req.setShippingAddressInline(address("ES"));
        MeCheckoutDtoIn.Item item = new MeCheckoutDtoIn.Item();
        item.setProductId(productId);
        item.setQuantity(quantity);
        req.setItems(List.of(item));
        req.setPaymentMethod(method);
        return req;
    }

    private static Order adminOrder(String numero, String external, String recipient, OrderStatus status,
            Instant date) {
        return Order.builder().id(UUID.randomUUID()).orderNumber(numero).externalOrderId(external)
                .shippingFullName(recipient).status(status).placedAt(date).items(new ArrayList<>()).build();
    }
}
