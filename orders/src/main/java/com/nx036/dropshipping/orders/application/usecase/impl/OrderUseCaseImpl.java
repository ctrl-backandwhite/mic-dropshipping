package com.nx036.dropshipping.orders.application.usecase.impl;

import com.nx036.dropshipping.catalog.application.service.CustomsDataCheck;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.ErrorMessages;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.application.service.Texts;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.common.infrastructure.security.SecurityUtils;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.identity.application.service.PostalCodeCheck;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserAddressEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.AddressInput;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.CreateOrderRequest;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.OrderItemInput;
import com.nx036.dropshipping.orders.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.orders.application.port.BuyerShops;
import com.nx036.dropshipping.orders.application.port.OrderCarriers;
import com.nx036.dropshipping.orders.application.port.OrderCompanions;
import com.nx036.dropshipping.orders.application.port.OrderWebhooks;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.orders.application.port.SupplierPurchases;
import com.nx036.dropshipping.orders.application.service.CartService;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.orders.application.service.OperatorCommissionService;
import com.nx036.dropshipping.orders.application.service.OrderAmounts;
import com.nx036.dropshipping.orders.application.service.OrderChargeService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.application.service.RefundPolicy;
import com.nx036.dropshipping.orders.application.service.StockService;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.enums.OrderMessage;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethod;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderIndexer;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderSearchService;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderTrackingEventEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.PromotionEntity;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ShippingOptionResolver;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import com.nx036.dropshipping.shipping.application.service.UnserviceableZoneService;
import com.nx036.dropshipping.shipping.domain.enums.NoShippingReason;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import com.nx036.dropshipping.shipping.domain.enums.ShippingErrorCode;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Customer-order use case. Operates on the {@link Order} domain model and delegates
 * persistence to the domain port. Cross-aggregate read enrichment (customer email,
 * shop name/handle, supplier name) is filled here and carried on the model, mirroring
 * {@code Category.productCount}. Logic moved verbatim out of the legacy
 * {@code OrderService}, preserving the checkout / lifecycle / notification semantics.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderUseCaseImpl implements OrderUseCase {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String ORDER_NOT_FOUND = "Order not found";
    private static final String WALLET = "WALLET";
    /** Un pedido solo está «sin pagar» —y es cancelable sin cobro— en estos dos estados. */
    private static final List<OrderStatus> UNPAID = List.of(OrderStatus.PENDING, OrderStatus.AWAITING_PAYMENT);
    /** Tope del campo {@code notes} (columna de 2000). */
    private static final int MAX_NOTES = 2000;

    private static final SecureRandom RNG = new SecureRandom();

    /**
     * Cota superior por línea de pedido. Blinda el cálculo del importe frente al desbordamiento de
     * enteros (todo el pipeline de céntimos es {@code int}): sin esta cota, una cantidad enorme hacía
     * que {@code unitCents * quantity} desbordara a un positivo pequeño y la orden se cobraba por una
     * fracción de su valor real. Se valida a nivel de dominio (cubre checkout, admin y partner) además
     * de en el DTO. 100.000 uds/línea es holgado para cualquier pedido legítimo.
     */
    private static final int MAX_LINE_QUANTITY = 100_000;

    /** Peso máximo por bulto (y por guía): 2 kg desde el 13-dic-2026, decisión del titular. */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.envio.max-peso-por-bulto-gramos:2000}")
    private int maxWeightPerParcel = 2000;
    /** Valor máximo declarado por bulto: el MISMO tope que usan la aduana y la emisión de guías. */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.yunexpress.max-parcel-value-cents:0}")
    private int maxValuePerParcel;
    /** Divisor del peso volumétrico con que se reparte para cotizar: el MISMO que la vista previa del checkout. */
    @org.springframework.beans.factory.annotation.Value("${nexadrop.envio.divisor-volumetrico-por-bulto:8000}")
    private int volumetricDivisor = 8000;
    private static final Duration MAX_CRYPTO_WAIT = Duration.ofDays(3);

    private final OrderRepository orderRepository;
    // Repo JPA de la entidad (mismo nombre simple que el puerto de dominio → FQN): se usa
    // solo para la idempotencia a nivel de orden (buscar reutilizable + sellar el idem).
    private final com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderRepository orderEntityRepository;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final UserRepository userRepository;
    private final BuyerShops buyerShops;
    private final UserAddressRepository userAddressRepository;
    private final OrderWebhooks webhooks;
    private final WalletUseCase walletUseCase;
    private final NotificationsPublisher notificationsPublisher;
    /** El buzón de la aplicación; el publicador de arriba solo saca el evento al bus. */
    private final NotificationUseCase notificationUseCase;
    private final PricingService pricingService;
    /** Los tramos por cantidad, para cobrar el precio que la ficha promete a partir de N unidades. */
    private final ProductPriceTierRepository priceTierRepository;
    private final ReferralProgram referralProgram;
    private final StockService stockService;
    private final PaymentUseCase paymentUseCase;
    private final OrderChargeService orderChargeService;
    private final OrderEmailService orderEmailService;
    /**
     * Cotiza preguntando a TODOS los transportistas que puedan llevar el pedido. El proveedor de arriba
     * se queda para lo que todavía va por uno solo; la cotización ya no puede ir por ahí.
     */
    private final FulfillmentRouter router;
    private final OrderCarriers carriers;
    private final CheckoutTotalsService checkoutTotalsService;
    private final ProductSubsidyService productSubsidyService;
    private final CustomsDutyLinesService customsDutyLinesService;
    private final UnserviceableZoneService unserviceableZoneService;
    private final OperatorCommissionService operatorCommissionService;
    private final PromotionService promotionService;
    private final SupplierPurchases supplierPurchases;
    /** De dónde sale la descripción con la que se declara cada línea: el grupo aprobado, o el título. */
    private final CustomsDeclarationGroupService declarationGroups;
    /** Timeline del pedido: los pasos que marca una persona también tienen que verse ahí. */
    private final OrderTrackingEventRepository trackingRepository;
    private final OrderIndexer orderIndexer;
    private final OrderSearchService orderSearchService;
    /** La cesta sincronizada: lo comprado sale de ella en cuanto el pedido queda PAGADO. */
    private final CartService cartService;

    /** Con qué pedidos viaja uno. Sin ese servicio, cada pedido viaja solo. */
    private OrderCompanions companions = OrderCompanions.NONE;

    @Autowired(required = false)
    void setCompanions(OrderCompanions companions) {
        this.companions = companions;
    }

    @Value("${nexadrop.demo.orders-enabled:false}")
    private boolean demoOrdersEnabled;

    @Override
    @Transactional
    public Order createOrder(UUID partnerAppId, UUID userId, CreateOrderRequest req) {
        return newOrder(partnerAppId, userId, req);
    }

    @Override
    @Transactional
    public Order createShopOrder(UUID shopConnectionId, UUID userId, CreateOrderRequest req) {
        // Una tienda reintenta el mismo aviso si no le contestamos a tiempo, y una petición firmada se puede
        // reenviar tal cual: la referencia de la tienda identifica el pedido y el segundo aviso recibe el primero.
        orderEntityRepository.awaitTurn("tienda:" + shopConnectionId + ":" + req.externalOrderId());
        Optional<CustomerOrderEntity> alreadyCreated = orderEntityRepository
                .findFirstByShopConnectionIdAndExternalOrderId(shopConnectionId, req.externalOrderId());
        if (alreadyCreated.isPresent()) {
            return orderRepository.findById(alreadyCreated.get().getId())
                    .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        }
        requireServiceableDestination(req.shippingAddress());
        Order created = newOrder(null, userId, req);
        orderEntityRepository.findById(created.getId()).ifPresent(e -> {
            e.setShopConnectionId(shopConnectionId);
            orderEntityRepository.save(e);
        });
        return created;
    }

    /**
     * Alta del pedido. El cuerpo vive aquí, sin anotación, porque los demás flujos de alta (manual, partner,
     * demo, checkout) lo invocan dentro de su propia transacción: llamando al método público desde dentro de
     * la clase el proxy de Spring no interviene y su {@code @Transactional} sería una promesa vacía.
     */
    private Order newOrder(UUID partnerAppId, UUID userId, CreateOrderRequest req) {
        if (req.items() == null || req.items().isEmpty()) {
            throw new BusinessException(ErrorCode.CART_EMPTY);
        }

        // Origen de la orden: si la petición viene por una integración (Shopify/WooCommerce/API de partners)
        // el filtro de canal marcó INTEGRATION; el checkout propio de la web/app queda STOREFRONT → PLATFORM.
        // Determina la comisión del operador (10% propias / 5% integradas).
        String orderSource = PricingChannelHolder.get() == PriceRuleChannel.INTEGRATION ? "INTEGRATION" : "PLATFORM";
        Order order = Order.builder().orderNumber(generateOrderNumber()).partnerAppId(partnerAppId).userId(userId)
                .source(orderSource).externalOrderId(req.externalOrderId()).status(OrderStatus.PENDING).currency("USD")
                .notes(req.notes()).placedAt(Instant.now()).items(new ArrayList<>()).build();

        applyAddress(order, req.shippingAddress(), false);
        if (req.billingAddress() != null) {
            applyAddress(order, req.billingAddress(), true);
        }

        // Idioma del pedido = idioma del usuario (para snapshotear el título del producto en su idioma, no en
        // chino). Así la factura/email salen en un único idioma coherente. Sin usuario → español por defecto.
        String orderLang = userId != null
                ? userRepository.findById(userId).map(u -> u.getLanguage()).filter(l -> l != null && !l.isBlank())
                        .orElse("es")
                : "es";

        int subtotal = 0;
        ParcelAggregator parcel = new ParcelAggregator();
        GrossSubtotal gross = new GrossSubtotal();
        // Gross (precio de tarifa) acumulado POR PRODUCTO: base para acotar un cupón con alcance
        // PRODUCT/CATEGORY solo a las líneas que alcanza (ver applyTotals).
        Map<UUID, Integer> grossByProduct = new HashMap<>();
        /** Margen de ganancia por producto, en céntimos: el techo de lo que un cupón puede descontar. */
        Map<UUID, Integer> marginByProduct = new HashMap<>();
        UUID appliedCoupon = null;
        // EL MARGEN VA POR EL PAÍS DEL COMPRADOR, NO POR EL DEL DESTINO. NO LO CAMBIES SIN LEER ESTO.
        //
        // Regla de negocio (decisión del dueño, 18-ago-2026): quien se registra en México ve y paga
        // precio de México aunque envíe el paquete a España; para pagar el precio español hay que
        // registrarse en España. El país del comprador es el que trae la cabecera `X-Country` que pone
        // el front, y ya está en PricingCountryHolder cuando se llega aquí (PricingCountryFilter), que
        // es exactamente el mismo que usan la ficha del catálogo y la vista previa del checkout. Por eso
        // aquí NO se toca: preciar el pedido con otro país es lo que hacía que se enseñara un total y se
        // cobrara otro (23,19 $ enseñados contra 22,66 $ cobrados, visto certificando en local).
        //
        // Antes esto pisaba el holder con `order.getShippingCountry()`. Se hizo por seguridad, y el
        // riesgo era real: `X-Country` la manda el navegador, así que un comprador podía declarar el
        // país de menor margen y pagar de menos. YA NO es así (PricingCountryFilter): a quien tiene
        // sesión se le cobra por `users.country` (dato de la base, no manipulable) y la cabecera solo
        // cuenta para invitados, tras la geolocalización del CDN. Ficha, vista previa y cobro leen el
        // mismo holder, así que coinciden. Única excepción, a propósito: un ADMIN que manda un
        // `X-Country` ISO-2 válido ve y cobra por ESE país (selector del escaparate, 17-dic-2026);
        // no es una vía de abuso porque exige el rol de administrador.
        //
        // El IVA y el arancel son otra cosa y NO dependen de esto: los fija la aduana del destino y se
        // calculan con `order.getShippingCountry()` explícito, más abajo, en checkoutTotalsService.
        //
        // Lo fija OrderMarginCountryTest; ese test falla si alguien vuelve a pisar el país aquí.
        // Unidades de cada producto en TODO el pedido, para resolver el tramo por cantidad (23-sep-2026).
        // Se cuenta igual que el pedido mínimo —sumando las líneas del mismo producto— porque el lote se
        // compone mezclando variantes: a quien se lleva cien unidades en dos tallas hay que hacerle el
        // mismo precio que a quien se lleva cien de una, que es lo que le cuesta al proveedor.
        Map<UUID, Integer> unitsPerProduct = new HashMap<>();
        for (OrderItemInput itemReq : req.items()) {
            unitsPerProduct.merge(itemReq.productId(), Math.max(0, itemReq.quantity()), Integer::sum);
        }
        // Las escaleras de todos los productos de golpe: una consulta en vez de una por línea.
        Map<UUID, List<ProductPriceTierEntity>> ladders = unitsPerProduct.isEmpty()
                ? Map.of()
                : priceTierRepository.findByProductIdInOrderByMinQtyAsc(unitsPerProduct.keySet()).stream()
                        .collect(Collectors.groupingBy(x -> x.getProduct().getId()));
        // Subtotal que admite descuento: el de arriba menos las líneas cobradas a precio de mayoreo. Es
        // la base del descuento de referido, por la misma regla que deja el cupón fuera del mayoreo.
        int discountableSubtotal = 0;
        for (OrderItemInput itemReq : req.items()) {
            OrderItem line = buildLine(itemReq, orderLang, parcel, gross, grossByProduct, marginByProduct,
                    order.getShippingCountry(), unitsPerProduct, ladders);
            order.getItems().add(line);
            subtotal = Math.addExact(subtotal, line.getLineTotalCents());
            if (!pricingService.isWholesalePrice(ladders.getOrDefault(itemReq.productId(), List.of()),
                    unitsPerProduct.getOrDefault(itemReq.productId(), itemReq.quantity()))) {
                discountableSubtotal = Math.addExact(discountableSubtotal, line.getLineTotalCents());
            }
        }
        requireMinimumOrderQuantities(order.getItems());
        appliedCoupon = applyTotals(order, userId, subtotal, discountableSubtotal, gross.cents(), parcel,
                req.couponCode(), grossByProduct, marginByProduct, req.shippingOptionCode(), req.shippingCarrier());

        Order saved = orderRepository.save(order);
        // El canje se apunta con el pedido ya guardado: si el guardado falla, el cupón no se gasta.
        if (appliedCoupon != null) {
            // Solo lo del cupón: el descuento del pedido lleva sumado también el descuento por la compra.
            int purchase = saved.getPurchaseDiscountCents() == null ? 0 : saved.getPurchaseDiscountCents();
            promotionService.recordUse(appliedCoupon, userId, saved.getId(), saved.getDiscountCents() - purchase);
        }
        orderIndexer.indexOrder(saved.getId()); // auto-sync del índice al crear la orden
        return saved;
    }

    /**
     * Construye una línea del pedido a partir de lo pedido, congelando precio, coste y textos.
     *
     * <p>Todo lo que se guarda aquí es una FOTO del momento de la compra: si mañana cambia el precio, el
     * título o la imagen del producto, la línea vendida sigue diciendo lo que se vendió.
     */
    /**
     * Suma de las líneas a precio SIN rebajar.
     *
     * <p>Es la referencia contra la que se mide un cupón: si se midiera contra el subtotal ya
     * rebajado, el cupón se aplicaría ENCIMA de la rebaja y los dos descuentos se acumularían.
     */
    private static final class GrossSubtotal {
        private int cents;

        void add(int amount) {
            cents = Math.addExact(cents, amount);
        }

        int cents() {
            return cents;
        }
    }

    private OrderItem buildLine(OrderItemInput itemReq, String orderLang, ParcelAggregator parcel, GrossSubtotal gross,
            Map<UUID, Integer> grossByProduct, Map<UUID, Integer> marginByProduct, String shippingCountry,
            Map<UUID, Integer> unitsPerProduct, Map<UUID, List<ProductPriceTierEntity>> ladders) {
        // Cantidad dentro de un rango sano ANTES de calcular importes. Cierra el desbordamiento de
        // enteros del cobro (unitCents * quantity) y rechaza cantidades ≤ 0 aunque el DTO no valide.
        if (itemReq.quantity() <= 0 || itemReq.quantity() > MAX_LINE_QUANTITY) {
            throw new BusinessException(ErrorCode.INVALID_QUANTITY, String.valueOf(MAX_LINE_QUANTITY));
        }
        ProductEntity product = productRepository.findById(itemReq.productId())
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND)
                        .because(String.valueOf(itemReq.productId())));
        // Un producto retirado no se vende, aunque la línea siga en un carrito viejo. El carrito vive en
        // el navegador del cliente: añade hoy, el administrador pausa o archiva mañana —porque el
        // proveedor lo dio de baja, porque se agotó o porque no puede venderse— y el cliente compra la
        // semana que viene. Sin esta comprobación el pedido se aceptaba y se cobraba igual, y el
        // escaparate ni siquiera enseñaba ya el producto.
        if (product.getStatus() != ProductStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.PRODUCT_UNAVAILABLE, orderTitle(product, orderLang));
        }
        ProductVariantEntity variant = itemReq.variantId() == null
                ? null
                : variantRepository.findById(itemReq.variantId())
                        // Variante inexistente (carrito obsoleto: el catálogo se re-importó y la variante
                        // cambió de ID). Código específico + variantId en detail para que el checkout
                        // identifique y quite del carrito la línea rota, en vez de un 404 genérico.
                        // Una variante de OTRO producto o retirada se trata igual: el precio y el peso salen de la
                        // variante, así que aceptarla dejaba comprar un artículo caro al precio de uno barato.
                        .filter(v -> v.isActive() && product.getId().equals(v.getProduct().getId()))
                        .orElseThrow(() -> new NotFoundException(ErrorCode.CART_ITEM_UNAVAILABLE)
                                .withDetail(List.of(itemReq.variantId().toString())));

        // Dropshipping: NO rechazamos por stock. La plataforma no mantiene inventario propio; el
        // proveedor abastece bajo demanda (stock efectivamente ilimitado), así que un pedido siempre
        // se puede aceptar y el stock mostrado no se agota. El número de stock es solo informativo.

        // DROP-637: charge the PRICED amount (raw supplier price → USD → margin), not the raw
        // CNY value. The order currency is USD, so we bill retailUsd — the same figure the
        // storefront showed — instead of the stored 14.90 CNY mis-billed as $14.90.
        // El precio del TRAMO que corresponde a las unidades de este producto en el pedido. Antes se
        // tarificaba sin mirar la cantidad, así que la tabla de cantidades de la ficha anunciaba una
        // rebaja por volumen que el cobro no aplicaba: se enseñaba «1000+ → 5,14 €» y se cobraban 5,78 €.
        int productUnits = unitsPerProduct.getOrDefault(itemReq.productId(), itemReq.quantity());
        PricedAmount priced = pricingService.priceFor(product, variant, productUnits,
                ladders.getOrDefault(product.getId(), List.of()));
        BigDecimal unitPrice = priced.retailUsd();
        if (unitPrice == null) {
            throw new BusinessException(OrderErrorCode.PRODUCT_WITHOUT_PRICE, product.getSlug());
        }
        // El precio de línea debe COINCIDIR con el precio que ve el usuario en el catálogo/carrito. El
        // catálogo redondea a 2 decimales al céntimo MÁS CERCANO (HALF_UP, ver CurrencyRateService), así
        // que el cobro usa el MISMO redondeo → catálogo == carrito == cobro, sin céntimos de más ni de menos.
        //
        // Este setScale NO es un segundo redondeo: `retailUsd` ya llega con 2 decimales desde
        // PricingService (base + IVA + envío, cada uno redondeado al céntimo). En dólares —la moneda
        // canónica— el precio unitario ES el precio con dos decimales, y multiplicarlo por la cantidad da
        // el importe exacto. Que sea así está fijado a propósito en CheckoutFlowIT: un coste de 10,0050 $
        // vale 10,01 $ la unidad y 7 unidades cuestan 70,07 $, no 70,04 $. El redondeo que sí se
        // multiplicaba —y cobraba de más— era el de la conversión a la moneda del cliente, y ese vive
        // ahora en OrderAmounts.lineSubtotal, que convierte el importe de la línea entero.
        int unitCents = unitPrice.setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact();
        int costCents = priced.costUsd() != null
                ? priced.costUsd().multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue()
                : unitCents;
        // DROP: coste en YUAN (CNY) congelado al crear la orden = precio del proveedor (variante o base),
        // SIEMPRE en CNY (los productos se persisten solo en CNY). Base de la comisión del operador (15%).
        BigDecimal cnyUnit = variant != null && variant.getPrice() != null
                ? variant.getPrice()
                : product.getBasePrice();
        long costCnyCents = cnyUnit != null
                ? cnyUnit.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).longValueExact()
                : 0L;
        // Importe de la línea EN DÓLARES. Aquí no hay conversión de divisa, así que multiplicar el
        // unitario canónico es exacto por definición (ver la nota de unitCents); el importe en la moneda
        // del cliente se deriva de este número, una sola vez, en OrderAmounts.lineSubtotal.
        //
        // multiplyExact: si el producto se saliera de rango (int), lanza en vez de envolver a un
        // valor pequeño (que se cobraría de menos). Con MAX_LINE_QUANTITY nunca ocurre en la práctica.
        int lineTotal = Math.multiplyExact(unitCents, itemReq.quantity());
        // Precio de tarifa (antes de la rebaja automática). Cuando el producto no está en promoción
        // coincide con el de venta, así que la resta que mide la rebaja da cero.
        BigDecimal withoutPromotion = priced.originalRetailUsd() != null ? priced.originalRetailUsd() : unitPrice;
        int lineGross = Math.multiplyExact(
                withoutPromotion.setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact(),
                itemReq.quantity());
        gross.add(lineGross);
        // ALCANCE DE LOS DESCUENTOS (regla del titular, 25-sep-2026): una línea que se está cobrando a
        // precio de MAYOREO no entra en el alcance del cupón. El escalón por cantidad ya es el descuento
        // que concede el proveedor por volumen; un cupón encima descuenta dos veces sobre el margen más
        // estrecho del catálogo. Se deja fuera del mapa, no a cero, para que un cupón con alcance
        // PRODUCT/CATEGORY que SOLO alcance líneas de mayoreo no descuente nada en vez de descontar
        // sobre las demás.
        //
        // Al gross total (gross.add) sí suma, y tiene que seguir sumando: ese acumulado sirve para medir
        // cuánto rebajó ya la promoción automática, y una línea de mayoreo aporta lo mismo al bruto que
        // al neto, así que no altera esa medida.
        if (!pricingService.isWholesalePrice(ladders.getOrDefault(product.getId(), List.of()), productUnits)) {
            grossByProduct.merge(product.getId(), lineGross, Integer::sum);
            // EL TECHO DEL CUPÓN: el margen de ganancia de esta línea (28-sep-2026). Un cupón no puede
            // descontar más margen del que hay, o vendería por debajo del precio base —y por debajo de
            // lo que se paga en China—. Las campañas ya lo tenían resuelto con el suelo; el cupón va
            // por otro camino y hasta hoy su único tope era «no más que el subtotal», que solo impide
            // que el pedido quede en negativo.
            marginByProduct.merge(product.getId(), lineMargin(priced, itemReq.quantity()), Integer::sum);
        }

        parcel.add(product, variant, itemReq.quantity(), unitCents);
        return OrderItem.builder().productId(product.getId()).variantId(variant != null ? variant.getId() : null)
                .titleSnapshot(orderTitle(product, orderLang)).imageUrlSnapshot(snapshotImage(product, variant))
                .skuSnapshot(variant != null ? variant.getSku() : null).unitPriceCents(unitCents).costCents(costCents)
                .uncoveredDutyCents(
                        productSubsidyService.uncoveredDutyCents(product, shippingCountry, PricingCountryHolder.get()))
                .costCnyCents(costCnyCents).quantity(itemReq.quantity()).lineTotalCents(lineTotal)
                // Se congela AQUÍ la descripción con la que se va a declarar, con el mismo país del
                // arancel que usa checkoutTotalsService. Si el grupo se aprueba después de cobrar, este
                // pedido seguirá contando por lo que se declaró: es lo que impide que la vista previa
                // cuente una línea y el despacho cuente dos.
                .declaredDescription(declarationGroups.describeFor(product, shippingCountry))
                .declaredDescriptionZh(declarationGroups.describeZhFor(product, shippingCountry)).build();
    }

    /**
     * Exige el pedido mínimo de cada producto, sumando TODAS sus líneas.
     *
     * <p>Se cuenta por producto y no por línea a propósito: el lote se compone mezclando variantes —dos
     * colores, o dos tallas—, igual que en 1688, y el proveedor solo mira cuántas unidades van en total.
     * Pedir el mínimo a cada variante obligaría a comprar mucho más de lo que exige el proveedor.
     *
     * <p>Y se comprueba aquí, en el alta del pedido, porque hasta ahora solo lo miraba la ficha: quien
     * llamara a la API directamente —o llegara al pago con un carrito viejo— se saltaba el mínimo, y el
     * pedido acababa en una compra que el proveedor no acepta.
     */
    private void requireMinimumOrderQuantities(List<OrderItem> items) {
        Map<UUID, Integer> qtyByProduct = new HashMap<>();
        for (OrderItem item : items) {
            qtyByProduct.merge(item.getProductId(), item.getQuantity(), Integer::sum);
        }
        for (Map.Entry<UUID, Integer> e : qtyByProduct.entrySet()) {
            int moq = productRepository.findById(e.getKey()).map(ProductEntity::getMoq).orElse(1);
            if (moq > 1 && e.getValue() < moq) {
                throw new BusinessException(ErrorCode.MOQ_NOT_REACHED)
                        .because("El pedido mínimo de este producto es de " + moq + " unidades y solo hay "
                                + e.getValue() + ".");
            }
        }
    }

    /**
     * Imagen que se congela en la línea. Prioriza la de la VARIANTE comprada —el color concreto que se
     * pidió— ya espejada en nuestro almacenamiento, luego la de origen, y sólo si no hay ninguna cae a la
     * primera del producto. Antes eran tres ternarios anidados y no había forma de leer el orden.
     */
    private static String snapshotImage(ProductEntity product, ProductVariantEntity variant) {
        if (variant != null) {
            if (variant.getImageCdnUrl() != null && !variant.getImageCdnUrl().isBlank()) {
                return variant.getImageCdnUrl();
            }
            if (variant.getImageSourceUrl() != null && !variant.getImageSourceUrl().isBlank()) {
                return variant.getImageSourceUrl();
            }
        }
        if (product.getImages().isEmpty()) {
            return null;
        }
        // La nuestra antes que la de origen: la del proveedor no carga desde otra web y delata la oferta.
        ProductImageEntity photo = product.getImages().get(0);
        return photo.getCdnUrl() != null && !photo.getCdnUrl().isBlank() ? photo.getCdnUrl() : photo.getSourceUrl();
    }

    /**
     * Rechaza la cotización que no deja ningún canal por el que despachar: destino no soportado, sin
     * opciones (tarifa de reserva de la tabla de zonas) o sin partida arancelaria en algún producto.
     *
     * <p>El error es el que el comprador puede entender: si falta la partida de un producto es un
     * problema del catálogo que se arregla en otro sitio, y no se le dice «no enviamos a tu país».
     */
    private static void requireShippableQuote(ShippingQuote quote) {
        if (quote.supported() && quote.options() != null && !quote.options().isEmpty()) {
            return;
        }
        if (quote.blockedReason() == NoShippingReason.PRODUCTO_SIN_PARTIDA) {
            throw new BusinessException(ErrorCode.SHIPPING_PRODUCT_WITHOUT_CUSTOMS_CODE);
        }
        throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
    }

    /**
     * Cierra los importes del pedido: envío por destino, descuento de referido, impuesto y despacho.
     *
     * <p>Se calculan con los MISMOS servicios que la vista previa del checkout para que lo mostrado
     * coincida al céntimo con lo cobrado.
     */
    private UUID applyTotals(Order order, UUID userId, int subtotal, int discountableSubtotal, int grossSubtotal,
            ParcelAggregator parcel, String couponCode, Map<UUID, Integer> grossByProduct,
            Map<UUID, Integer> marginByProduct, String shippingOptionCode, String shippingCarrier) {
        // Envío: el bulto se arma con el MISMO agregador que la vista previa del checkout: peso, medidas
        // del paquete y batería.
        // Se cotiza con el ENRUTADOR, el mismo que usó la vista previa, y no con un transportista
        // suelto. Preguntarle solo a uno tiene una consecuencia que no se ve venir: la opción que el
        // cliente eligió del OTRO no aparecería en esta cotización, el resolutor la daría por inválida y
        // caería a la más barata de quien sí contestó. El cliente elegiría una cosa y se le cobraría y
        // enviaría otra — la misma familia de fallo que el descuadre del 18-ago-2026, por otra puerta.
        // Los MISMOS bultos que la vista previa (2 kg como máximo, cada uno con su tarifa).
        ParcelAggregator.Limits caps = new ParcelAggregator.Limits(maxWeightPerParcel, maxValuePerParcel,
                volumetricDivisor, customsDutyLinesService.maxBillableGrams(order.getShippingCountry()));
        List<ShippingCarrier.ParcelSpec> parcels = parcel.parcels(caps);
        // Un carrito que mezcla mercancía con batería y sin ella ofrece además el envío DIVIDIDO por clase: la
        // misma decisión y el mismo enrutador que la vista previa, o el comprador elegiría una opción que aquí
        // no existe.
        ShippingQuote quote = parcel.allowsSplit(caps)
                ? router.quoteMixed(order.getShippingCountry(), parcels, parcel.parcelsByClass(caps), productsOf(order))
                : parcels.size() == 1
                        ? router.quote(order.getShippingCountry(), parcels.get(0), productsOf(order))
                        : router.quoteAllParcels(order.getShippingCountry(), parcels, productsOf(order));
        // El pedido NO nace sin un canal por el que despacharlo. Antes, con una cotización no soportada o
        // sin opciones, se creaba igualmente con envío 0 y sin canal ni transportista, y solo lo frenaba
        // el front: quien llamase a la API directamente obtenía mercancía enviada gratis por un canal que
        // nadie había elegido, y al despachar caía en el transportista por defecto sin mirar qué llevaba.
        requireShippableQuote(quote);
        // Una combinada pedida que esta cotización no ofrece (p. ej. el reparto por clase dejaría un pedido de almacén
        // mixto) se rechaza: caer a «la más barata» cobraría y enviaría un plan que el cliente no eligió.
        ShippingOptionResolver.requireRequestedCombination(quote, shippingOptionCode);
        // Los descuentos y la bolsa del arancel se conocen ANTES de filtrar por el contrato del transportista: el tope es
        // del valor que el comprador PAGA, no del precio de lista (decisión del titular, 19-dic-2026).
        // Descuento de referido para el COMPRADOR: 10% del subtotal de producto si tiene una atribución
        // de afiliado viva (y no es su propio código). El envío y el IVA se calculan sobre (subtotal −
        // descuento).
        // Sobre el subtotal REBAJABLE: las líneas a precio de mayoreo quedan fuera, igual que del cupón.
        int discount = (int) referralProgram.referralDiscountCents(userId, discountableSubtotal);

        // Cupón tecleado en el checkout. Compite con el descuento de referido y se queda el MAYOR: dos
        // descuentos sumados sobre el mismo pedido se comen el margen entero. La rebaja automática del
        // producto no entra en la cuenta porque ya está descontada del precio de cada línea.
        UUID appliedCoupon = null;
        if (couponCode != null && !couponCode.isBlank()) {
            SaleTax destinationTax = checkoutTotalsService.saleTaxFor(order.getShippingCountry(),
                    order.getShippingState());
            PromotionService.CouponCheck check = promotionService.checkCoupon(couponCode, userId,
                    OrderAmounts.shownGoodsCents(OrderAmounts.Charge.of(order).lines(), destinationTax));
            if (check.valid()) {
                // Lo que la rebaja automática YA descontó de las líneas. El cupón se mide sobre el precio
                // de tarifa y solo se cobra la DIFERENCIA, igual que en la vista previa del checkout: si
                // los dos números no se calcularan igual, se cobraría un total distinto del enseñado.
                // ALCANCE: un cupón PRODUCT/CATEGORY solo descuenta sobre las líneas que alcanza, no sobre
                // todo el carrito. reachableGrossCents devuelve el gross completo si el cupón es global.
                int base = promotionService.reachableGrossCents(check.promotion(), grossByProduct);
                // Y el TECHO: ni un céntimo más que el margen de las líneas que el cupón alcanza. Se
                // mide con el mismo método que el bruto para que el alcance —global, categoría o
                // producto— sea idéntico; si los dos se midieran distinto, un cupón de categoría
                // podría toparse con el margen de productos que no alcanza.
                int ceiling = promotionService.reachableGrossCents(check.promotion(), marginByProduct);
                int coupon = couponCappedToMargin(couponDiscountCents(check.promotion(), base, destinationTax),
                        ceiling);
                int extra = couponExtraDiscountCents(coupon, grossSubtotal, subtotal, discount);
                if (extra > 0) {
                    discount = extra;
                    appliedCoupon = check.promotion().getId();
                }
            }
            // Un cupón inválido no tumba el pedido: el checkout ya avisó en la vista previa y aquí
            // simplemente no descuenta. Rechazar la compra entera por un código caducado sería peor.
        }

        int discountedSubtotal = subtotal - discount;

        ProductSubsidyService.Bags bags = productSubsidyService.bagsFor(orderUnits(order));
        // El filtro previo mide cada BULTO en neto de lo que ya se conoce (cupón o referido), SIN restar la bolsa del arancel:
        // el descuento por la compra solo se sabe al calcular los totales. Es la misma medida que usa compute y la emisión; si
        // con el descuento exacto el contrato rechaza la opción elegida, compute bloquea el pedido antes de cobrar.
        int discountedOrderValue = discountedSubtotal;
        // La forma de envío que eligió el cliente, revalidada contra lo que cotiza AHORA: el código
        // llega del navegador y aceptarlo sin comprobar dejaría pagar el precio de un canal más barato
        // —o colarse por uno postal, fuera del IVA prepagado—. El importe sale de la cotización.
        // Y sin las líneas cuyo transportista no acepta el valor de este pedido — las MISMAS que retiró la
        // vista previa, preguntadas al mismo sitio.
        ShippingQuote offerable = ShippingOptionResolver.without(quote, checkoutTotalsService
                .optionsNotAcceptingValuePerParcel(quote, order.getShippingCountry(), customsLinesOf(order), discount));
        ShippingOption chosen = ShippingOptionResolver.resolve(offerable, shippingOptionCode, shippingCarrier);
        recordShipping(order, chosen);
        int shippingCents = chosen.amountUsdCents();
        // Con plan DIVIDIDO los bultos con que se cuentan los derechos son los de cada clase (la general, primero):
        // los mismos que reparte la emisión de guías.
        List<ShippingCarrier.ParcelSpec> planParcels = ShippingPlan.de(chosen) != null
                ? parcel.parcelsByClass(caps).all()
                : parcels;

        // Impuesto + despacho aduanero. Incluye:
        //  · IVA por estado/provincia (US/CA/BR) o tasa nacional, sobre (subtotal − descuento) + envío.
        //  · Recargo del despacho DDP del país (lo que el transportista cobra por adelantar el impuesto).
        //  · Recargo de despacho formal si el valor de los bienes supera el umbral de minimis del destino.
        // Derecho fijo de la UE: se cobra por línea de declaración (partida arancelaria) dentro de cada
        // bulto, no por producto ni por unidad. Ver CustomsDutyLinesService.
        // Las bolsas van por el MISMO servicio que la vista previa: si el checkout enseñara un descuento
        // y el cobro otro, el cliente pagaría distinto de lo que aceptó. Cada una cubre su concepto —una
        // el porte y la otra el arancel—, sin mezclarse.
        // El MISMO reparto en bultos que hará la emisión de guías, con peso y medidas reales y con el tope de
        // valor declarado: un bulto que con el porte y los derechos llegaría al tope del transportista se
        // parte, y entonces se recotiza (el bulto extra paga su porte) y se cuentan sus derechos.
        String shippingCountry = order.getShippingCountry();
        boolean splitShipping = chosen != null && chosen.isMixed();
        CheckoutTotalsService.WithLimit withCap = checkoutTotalsService.computeWithCap(shippingCountry,
                order.getShippingState(), discountedSubtotal, discount, chosen, shippingCents, planParcels,
                customsLinesOf(order), CheckoutTotalsService.Subsidy.of(bags),
                // La MISMA opción que la vista previa: si aquí se leyera el régimen del país, el comprador
                // aceptaría un total sin impuesto y se le cobraría otro con él.
                chosen == null ? null : CheckoutTotalsService.ShippingCharge.de(chosen, discountedOrderValue),
                specs -> splitShipping
                        ? router.quoteMixed(shippingCountry, null, ParcelAggregator.ByClass.de(specs),
                                productsOf(order))
                        : specs.size() == 1
                                ? router.quote(shippingCountry, specs.get(0), productsOf(order))
                                : router.quoteAllParcels(shippingCountry, specs, productsOf(order)));
        CheckoutTotalsService.CheckoutTotals totals = withCap.totals();
        if (withCap.option() != null && withCap.option() != chosen) {
            chosen = withCap.option();
            recordShipping(order, chosen);
        }
        // Destino cuya política prohíbe vender por encima del umbral: se rechaza ANTES de cobrar, en vez de
        // aceptar un pedido que costaría aranceles y despacho formal no repercutidos.
        if (totals.blocked()) {
            // El importe de la mercancía supera el umbral libre de aranceles del destino; por encima, la
            // línea de e-commerce no despacha y habría aranceles. Se rechaza ANTES de cobrar. El texto que
            // ve el cliente lo localiza el front por el CODE; este es el fallback técnico.
            String limit = totals.customs().deMinimisLabel();
            throw new BusinessException(ErrorCode.CUSTOMS_THRESHOLD_EXCEEDED, order.getShippingCountry(),
                    limit.isBlank() ? "" : " (" + limit + ")");
        }
        order.setSubtotalCents(subtotal);
        // El descuento por la compra (lo que sobró de la subvención del arancel) se SUMA al descuento: así el
        // total, el cobro, el reembolso, la factura y el valor declarado lo restan sin tener que conocerlo. Se
        // guarda además aparte para desglosarlo ante el comprador.
        int purchaseDiscount = totals.purchaseDiscountCents();
        order.setDiscountCents(Math.addExact(discount, purchaseDiscount));
        order.setPurchaseDiscountCents(purchaseDiscount);
        order.setMaxParcelValueCents(withCap.maxParcelValueCents());
        order.setShippingCents(totals.shippingCents());
        // El arancel viaja dentro del envío para el cobro, pero se guarda aparte: la factura lo desglosa y
        // tiene que reflejar lo que se cobró ENTONCES, no lo que la tarifa diga al reimprimirla.
        order.setCustomsDutyCents(totals.customsHandlingCents());
        // Lo que de verdad se cobró de cada concepto, tras las subvenciones: el valor declarado al transportista
        // reparte estas dos cifras (OrderDeclaredValue), y el impuesto se cobró sobre ellas.
        order.setChargedFreightCents(totals.shippingNetCents());
        order.setChargedDutyCents(totals.customsNetCents());
        // El IVA va dentro de lo que se enseñó, así que el total es la suma de esos importes y el impuesto, lo que
        // queda al quitarle la base. Calcularlo por su lado cobraría céntimos distintos de los que se vieron.
        SaleTax saleTax = totals.saleTax();
        order.setPricesIncludeTax(saleTax.included());
        order.setTaxRateBps(saleTax.rateBps());
        order.setTaxCents(totals.taxCents());
        OrderAmounts.Charge charge = OrderAmounts.Charge.of(order);
        order.setTaxCents(charge.chargedTaxCents());
        order.setTotalCents(charge.totalCents());
        return appliedCoupon;
    }

    /**
     * Deja anotado en el pedido por dónde viaja: transportista, canal y nombre, y —si la opción es la combinación
     * de dos líneas— el plan dividido (un grupo por clase de bultos, con su línea y su porte).
     *
     * <p>El canal del pedido es el del grupo GENERAL, así lo que solo mira el pedido (la ficha, los avisos)
     * sigue funcionando; el de batería vive en el grupo.
     */
    private static void recordShipping(Order order, ShippingOption chosen) {
        ShippingPlan plan = ShippingPlan.de(chosen);
        if (plan == null) {
            order.setShippingChannelCode(chosen.code());
            // Sin esto, al despachar habría que adivinar a quién pedirle la guía: los códigos de dos
            // transportistas no se parecen en nada y no hay forma de deducirlo del código.
            order.setShippingCarrier(chosen.carrier());
            // El nombre, además del código: es lo que el transportista exige para emitir la guía.
            order.setShippingChannelName(chosen.name());
            order.setShippingGroups(new ArrayList<>());
            return;
        }
        ShippingOption general = chosen.components().get(0);
        ShippingOption battery = chosen.components().get(1);
        order.setShippingChannelCode(general.code());
        order.setShippingCarrier(chosen.carrier());
        order.setShippingChannelName(general.name());
        order.setShippingGroups(new ArrayList<>(List.of(
                new OrderShippingGroup(ParcelClass.GENERAL, chosen.carrier(), general.code(), general.name(),
                        general.amountUsdCents()),
                new OrderShippingGroup(ParcelClass.BATERIA, chosen.carrier(), battery.code(), battery.name(),
                        battery.amountUsdCents()))));
    }

    /**
     * UN CUPÓN NO PUEDE DESCONTAR MÁS MARGEN DEL QUE HAY (28-sep-2026).
     *
     * <p>Las campañas ya no podían vender a pérdida: el suelo del precio base se lo impide. El cupón
     * iba por otro camino y su único tope era «no más que el subtotal», que solo evita que el pedido
     * quede en negativo, no que quede por debajo de lo que se paga en China. Un cupón del 99 % —que
     * el formulario permite crear— se cobraba entero.
     *
     * <p>Se resuelve en el COBRO y no validando al crear el cupón, por el mismo motivo que las
     * campañas: una validación mira el catálogo de ese instante y no protege de que después entre un
     * producto con menos margen o suba el coste del proveedor.
     *
     * <p>Un margen negativo se trata como cero: si una línea ya está en pérdida por otra razón, el
     * cupón no puede hundirla más.
     */
    public static int couponCappedToMargin(int couponCents, int reachableMarginCents) {
        return Math.min(couponCents, Math.max(0, reachableMarginCents));
    }

    /**
     * El margen de ganancia de una línea, en céntimos: lo máximo que un cupón puede descontarle.
     *
     * <p>Sin margen —un producto al que no se le aplica ninguna regla— devuelve cero, y entonces el
     * cupón no descuenta nada en esa línea. Es la misma regla que ya cumplen las campañas: «si no
     * tiene margen no se puede rebajar».
     */
    private static int lineMargin(PricedAmount priced, int quantity) {
        BigDecimal margin = priced.profitMarginUsd();
        if (margin == null || margin.signum() <= 0) {
            return 0;
        }
        return margin.multiply(BigDecimal.valueOf(quantity)).movePointRight(2).setScale(0, RoundingMode.DOWN)
                .intValue();
    }

    /**
     * Lo que hay que descontar DE MÁS al aplicar un cupón, o 0 si el cupón no mejora lo que ya había.
     *
     * <p>La regla es «gana el mayor, nunca se suman»: el cupón se mide sobre el precio de tarifa y
     * compite contra la rebaja automática (que ya está descontada de las líneas) y contra el descuento
     * de referido. Si gana, solo se cobra la diferencia respecto a la rebaja ya aplicada.
     *
     * <p>Es el MISMO cálculo que hace la vista previa del checkout; si los dos se separan, se cobra un
     * total distinto del que se enseñó.
     */
    static int couponExtraDiscountCents(int couponCents, int grossSubtotal, int subtotal, int otherDiscount) {
        int alreadyDiscounted = Math.max(0, grossSubtotal - subtotal);
        if (couponCents <= Math.max(alreadyDiscounted, otherDiscount)) {
            return 0;
        }
        return couponCents - alreadyDiscounted;
    }

    /**
     * Lo que descuenta un cupón sobre un subtotal, en céntimos.
     *
     * <p>Nunca más que el propio subtotal: un cupón de importe fijo mayor que el carrito dejaría el
     * pedido en negativo.
     *
     * <p>El importe fijo está escrito como lo lee el comprador, con el IVA dentro: aquí se le quita para restarlo de
     * importes que van sin él.
     */
    public static int couponDiscountCents(PromotionEntity coupon, int subtotalCents, SaleTax saleTax) {
        if (coupon.getPercentOff() != null) {
            return coupon.getPercentOff().multiply(BigDecimal.valueOf(subtotalCents))
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).intValue();
        }
        return coupon.getAmountOffCents() != null
                ? Math.min(Math.toIntExact(saleTax.netCents(coupon.getAmountOffCents())), subtotalCents)
                : 0;
    }

    @Override
    @Transactional
    public Order createManualOrder(String customerEmail, CreateOrderRequest req) {
        UUID userId = null;
        if (customerEmail != null && !customerEmail.isBlank()) {
            userId = userRepository.findByEmail(customerEmail.trim()).map(u -> u.getId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_EMAIL_NOT_FOUND, customerEmail));
        }
        Order order = newOrder(null, userId, req);
        log.info("Admin manual order {} created ({} items, customer={})", order.getOrderNumber(), req.items().size(),
                customerEmail != null ? customerEmail : "guest");
        return order;
    }

    @Override
    @Transactional(readOnly = true)
    public Order getOrder(UUID id) {
        return requireOrder(id);
    }

    private Order requireOrder(UUID id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND).because(String.valueOf(id)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Order> listForPartner(UUID partnerAppId) {
        return partnerOrders(partnerAppId);
    }

    private List<Order> partnerOrders(UUID partnerAppId) {
        return orderRepository.findByPartnerAppId(partnerAppId);
    }

    /* ============ Partner (JWT) ============ */

    @Override
    @Transactional
    public Order createOrderForPartner(Jwt jwt, CreateOrderRequest req) {
        requireServiceableDestination(req.shippingAddress());
        return newOrder(resolvePartnerId(jwt), null, req);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Order> listForPartner(Jwt jwt) {
        return partnerOrders(resolvePartnerId(jwt));
    }

    @Override
    @Transactional(readOnly = true)
    public Order getPartnerOrder(Jwt jwt, UUID id) {
        Order order = requireOrder(id);
        // IDOR: un partner solo puede leer SUS pedidos (partnerAppId == su id derivado del JWT). Los pedidos
        // de otro partner o del escaparate (partnerAppId null) → 404, sin filtrar su existencia.
        UUID partnerId = resolvePartnerId(jwt);
        if (order.getPartnerAppId() == null || !order.getPartnerAppId().equals(partnerId)) {
            throw new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND).because(String.valueOf(id));
        }
        return order;
    }

    private UUID resolvePartnerId(Jwt jwt) {
        String sub = jwt.getSubject();
        return UUID.nameUUIDFromBytes(("partner:" + sub).getBytes());
    }

    /* ============ Admin ============ */

    private List<Order> adminOrders(String status, String q, AdminOrderDateFilter dates) {
        String needle = needleOf(q);
        AdminOrderDateFilter d = dates != null ? dates : AdminOrderDateFilter.EMPTY;
        return orderRepository.findAll().stream().filter(o -> matchesStatusAndText(o, status, needle))
                .filter(o -> matchesDates(o, d, ZoneOffset.UTC)).sorted(RECENT_FIRST).map(this::enrich).toList();
    }

    /**
     * De más reciente a más antiguo, por la fecha del pedido ({@code placedAt} o, si falta, {@code createdAt});
     * uno sin fecha va al final en vez de tumbar la ordenación.
     */
    private static final Comparator<Order> RECENT_FIRST = Comparator.comparing(OrderUseCaseImpl::orderInstant,
            Comparator.nullsLast(Comparator.reverseOrder()));

    private static Instant orderInstant(Order o) {
        return o.getPlacedAt() != null ? o.getPlacedAt() : o.getCreatedAt();
    }

    private static String needleOf(String q) {
        return q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
    }

    /** Estado exacto (vacío = cualquiera) y texto en el número de pedido, la referencia externa o el destinatario. */
    private static boolean matchesStatusAndText(Order o, String status, String needle) {
        if (status != null && !status.isBlank() && !o.getStatus().name().equalsIgnoreCase(status)) {
            return false;
        }
        return needle.isEmpty() || (o.getOrderNumber() != null && o.getOrderNumber().toLowerCase().contains(needle))
                || (o.getExternalOrderId() != null && o.getExternalOrderId().toLowerCase().contains(needle))
                || (o.getShippingFullName() != null && o.getShippingFullName().toLowerCase().contains(needle));
    }

    /**
     * Mismo filtro de fecha que el índice, para que el fallback de base de datos no cambie el resultado:
     * la fecha del pedido ({@code placedAt} o, en su defecto, {@code createdAt}) se lee en {@code zone} —UTC en
     * el panel, la zona de quien mira en «Mis pedidos»— y se compara contra el intervalo y contra cada
     * componente año/mes/día de forma independiente. Un pedido sin fecha no casa cuando hay algún criterio.
     */
    private static boolean matchesDates(Order o, AdminOrderDateFilter d, ZoneId zone) {
        if (d.isEmpty()) {
            return true;
        }
        Instant ts = orderInstant(o);
        if (ts == null) {
            return false;
        }
        ZonedDateTime zdt = ts.atZone(zone);
        LocalDate date = zdt.toLocalDate();
        if (d.from() != null && date.isBefore(d.from())) {
            return false;
        }
        if (d.to() != null && date.isAfter(d.to())) {
            return false;
        }
        if (d.year() != null && zdt.getYear() != d.year()) {
            return false;
        }
        if (d.month() != null && zdt.getMonthValue() != d.month()) {
            return false;
        }
        return d.day() == null || zdt.getDayOfMonth() == d.day();
    }

    @Override
    @Transactional(readOnly = true)
    public OrderPage pageAdminOrders(String status, String q, AdminOrderDateFilter dates, int page, int size) {
        // Primario: el índice de OpenSearch devuelve la página de IDs ya ordenada de reciente a antigua y
        // ya filtrada (estado, texto y fecha); solo se enriquece esa página cargándola de la BD, que es lo
        // que mantiene el enriquecido entre agregados fuera de la tabla completa.
        Optional<OrderSearchService.IdPage> idx = orderSearchService.pageIds(status, q, dates, page, size);
        if (idx.isPresent()) {
            List<Order> items = idx.get().ids().stream().map(id -> orderRepository.findById(id).orElse(null))
                    .filter(Objects::nonNull).map(this::enrich).toList();
            return new OrderPage(items, page, size, idx.get().total());
        }
        // Fallback (OpenSearch caído): listado BD filtrado/ordenado + página en memoria (dataset acotado).
        return pageInMemory(adminOrders(status, q, dates), page, size);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderPage pageAdminOrders(String status, String q, AdminOrderDateFilter dates, Predicate<Order> filter,
            int page, int size) {
        // El índice no conoce una propiedad calculada: se filtra sobre la lista de la base de datos.
        return pageInMemory(adminOrders(status, q, dates).stream().filter(filter).toList(), page, size);
    }

    private static OrderPage pageInMemory(List<Order> all, int page, int size) {
        int from = Math.min(Math.max(0, page) * size, all.size());
        int to = Math.min(from + size, all.size());
        return new OrderPage(all.subList(from, to), page, size, all.size());
    }

    @Override
    @Transactional(readOnly = true)
    public Order getAdminOrderDetail(UUID id, String lang) {
        Order o = orderRepository.findById(id).orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        // DROP-632: localise the line titles for the admin's language (the admin detail used
        // to fall through to the raw Chinese snapshot) and consolidate the duplicated
        // base/variant lines into a single resolved-SKU line.
        resolveItemTitles(o, lang);
        consolidateItems(o);
        return enrich(o);
    }

    @Override
    @Transactional(readOnly = true)
    public Order getStoredOrder(UUID id, String lang) {
        Order o = orderRepository.findById(id).orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        resolveItemTitles(o, lang);
        return o;
    }

    /**
     * DROP-632: collapses duplicated order lines for the same product+unit price into one
     * line (summing quantity), preferring the line that resolved a real SKU. This removes the
     * "same unit, one with empty SKU and one resolved" artifact that inflated item counts.
     * Operates on the in-memory (read-only) order; never persisted.
     */
    private void consolidateItems(Order o) {
        if (o.getItems() == null || o.getItems().size() < 2) {
            return;
        }
        LinkedHashMap<String, OrderItem> merged = new LinkedHashMap<>();
        for (OrderItem it : o.getItems()) {
            String key = (it.getProductId() != null ? it.getProductId() : it.getId()) + "|" + it.getUnitPriceCents()
                    + "|" + it.getUncoveredDutyCents();
            OrderItem prev = merged.get(key);
            if (prev == null) {
                merged.put(key, it);
            } else {
                mergeInto(prev, it);
            }
        }
        if (merged.size() != o.getItems().size()) {
            o.setItems(new ArrayList<>(merged.values()));
        }
    }

    /**
     * Funde dos líneas del mismo producto y mismo precio unitario: suma cantidades y se queda con la más
     * informativa. Que la línea que llega traiga SKU y la anterior no es justo el artefacto que se quiere
     * corregir, así que en ese caso —y solo en ese— pisa también el título congelado.
     */
    private void mergeInto(OrderItem prev, OrderItem it) {
        prev.setMergedQuantities(Stream.concat(prev.quantityParts().stream(), it.quantityParts().stream()).toList());
        prev.setQuantity(prev.getQuantity() + it.getQuantity());
        prev.setLineTotalCents(prev.getUnitPriceCents() * prev.getQuantity());
        boolean prevHasSku = prev.getSkuSnapshot() != null && !prev.getSkuSnapshot().isBlank();
        boolean curHasSku = it.getSkuSnapshot() != null && !it.getSkuSnapshot().isBlank();
        if (!prevHasSku && curHasSku) {
            prev.setSkuSnapshot(it.getSkuSnapshot());
            if (it.getTitleSnapshot() != null) {
                prev.setTitleSnapshot(it.getTitleSnapshot());
            }
        }
    }

    @Override
    @Transactional
    public Order forwardOrder(UUID id) {
        Order o = orderRepository.findById(id).orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        // Ya enviado al proveedor: se devuelve tal cual (idempotente), que es lo razonable si el panel
        // repite el clic o llegan dos peticiones.
        if (o.getStatus() == OrderStatus.FORWARDED) {
            return publishAndEnrich(o, "order.forwarded");
        }
        // Cualquier otro estado se RECHAZA en vez de responder 200 sin hacer nada. Antes, reenviar un
        // pedido ya entregado, cancelado o reembolsado devolvía el pedido intacto con un 200, así que el
        // panel no podía distinguir «hecho» de «no se hizo nada» y el operador se quedaba creyendo que
        // había avanzado. Sus hermanos (ship/deliver/refund) sí lanzan, y no había motivo para la excepción.
        if (o.getStatus() != OrderStatus.PENDING && o.getStatus() != OrderStatus.AWAITING_PAYMENT
                && o.getStatus() != OrderStatus.PAID) {
            throw new BusinessException(OrderErrorCode.ORDER_SEND_NOT_ALLOWED, o.getStatus());
        }
        // Avanzar un pedido SIN COBRAR es decisión del administrador (los que crea a mano y cobra por fuera). Un
        // operador podía despachar un pedido impagado, gastar su guía y cobrar la comisión de la entrega.
        if (o.getStatus() != OrderStatus.PAID && !SecurityUtils.isAdmin()) {
            throw new BusinessException(ErrorCode.ORDER_NOT_CHARGED).because("Order " + id + " has not been paid");
        }
        requireCustomsDataOnItems(o);
        o.setStatus(OrderStatus.FORWARDED);
        o.setForwardedAt(Instant.now());
        o = orderRepository.save(o);
        notifyProgress(o, "FORWARDED");
        return publishAndEnrich(o, "order.forwarded");
    }

    /**
     * Corta el despacho si a algún producto del pedido le faltan los datos que exige la aduana.
     *
     * <p>Se comprueba AQUÍ, en el paso «enviar al proveedor», porque es el último momento en que un
     * administrador está mirando: a partir de aquí la guía se emite sola desde el sondeo y lo que falle
     * lo descubre el cliente. Bloquear deja el pedido cobrado tal y como estaba —sigue PAGADO y el mismo
     * botón vuelve a funcionar en cuanto se corrija el catálogo—, mientras que despacharlo con la
     * declaración coja arriesga que el transportista rechace la guía o que la aduana retenga el paquete,
     * y eso ya no tiene arreglo barato.
     *
     * <p>NO se comprueba en el checkout a propósito: lo que falta es un dato de nuestro catálogo, así que
     * cortarle la compra al cliente sería castigarle por un fallo que no es suyo.
     *
     * <p>Una línea cuyo producto ya no está en el catálogo —pedidos manuales, referencias retiradas— no
     * bloquea: no hay ficha que corregir y dejaríamos el pedido sin salida. Ese caso lo sigue cubriendo el
     * corte de la transmisión, que mira la declaración realmente construida.
     */
    private void requireCustomsDataOnItems(Order o) {
        if (o.getItems() == null || o.getItems().isEmpty()) {
            return;
        }
        List<String> problems = new ArrayList<>();
        for (OrderItem item : o.getItems()) {
            if (item.getProductId() == null) {
                continue;
            }
            ProductEntity product = productRepository.findById(item.getProductId()).orElse(null);
            if (product == null) {
                continue;
            }
            List<CustomsDataCheck.CustomsField> missingOnes = CustomsDataCheck.missingOf(product);
            if (!missingOnes.isEmpty()) {
                problems.add(CustomsDataCheck.describe(lineName(item, product), missingOnes));
            }
        }
        if (!problems.isEmpty()) {
            throw new BusinessException(ErrorCode.INCOMPLETE_CUSTOMS_DATA, String.join(". ", problems));
        }
    }

    /** Cómo se nombra el producto en el aviso: por lo que el administrador ve en el pedido. */
    private static String lineName(OrderItem item, ProductEntity product) {
        String title = item.getTitleSnapshot() != null && !item.getTitleSnapshot().isBlank()
                ? item.getTitleSnapshot()
                : product.getTitleZh();
        String sku = item.getSkuSnapshot();
        return sku != null && !sku.isBlank() ? title + " (" + sku + ")" : String.valueOf(title);
    }

    @Override
    @Transactional
    public Order shipOrder(UUID id) {
        Order o = orderRepository.findById(id).orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        // DROP-631: "Marcar en camino" is only valid once the order was forwarded to the supplier.
        if (o.getStatus() != OrderStatus.FORWARDED) {
            throw new BusinessException(OrderErrorCode.ORDER_SHIP_NOT_ALLOWED);
        }
        o.setStatus(OrderStatus.SHIPPED);
        o.setShippedAt(Instant.now());
        o = orderRepository.save(o);
        // El cliente ve DOS cosas: la barra de estado y el detalle del seguimiento. Cambiar solo el
        // estado dejaba la barra en «Entregado» y el detalle parado en «Envío registrado», que es
        // justo cuando alguien escribe preguntando dónde está su pedido.
        appendManualStep(o, OrderStatus.SHIPPED, OrderMessage.PICKED_UP);
        notifyParcelMilestone(o, "shipped", "SHIPPED");
        return publishAndEnrich(o, "order.shipped");
    }

    @Override
    @Transactional
    public Order deliverOrder(UUID id) {
        Order o = orderRepository.findById(id).orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        // DROP-631: delivery only valid from "en camino" (SHIPPED).
        if (o.getStatus() != OrderStatus.SHIPPED) {
            throw new BusinessException(OrderErrorCode.ORDER_DELIVER_NOT_ALLOWED);
        }
        o.setStatus(OrderStatus.DELIVERED);
        o.setDeliveredAt(Instant.now());
        o = orderRepository.save(o);
        appendManualStep(o, OrderStatus.DELIVERED, OrderMessage.DELIVERED);
        // Acredita al operador que entrega la comisión del 15% (CNY) y registra la operación (histórico).
        operatorCommissionService.recordDelivery(o);
        notifyParcelMilestone(o, "delivered", "DELIVERED");
        return publishAndEnrich(o, "order.delivered");
    }

    @Override
    @Transactional
    public Order cancelOrder(UUID id) {
        Order o = lockForRefund(id);
        // Un pedido REEMBOLSADO ya devolvió su dinero: anularlo después lo devolvería otra vez.
        if (o.getStatus() == OrderStatus.CANCELLED || o.getStatus() == OrderStatus.REFUNDED) {
            return enrich(o); // idempotente
        }
        // Se devuelve lo que CONSTE cobrado, no lo que diga el estado: un pedido que avanzó sin pagar no tiene
        // nada que devolver, y suponerlo abonaba en la billetera un dinero que nadie había puesto.
        RefundData refund = refundCharged(o);
        if (refund != RefundData.NOTHING) {
            stockService.restoreForOrder(o); // la venta no se concretó → devolvemos el stock descontado
        }
        // Solo lo que aún no se ha comprado: lo ya pagado al proveedor sigue en el tablero porque esa
        // mercancía existe y hay que decidir qué se hace con ella antes de que el almacén la destruya.
        supplierPurchases.cancelUnbought(id, OrderMessage.CANCELLED_BY_ADMIN.forTeam());
        o.setStatus(OrderStatus.CANCELLED);
        o.setCancelledAt(Instant.now());
        o = orderRepository.save(o);
        referralProgram.rejectForOrder(o.getId()); // DROP-646: void any affiliate commission
        if (refund != RefundData.NOTHING) {
            sendRefundEmail(o, refund == RefundData.TO_WALLET);
        }
        return publishAndEnrich(o, "order.cancelled");
    }

    /**
     * Cancelar la compra al proveedor desde el tablero es cancelar el pedido (regla del titular, 5-dic-2026):
     * una compra es la compra de todo lo que el cliente pidió a ese proveedor. Hasta entonces solo se anulaba
     * la compra y el pedido seguía cobrado, sin reembolso, aunque quien la cancelaba creía haberlo devuelto.
     *
     * <p>El pedido va PRIMERO: si el reembolso falla, la excepción revierte la transacción y la compra no se
     * queda cancelada con el pedido cobrado. Un pedido ya cerrado (cancelado o reembolsado) no pasa por
     * {@link #cancelOrder}: lo devolvería a CANCELLED —un REFUNDED perdería el dato— y no hay nada que devolver.
     */
    @Override
    @Transactional
    public Order cancelOrderFromPurchase(UUID purchaseId, String reason) {
        UUID orderId = supplierPurchases.orderIdOf(purchaseId);
        Order o = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        boolean alreadyClosed = o.getStatus() == OrderStatus.CANCELLED || o.getStatus() == OrderStatus.REFUNDED;
        Order result = alreadyClosed ? enrich(o) : cancelOrder(orderId);
        // Después de cancelUnbought, que pone un motivo genérico: el de esta compra es el del admin.
        supplierPurchases.cancelPurchase(purchaseId, reason);
        return result;
    }

    @Override
    @Transactional
    public boolean cancelWithoutCharge(UUID orderId, String reason) {
        Order o = orderRepository.findById(orderId).orElse(null);
        if (o == null || !UNPAID.contains(o.getStatus())) {
            return false; // ya pagado, cerrado o inexistente: no es de esta limpieza
        }
        if (hasCryptoPaymentInProgress(orderId)) {
            return false; // el comprador puede estar enviando el depósito: no se le cierra el pedido
        }
        // Los cobros en curso, ANTES de cerrar el pedido y con el cerrojo de cada pago: si una confirmación
        // se está liquidando ahora mismo, espera a su commit y aquí se ve el pago ya cobrado.
        if (paymentUseCase.cancelPaymentsInProgress(orderId)) {
            log.info("Pedido {} sin cancelar: tiene un pago cobrado", orderId);
            return false;
        }
        // Después de los pagos (mismo orden de cerrojos que la liquidación: pago y luego pedido), la fila del
        // pedido bloqueada y su estado otra vez: un cobro con saldo pudo pagarlo mientras tanto, y ese cobro no
        // deja un pago en curso que lo delate.
        o = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (o == null || !UNPAID.contains(o.getStatus())) {
            log.info("Pedido {} sin cancelar: se pagó mientras se cancelaba", orderId);
            return false;
        }
        supplierPurchases.cancelUnbought(orderId, reason);
        o.setStatus(OrderStatus.CANCELLED);
        o.setCancelledAt(Instant.now());
        o.setNotes(withReason(o.getNotes(), reason));
        o = orderRepository.save(o);
        promotionService.releaseRedemption(orderId); // el cupón vuelve al comprador: este pedido no lo disfrutó
        referralProgram.rejectForOrder(orderId);
        publishAndEnrich(o, "order.cancelled"); // webhooks e índice; ni correo ni aviso al comprador
        log.info("Pedido {} cancelado sin cobro: {}", orderId, reason);
        return true;
    }

    /** Añade el motivo a las notas SIN borrar lo que el comprador escribió, y sin pasar del tope de la columna. */
    private static String withReason(String notes, String reason) {
        String previousOnes = notes == null ? "" : notes.strip();
        String joined = previousOnes.isEmpty() ? reason : previousOnes + " | " + reason;
        if (joined.length() <= MAX_NOTES) {
            return joined;
        }
        // Lo que se recorta son las notas del comprador, nunca el motivo: es lo que explica el estado.
        int gap = Math.max(0, MAX_NOTES - reason.length() - 3);
        return previousOnes.substring(0, Math.min(gap, previousOnes.length())) + " | " + reason;
    }

    /** Un depósito que no ha llegado en tres días ya no llega: sin tope, el pedido conservaba precio y cupón siempre. */
    private static boolean abandonedDeposit(Payment p) {
        return p.getCreatedAt() != null && p.getCreatedAt().isBefore(Instant.now().minus(MAX_CRYPTO_WAIT));
    }

    /** ¿Espera el pedido un depósito USDT? Cripto en curso: el pago no ha vencido ni fallado. */
    private boolean hasCryptoPaymentInProgress(UUID orderId) {
        return paymentUseCase.listOrderPayments(orderId).stream()
                .anyMatch(p -> p.getMethod() == PaymentMethod.USDT && !abandonedDeposit(p)
                        && (p.getStatus() == PaymentStatus.PENDING || p.getStatus() == PaymentStatus.PROCESSING
                                || p.getStatus() == PaymentStatus.REQUIRES_ACTION));
    }

    /**
     * Un comprador solo tiene UN pedido sin pagar: al crear el nuevo, los anteriores sin pagar se cierran. Sin
     * esto, cada intento abandonado (volver de PayPal sin terminar, recargar la página de pago) dejaba un
     * pedido PENDING: el mismo comprador llegó a tener cuatro de la misma cesta (PRO, 18-dic-2026).
     *
     * <p>Un fallo aquí NUNCA tumba el checkout: el pedido nuevo es lo que importa, y los viejos los barre la
     * caducidad de 24 h.
     */
    private void replaceUnpaidOrders(UUID userId, Order newOne) {
        try {
            for (UUID oldOne : orderRepository.findIdsByUserIdAndStatusIn(userId, UNPAID)) {
                if (!oldOne.equals(newOne.getId())) {
                    cancelWithoutCharge(oldOne, OrderMessage.REPLACED_BY.forTeam(newOne.getOrderNumber()));
                }
            }
        } catch (RuntimeException e) {
            log.warn("Checkout {}: no se pudieron sustituir los pedidos anteriores sin pagar: {}",
                    newOne.getOrderNumber(), ErrorMessages.humanize(e), e);
        }
    }

    @Override
    @Transactional
    public Order refundOrder(UUID id) {
        Order o = lockForRefund(id);
        if (o.getStatus() == OrderStatus.REFUNDED) {
            return enrich(o); // idempotent
        }
        if (o.getStatus() == OrderStatus.CANCELLED) {
            throw new BusinessException(OrderErrorCode.ORDER_CANCELLED_NOT_REFUNDABLE);
        }
        RefundData refund = refundCharged(o);
        if (refund == RefundData.NOTHING) {
            throw new BusinessException(ErrorCode.ORDER_NOT_CHARGED).because("Order " + id + " was never charged");
        }
        stockService.restoreForOrder(o); // la venta no se concretó → devolvemos el stock descontado
        supplierPurchases.cancelUnbought(id, OrderMessage.REFUNDED.forTeam());
        o.setStatus(OrderStatus.REFUNDED);
        o = orderRepository.save(o);
        referralProgram.rejectForOrder(o.getId()); // DROP-646: void any affiliate commission
        sendRefundEmail(o, refund == RefundData.TO_WALLET);
        return publishAndEnrich(o, "order.refunded");
    }

    /**
     * Cancelación por el PROPIO cliente desde su panel de pedidos. Solo se permite mientras el pedido
     * está {@code PAID} (pagado pero aún NO enviado al proveedor): se le devuelve el dinero y el pedido
     * queda {@code CANCELLED}. Si ya avanzó (enviado a proveedor/en camino/entregado) NO se puede cancelar
     * — eso sería una devolución, que se gestiona manualmente cuando recibimos el producto de vuelta.
     *
     * <p>El dinero vuelve SIEMPRE por donde vino, igual que cuando cancela el administrador (decisión del
     * titular, 19-nov-2026). Antes el comprador elegía entre billetera y método original, y la pantalla
     * lo preguntaba con «Confirmar/Cancelar»: una cancelación pagada con tarjeta acabó abonada en la
     * billetera sin que quien la pidió lo supiera, y Stripe seguía con el cobro entero.
     */
    @Override
    @Transactional
    public Order cancelMyOrder(UUID userId, UUID orderId) {
        // Los mensajes son un fallback técnico (en inglés, para logs); el texto que ve el usuario lo
        // localiza el front a partir del CODE devuelto, en su idioma de navegación.
        Order o = orderRepository.findById(orderId).orElseThrow(() -> new NotFoundException(ErrorCode.ORDER_NOT_FOUND));
        if (o.getUserId() == null || !o.getUserId().equals(userId)) {
            throw new NotFoundException(ErrorCode.ORDER_NOT_FOUND); // no filtramos pedidos ajenos
        }
        o = lockForRefund(orderId);
        if (o.getStatus() != OrderStatus.PAID) {
            // Ya avanzó (enviado a proveedor/en camino/entregado) o ya está cancelado/reembolsado.
            throw new BusinessException(ErrorCode.ORDER_NOT_CANCELLABLE)
                    .because("The order can no longer be cancelled because it is already being processed.");
        }
        // El estado PAID no basta: el tablero de compras avanza por su cuenta y marcar «COMPRADO» NO
        // mueve el pedido, que sigue en PAID hasta que salen TODAS sus compras. Un pedido con el género
        // ya pagado en 1688 seguía ofreciendo cancelar, y ese reembolso salía entero de la caja del
        // comercio sin nadie a quien reclamárselo.
        if (supplierPurchases.anyBought(orderId)) {
            throw new BusinessException(ErrorCode.ORDER_NOT_CANCELLABLE).because(
                    "The order can no longer be cancelled: the goods were already purchased from the supplier.");
        }
        RefundData refund = refundCharged(o);
        stockService.restoreForOrder(o); // estaba PAID (stock ya descontado) → lo devolvemos al no concretarse
        // Sin esto la compra se quedaba en el tablero y el admin acababa comprándola en 1688.
        supplierPurchases.cancelUnbought(orderId, OrderMessage.CANCELLED_BY_CUSTOMER.forTeam());
        o.setStatus(OrderStatus.CANCELLED);
        o.setCancelledAt(Instant.now());
        o = orderRepository.save(o);
        referralProgram.rejectForOrder(o.getId());
        if (refund != RefundData.NOTHING) {
            sendRefundEmail(o, refund == RefundData.TO_WALLET);
        }
        return publishAndEnrich(o, "order.cancelled");
    }

    /** A dónde ha vuelto el dinero de un pedido. */
    private enum RefundData {
        /** El pedido no llegó a cobrarse. */
        NOTHING,
        TO_WALLET,
        TO_ORIGINAL_METHOD
    }

    /**
     * El pedido con sus pagos y su fila bloqueados, para que dos devoluciones a la vez —el comprador cancela
     * mientras el administrador reembolsa— no paguen dos veces. Los pagos primero: es el orden de cerrojos de la
     * confirmación de un cobro, y al revés se bloquearían entre ellos.
     */
    private Order lockForRefund(UUID orderId) {
        paymentUseCase.lockPayments(orderId);
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
    }

    /**
     * Devuelve TODO lo que consta cobrado del pedido, cada cobro por donde vino: tarjeta y PayPal, en el
     * proveedor (con sus tiempos); el saldo, a la billetera y al instante.
     *
     * <p>Manda el dinero y no el estado del pedido: sin un cobro que conste no se abona nada. La clave del abono
     * es única por pedido, la devuelva quien la devuelva.
     */
    private RefundData refundCharged(Order o) {
        List<Payment> charges = paymentUseCase.listOrderPayments(o.getId()).stream()
                .filter(p -> p.getStatus() == PaymentStatus.SUCCEEDED).toList();
        RefundData refund = RefundData.NOTHING;
        for (Payment p : charges) {
            if ("stripe".equals(p.getProvider()) || "paypal".equals(p.getProvider())) {
                paymentUseCase.refundOrderPayment(o.getId(), p.getId(), 0); // reembolso total en el proveedor
                refund = RefundData.TO_ORIGINAL_METHOD;
            }
        }
        // Lo demás (saldo, y la cripto que ninguna pasarela sabe devolver) vuelve a la billetera.
        boolean withoutGateway = charges.stream().anyMatch(
                p -> p.getProvider() != null && !"stripe".equals(p.getProvider()) && !"paypal".equals(p.getProvider()));
        if (o.getUserId() == null || !(withoutGateway || orderChargeService.paidWithBalance(o.getId()))) {
            return refund;
        }
        // El arancel de la UE no lo reintegra el transportista una vez el paquete entra en su almacén.
        // En desistimiento lo asume el comercio —la Directiva obliga a devolver todo—; si la devolución
        // nace de una causa del cliente, se descuenta. Así está escrito en las condiciones (v140).
        long amountCents = RefundPolicy.refundableCents(o, RefundPolicy.Reason.WITHDRAWAL);
        if (amountCents > 0) {
            walletUseCase.deposit(o.getUserId(), amountCents, o.getId(), "order-refund-" + o.getId(),
                    "Refund order " + o.getOrderNumber());
        }
        return refund == RefundData.NOTHING ? RefundData.TO_WALLET : refund;
    }

    @Override
    @Transactional
    public Order createDemoOrder() {
        if (!demoOrdersEnabled) {
            throw new AccessDeniedException("Los pedidos de demostración están apagados en este entorno");
        }
        ProductEntity p = productRepository.findAll().stream()
                .filter(x -> x.getStatus() != null && x.getStatus().name().equals("ACTIVE"))
                .filter(x -> x.getBasePrice() != null).findFirst()
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.DEMO_PRODUCT_MISSING));
        AddressInput addr = new AddressInput("Demo Customer", "+34000000", "demo@nx036.local", "C/ Demo 1", null,
                "Madrid", "M", "28001", "ES");
        CreateOrderRequest req = new CreateOrderRequest("DEMO-" + Instant.now().getEpochSecond(), addr, null,
                List.of(new OrderItemInput(p.getId(), null, 2)), "demo order from admin panel");
        return newOrder(null, null, req);
    }

    /* ============ Me (B2C) ============ */

    @Override
    @Transactional(readOnly = true)
    public List<Order> listMyOrders(UUID userId) {
        // Por el índice de user_id: antes era findAll() de la tienda entera y filtrar en memoria.
        List<Order> allOnes = orderRepository.findByUserId(userId);
        Set<UUID> withMoney = idsWithMoneyMoved(allOnes);
        return allOnes.stream().filter(o -> !neverCharged(o, withMoney)).sorted(RECENT_FIRST).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Order> listAllMyOrders(UUID userId) {
        return orderRepository.findByUserId(userId).stream().sorted(RECENT_FIRST).toList();
    }

    /**
     * Ids de los pedidos CANCELLED de la lista que alguna vez movieron dinero: un solo viaje a la base para
     * todos, no uno por pedido.
     */
    private Set<UUID> idsWithMoneyMoved(List<Order> orders) {
        List<UUID> cancelled = orders.stream().filter(o -> o.getStatus() == OrderStatus.CANCELLED).map(Order::getId)
                .toList();
        return cancelled.isEmpty() ? Set.of() : Set.copyOf(orderRepository.findIdsWithMoneyMoved(cancelled));
    }

    /**
     * «Mis pedidos» no enseña los intentos que nunca se cobraron: los PENDING (el comprador aún no ha pagado: la
     * pantalla de pago es donde está) y los CANCELLED que no movieron dinero (sustituidos o caducados). Un
     * AWAITING_PAYMENT sí se enseña: es el USDT esperando su depósito. El detalle por id sigue abierto: la
     * página de vuelta del pago lo necesita aunque el pedido ya esté cerrado.
     */
    private static boolean neverCharged(Order o, Set<UUID> withMoney) {
        return o.getStatus() == OrderStatus.PENDING
                || (o.getStatus() == OrderStatus.CANCELLED && !withMoney.contains(o.getId()));
    }

    @Override
    @Transactional(readOnly = true)
    public MyOrderPage pageMyOrders(UUID userId, String status, String q, AdminOrderDateFilter dates, ZoneId zone,
            int page, int size) {
        ZoneId z = zone != null ? zone : ZoneOffset.UTC;
        AdminOrderDateFilter d = dates != null ? dates : AdminOrderDateFilter.EMPTY;
        String needle = needleOf(q);
        List<Order> mine = listMyOrders(userId);
        List<Integer> years = mine.stream().map(OrderUseCaseImpl::orderInstant).filter(Objects::nonNull)
                .map(ts -> ts.atZone(z).getYear()).distinct().sorted(Comparator.reverseOrder()).toList();
        List<Order> matching = mine.stream().filter(o -> matchesStatusAndText(o, status, needle))
                .filter(o -> matchesDates(o, d, z)).toList();
        OrderPage p = pageInMemory(matching, page, size);
        return new MyOrderPage(p.items(), p.page(), p.size(), p.total(), years);
    }

    @Override
    @Transactional
    public Order checkout(UUID userId, MeCheckoutDtoIn req, String idem) {
        AddressInput addr = resolveShippingAddress(userId, req);

        List<OrderItemInput> items = req.getItems().stream()
                .map(i -> new OrderItemInput(i.getProductId(), i.getVariantId(), i.getQuantity())).toList();

        // Un comprador, un checkout a la vez: dos peticiones simultáneas con la misma clave no se veían entre sí,
        // creaban dos pedidos y, con saldo, cobraban los dos.
        orderEntityRepository.awaitTurn("checkout:" + userId);

        // Idempotencia a nivel de orden: si este mismo carrito (mismo idem) ya creó una
        // orden AÚN SIN PAGAR, la reutilizamos en vez de crear un duplicado. Así un intento
        // abandonado en la pasarela + un reintento no dejan dos órdenes.
        String idemKeyTrim = (idem != null && !idem.isBlank()) ? idem.trim() : null;
        // Idempotencia REAL del checkout: incluimos también PAID. Un reintento del MISMO Idempotency-Key que
        // ya produjo un pedido PAGADO debe devolver ESE pedido tal cual, nunca crear otro. Sin esto —como el
        // cargo al wallet es idempotente por clave— reenviar el idem creaba un pedido nuevo que se marcaba
        // PAID sin volver a cobrar (minteo de pedidos gratis ilimitados).
        CustomerOrderEntity reusable = idemKeyTrim == null
                ? null
                : orderEntityRepository
                        .findFirstByUserIdAndIdempotencyKeyAndStatusInOrderByCreatedAtDesc(userId, idemKeyTrim,
                                List.of(OrderStatus.PENDING, OrderStatus.AWAITING_PAYMENT, OrderStatus.PAID))
                        .orElse(null);
        if (reusable != null && reusable.getStatus() == OrderStatus.PAID) {
            return orderRepository.findById(reusable.getId())
                    .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        }
        boolean reused = reusable != null;

        Order created;
        if (reused) {
            created = orderRepository.findById(reusable.getId())
                    .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        } else {
            CreateOrderRequest orderReq = new CreateOrderRequest("ME-" + Instant.now().getEpochSecond(), addr, null,
                    items, req.getNotes(), req.getCouponCode(), req.getShippingOptionCode(), req.getShippingCarrier());
            created = newOrder(null, userId, orderReq);
        }

        // DROP-549: only charge the wallet when the requested method is WALLET.
        // For CARD/PAYPAL/USDT the order stays PENDING and the client follows up
        // with /me/orders/{id}/payment-intent for the external flow.
        String method = req.getPaymentMethod() == null ? WALLET : req.getPaymentMethod().toUpperCase();
        Order o = orderRepository.findById(created.getId())
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        if (WALLET.equals(method)) {
            long charge = created.getTotalCents();
            // Clave de idempotencia del cargo ACOTADA AL PEDIDO: el débito es único por pedido y no se puede
            // reutilizar la clave del cliente entre pedidos distintos para colar cargos a cero. La compone
            // WalletUseCase y no este método: el pago posterior del mismo pedido entra por otro camino, y
            // con un prefijo distinto en cada uno el monedero no deduplicaba y se debitaba dos veces.
            String idemKey = WalletUseCase.orderChargeKey(created.getId());
            walletUseCase.charge(userId, charge, created.getId(), idemKey, "Order " + created.getOrderNumber());
            o.setStatus(OrderStatus.PAID);
            // El dinero ya está cobrado: a la cola de compras de 1688. Los pagos externos (Stripe/PayPal)
            // planifican al confirmarse en PaymentUseCaseImpl; este camino cobra el wallet en el acto y
            // sin esta llamada el pedido quedaba SIN compra — y el freno, al ver cero compras, lo trataba
            // como pedido antiguo y dejaba emitir la guía sin mercancía comprada.
            supplierPurchases.planPurchases(o);
        } else {
            o.setStatus(OrderStatus.PENDING);
        }
        o = orderRepository.save(o);
        // AQUÍ NO SE AVISA A NADIE (15-oct-2026). Antes salía «Hemos recibido tu pedido» en cuanto se
        // creaba el pedido, y eso es antes de que el comprador haya elegido siquiera el método: el
        // correo le llegaba mientras seguía en la pantalla de pago. Decirle «hemos recibido tu pedido»
        // a quien todavía no ha pagado —y puede no llegar a hacerlo— anuncia algo que no ha ocurrido.
        // El primer correo es ahora el de pago confirmado, que lo manda PaymentUseCaseImpl y ya dice
        // lo que hay que decir: que el pago llegó y que el pedido se está preparando.

        // Sella el idem en la orden para que un reintento del MISMO carrito la reutilice
        // (se hace al final: save() de dominio hace update parcial y no toca esta columna).
        if (idemKeyTrim != null && !reused) {
            final UUID savedId = o.getId();
            orderEntityRepository.findById(savedId).ifPresent(e -> {
                e.setIdempotencyKey(idemKeyTrim);
                orderEntityRepository.save(e);
            });
        }

        // DROP-645/646: capture an affiliate conversion + commission for this confirmed order
        // (no-op if the customer has no live referral attribution). Solo la 1ª vez (no en reuso).
        // La comisión del afiliado se calcula sobre el importe de PRODUCTO que paga el cliente = subtotal
        // − descuento de referido (lo realmente cobrado por el producto, sin envío ni IVA).
        if (!reused) {
            long commissionBase = (long) o.getSubtotalCents() - o.getDiscountCents();
            referralProgram.onOrderPlaced(o.getId(), userId, commissionBase, o.getCurrency());
            // Después de crear el nuevo y en la misma transacción: si la creación falla, los viejos siguen.
            replaceUnpaidOrders(userId, o);
        }

        notifyCheckout(userId, created, o, reused);

        // Lo último del checkout: si el pedido ha quedado PAGADO (pago con saldo, que se cobra en el acto),
        // lo comprado sale de la cesta. Con pago externo (tarjeta/PayPal/USDT) el pedido sale PENDIENTE y
        // la cesta se queda INTACTA —el dinero puede no llegar nunca, y vaciarla aquí dejaría a la persona
        // sin pedido y sin cesta—: esa limpieza la hace PaymentUseCaseImpl al confirmarse el cobro. Va al
        // final porque el borrado se confirma en su propia transacción, y así ningún paso posterior puede
        // tumbar el pedido dejando la cesta ya vacía.
        if (o.getStatus() == OrderStatus.PAID) {
            clearPurchasedFromCart(o);
        }

        return o;
    }

    /**
     * Saca de la cesta las líneas del pedido recién pagado con saldo.
     *
     * <p>Un fallo limpiando NUNCA puede tumbar el cobro: el dinero ya se ha debitado del monedero y el
     * pedido está pagado. Dejar restos en la cesta es un mal mucho menor que perder un pago por no poder
     * borrar una fila, así que se registra el motivo —en claro, sin SQL— y el checkout sigue.
     */
    private void clearPurchasedFromCart(Order order) {
        try {
            cartService.removePurchased(order);
        } catch (RuntimeException e) {
            log.warn("Pedido {} PAGADO pero no se pudo vaciar la cesta: {}", order.getId(), ErrorMessages.humanize(e),
                    e);
        }
    }

    /**
     * Dirección de envío del pedido: la guardada que indique el cliente o la que llega en línea.
     *
     * <p>Una dirección guardada de OTRO usuario se responde 404 y no 403: un 403 confirmaría al atacante
     * que esa dirección existe. Y el destino se comprueba AQUÍ, antes de crear y cobrar nada, porque
     * descubrir después que no hay transporte deja un cobro que hay que reembolsar.
     */
    private AddressInput resolveShippingAddress(UUID userId, MeCheckoutDtoIn req) {
        AddressInput addr = req.getShippingAddressInline();
        if (req.getShippingAddressId() != null) {
            UserAddressEntity saved = userAddressRepository.findById(req.getShippingAddressId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.ADDRESS_NOT_FOUND));
            if (!saved.getUser().getId().equals(userId)) {
                throw new NotFoundException(IdentityErrorCode.ADDRESS_NOT_FOUND);
            }
            // El email del destinatario es el de la direccion guardada; sin el, el de la cuenta del comprador
            // (el transportista lo pide para avisar de la entrega).
            String email = saved.getEmail() != null && !saved.getEmail().isBlank()
                    ? saved.getEmail()
                    : userRepository.findById(userId).map(u -> u.getEmail()).orElse(null);
            addr = new AddressInput(saved.getFullName(), saved.getPhone(), email, saved.getLine1(), saved.getLine2(),
                    saved.getCity(), saved.getState(), saved.getPostalCode(), saved.getCountry(),
                    saved.getHouseNumber());
        }
        if (addr == null) {
            throw new BusinessException(ErrorCode.SHIPPING_ADDRESS_REQUIRED);
        }
        requireServiceableDestination(addr);
        return addr;
    }

    /** Lo que se cobra tiene que poder entregarse, venga el pedido de la web, de un socio o de una tienda. */
    private void requireServiceableDestination(AddressInput addr) {
        String destination = addr.country();
        // Al ROUTER y no a un transportista suelto: con uno solo se rechazaban los destinos que únicamente
        // cubre el otro. Ver FulfillmentRouter.algunoLlegaA.
        if (!router.anyReaches(destination)) {
            throw new BusinessException(ShippingErrorCode.DESTINATION_NOT_SERVED, destination);
        }
        // El código postal tiene que ser el del país elegido. Va ANTES del bloqueo de zonas y no es un
        // detalle de formulario: las zonas excluidas se comparan por número, así que un código con una
        // letra de más («07001A») quedaba fuera de la comparación y colaba un envío a Baleares.
        PostalCodeCheck.require(addr.country(), addr.postalCode());
        // Dentro de un país servible hay zonas que el transportista excluye —en España, Baleares,
        // Canarias, Ceuta y Melilla—. Se comprueba AQUÍ, antes de cobrar: aceptarlo dejaría un pedido
        // pagado que nadie puede despachar.
        if (unserviceableZoneService.isUnserviceable(addr.country(), addr.postalCode())) {
            throw new BusinessException(ErrorCode.UNSERVICEABLE_POSTAL_CODE, addr.postalCode());
        }
    }

    /**
     * Avisos del checkout. Se publican en la misma transacción que el pedido para que nunca quede un
     * "pedido sin notificación": el correo de "pedido recibido" solo la primera vez —en el reintento de un
     * carrito ya existente se envió antes—, y el de pago confirmado con su factura solo cuando la orden ya
     * sale PAID, que es el caso de haber pagado con el saldo del monedero.
     */
    /**
     * Avisa a quien compró de que su pedido ha avanzado.
     *
     * <p>Los avisos de enviado y entregado existían desde hacía tiempo y no los llamaba nadie: el
     * cliente veía su pedido moverse en la pantalla del pedido —si entraba a mirar— pero no recibía
     * nada. Ahora se avisa en cada paso que la pantalla enseña.
     *
     * <p>Un fallo al avisar no puede tumbar el avance del pedido, que ya está guardado: la mercancía se
     * movió de verdad y volver atrás por no haber podido mandar un correo sería peor que el silencio.
     */
    private void notifyProgress(Order o, String status) {
        if (o.getUserId() == null) {
            return;
        }
        try {
            userRepository.findById(o.getUserId()).ifPresent(u -> {
                switch (status) {
                    case "SHIPPED" -> notificationsPublisher.orderShipped(o.getUserId(), u.getEmail(),
                            o.getOrderNumber(), o.getCarrier(), o.getTrackingNumber(), u.getLanguage());
                    case "DELIVERED" -> notificationsPublisher.orderDelivered(o.getUserId(), u.getEmail(),
                            o.getOrderNumber(), u.getLanguage());
                    default -> notificationsPublisher.dispatch("ORDER_FORWARDED", o.getUserId(), u.getEmail(),
                            Map.of("orderNumber", o.getOrderNumber()), u.getLanguage());
                }
            });
        } catch (RuntimeException e) {
            log.warn("No se pudo avisar del avance a {} del pedido {}: {}", status, o.getOrderNumber(), e.getMessage());
        }
    }

    private void notifyCheckout(UUID userId, Order created, Order placed, boolean reused) {
        String totalPlain = BigDecimal.valueOf(created.getTotalCents())
                .divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP).toPlainString();
        userRepository.findById(userId).ifPresent(u -> {
            if (!reused) {
                notificationsPublisher.orderPlaced(userId, u.getEmail(), created.getOrderNumber(), totalPlain,
                        created.getCurrency(), u.getLanguage());
            }
            if (placed.getStatus() == OrderStatus.PAID) {
                orderEmailService.paymentConfirmed(placed, u.getEmail(), u.getLanguage(), WALLET);
                // Y en el buzón de la aplicación. Hasta ahora el pago solo salía por correo y por el
                // bus: quien pagaba desde el móvil abría «Avisos» y lo encontraba VACÍO con el pedido
                // ya cobrado. Best-effort: un fallo aquí no puede tumbar un cobro que ya ha ocurrido.
                try {
                    notificationUseCase.orderPaid(userId, placed.getId(), placed.getOrderNumber(), u.getLanguage());
                } catch (RuntimeException e) {
                    log.warn("No se pudo dejar el aviso de pago del pedido {}: {}", placed.getOrderNumber(),
                            e.getMessage());
                }
            }
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Order getMyOrderDetail(UUID userId, UUID id, String lang) {
        Order o = orderRepository.findById(id).orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        if (!userId.equals(o.getUserId()))
            throw new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND);
        resolveItemTitles(o, lang);
        return o;
    }

    /* ============ Helpers ============ */

    /** Enriches the order, publishes the lifecycle webhook with the legacy payload shape. */
    private Order publishAndEnrich(Order o, String eventType) {
        Order enriched = enrich(o);
        webhooks.publish(eventType, o.getId().toString(), toWebhookPayload(enriched));
        // Auto-sync del índice OpenSearch en cada transición de estado (forward/ship/deliver/cancel/refund).
        orderIndexer.indexOrder(o.getId());
        return enriched;
    }

    /**
     * «Va en camino» y «entregado» son del PAQUETE: si lo comparten varios pedidos sale un solo aviso, el del
     * principal, que los nombra a todos.
     */
    private void notifyParcelMilestone(Order o, String emailKind, String status) {
        OrderCompanions.Companions with = companions.of(o.getId());
        if (with.silent()) {
            return;
        }
        Order named = with.orderNumbers().isEmpty() ? o : o.withOrderNumber(with.nameWith(o.getOrderNumber()));
        sendOrderEmail(named, emailKind);
        notifyProgress(named, status);
    }

    /** Resuelve email/idioma del comprador y dispara el email transaccional del pedido. */
    private void sendOrderEmail(Order o, String kind) {
        if (o.getUserId() == null) {
            return;
        }
        userRepository.findById(o.getUserId()).ifPresent(u -> {
            switch (kind) {
                case "shipped" -> {
                    boolean onDelivery = carriers.paysTaxesOnDelivery(o);
                    orderEmailService.shipped(o, u.getEmail(), u.getLanguage(), onDelivery);
                    noticeInApp(o, ShipmentPhase.EN_TRANSITO, u.getLanguage(), onDelivery);
                }
                case "delivered" -> {
                    orderEmailService.delivered(o, u.getEmail(), u.getLanguage());
                    noticeInApp(o, ShipmentPhase.ENTREGADO, u.getLanguage(), false);
                }
                default -> {
                    /* sin email para otros estados */ }
            }
        });
    }

    /**
     * El aviso del buzón (y, por su evento, el push) de que el pedido salió o llegó: {@code ORDER_SHIPPED} y
     * {@code ORDER_DELIVERED}. Va aquí, con el correo y no con los de fase del seguimiento, para que salga una
     * sola vez por pedido y también cuando un administrador lo marca a mano. Best-effort: no tumba la transición.
     */
    private void noticeInApp(Order o, ShipmentPhase phase, String lang, boolean taxesOnDelivery) {
        try {
            notificationUseCase.orderShipmentPhase(o.getUserId(), o.getId(), o.getOrderNumber(), phase, lang, false,
                    taxesOnDelivery);
        } catch (RuntimeException e) {
            log.warn("No se pudo dejar el aviso {} del pedido {} en el buzón: {}", phase.eventType(),
                    o.getOrderNumber(), e.getMessage());
        }
    }

    /**
     * Email de reembolso enriquecido: resuelve del pago satisfactorio el método original y la moneda
     * cobrada para que el correo muestre el importe exacto y el destino correcto del reembolso.
     *
     * @param toWallet true si el reembolso se acreditó al saldo (inmediato); false = al método original.
     */
    private void sendRefundEmail(Order o, boolean toWallet) {
        if (o.getUserId() == null) {
            return;
        }
        // REFUNDED también, y es el caso normal: cuando se manda el correo, el reembolso en el proveedor
        // ya ha pasado el pago de SUCCEEDED a REFUNDED. Buscar solo SUCCEEDED no lo encontraba y el correo
        // caía a los valores por defecto —«billetera» y la divisa del pedido— para un dinero que había
        // vuelto a la tarjeta en otra moneda (visto en preproducción el 19-nov-2026).
        Payment paid = paymentUseCase.listOrderPayments(o.getId()).stream()
                .filter(p -> p.getStatus() == PaymentStatus.SUCCEEDED || p.getStatus() == PaymentStatus.REFUNDED)
                .findFirst().orElse(null);
        String method = paid != null && paid.getMethod() != null ? paid.getMethod().name() : WALLET;
        // Se devuelve en la divisa en que se COBRÓ; si el pago no la fijó, la del pedido.
        String ccy = Texts.firstNonBlankOr("USD", paid != null ? paid.getSettlementCurrency() : null, o.getCurrency());
        userRepository.findById(o.getUserId()).ifPresent(u -> {
            orderEmailService.refunded(o, u.getEmail(), u.getLanguage(), toWallet, ccy, method);
            // Y en el buzón de la app (categoría PEDIDO, con el pedido). Best-effort: el dinero ya se devolvió.
            try {
                notificationUseCase.orderRefunded(o.getUserId(), o.getId(), o.getOrderNumber(), u.getLanguage());
            } catch (RuntimeException e) {
                log.warn("No se pudo dejar el aviso de reembolso del pedido {}: {}", o.getOrderNumber(),
                        e.getMessage());
            }
        });
    }

    /** Fills the cross-aggregate read fields (customerEmail/shopName/shopHandle/supplierName). */
    private Order enrich(Order o) {
        if (o.getUserId() != null) {
            userRepository.findById(o.getUserId()).ifPresent(u -> o.setCustomerEmail(u.getEmail()));
            buyerShops.latestShopHandle(o.getUserId()).ifPresent(shopHandle -> {
                o.setShopName(shopHandle);
                o.setShopHandle(shopHandle);
            });
        }
        if (o.getItems() != null && !o.getItems().isEmpty() && o.getItems().get(0).getSupplierName() != null) {
            o.setSupplierName(o.getItems().get(0).getSupplierName());
        }
        return o;
    }

    /**
     * DROP-537: resolves each line's display title for the request language using the
     * legacy fallback chain product_translation[lang] -> [en] -> snapshot -> titleZh and
     * stores it back into {@code titleSnapshot} so the api mapper stays free of logic.
     */
    private void resolveItemTitles(Order o, String lang) {
        if (o.getItems() == null)
            return;
        for (OrderItem i : o.getItems()) {
            Map<String, String> titles = i.getProductTitles();
            String title = null;
            if (titles != null) {
                title = titles.get(lang == null ? null : lang.toLowerCase());
                if (title == null)
                    title = titles.get("en");
            }
            if (title == null) {
                title = i.getTitleSnapshot() != null ? i.getTitleSnapshot() : i.getProductTitleZh();
            }
            i.setTitleSnapshot(title);
        }
    }

    /** Build the webhook envelope data payload, preserving the legacy row shape. */
    private Map<String, Object> toWebhookPayload(Order o) {
        Map<String, Object> r = new HashMap<>();
        r.put("id", o.getId());
        r.put("orderNumber", o.getOrderNumber());
        r.put("status", o.getStatus().name());
        r.put("partnerAppId", o.getPartnerAppId());
        r.put("subtotalCents", o.getSubtotalCents());
        r.put("shippingCents", o.getShippingCents());
        r.put("totalCents", o.getTotalCents());
        r.put("currency", o.getCurrency());
        r.put("itemCount", o.getItems() != null ? o.getItems().size() : 0);
        r.put("placedAt", o.getPlacedAt());
        r.put("forwardedAt", o.getForwardedAt());
        r.put("shippedAt", o.getShippedAt());
        r.put("deliveredAt", o.getDeliveredAt());
        r.put("cancelledAt", o.getCancelledAt());
        if (o.getCustomerEmail() != null)
            r.put("customerEmail", o.getCustomerEmail());
        if (o.getShopName() != null) {
            r.put("shopName", o.getShopName());
            r.put("shopHandle", o.getShopHandle());
        }
        if (o.getSupplierName() != null)
            r.put("supplierName", o.getSupplierName());
        return r;
    }

    /** Título del producto en {@code lang} para el snapshot del pedido (fallback en → es → cualquiera → zh). */
    private String orderTitle(ProductEntity p, String lang) {
        String byLang = translationTitle(p, lang);
        if (byLang != null) {
            return byLang;
        }
        String en = translationTitle(p, "en");
        if (en != null) {
            return en;
        }
        String es = translationTitle(p, "es");
        if (es != null) {
            return es;
        }
        if (p.getTranslations() != null) {
            for (ProductTranslationEntity tr : p.getTranslations()) {
                if (tr.getTitle() != null && !tr.getTitle().isBlank()) {
                    return tr.getTitle();
                }
            }
        }
        return p.getTitleZh();
    }

    private String translationTitle(ProductEntity p, String lang) {
        if (p.getTranslations() == null || lang == null) {
            return null;
        }
        return p.getTranslations().stream().filter(
                tr -> lang.equalsIgnoreCase(tr.getLanguage()) && tr.getTitle() != null && !tr.getTitle().isBlank())
                .map(ProductTranslationEntity::getTitle).findFirst().orElse(null);
    }

    /** Applies an inline address onto the order's flat shipping/billing snapshot fields. */
    private void applyAddress(Order order, AddressInput in, boolean billing) {
        if (billing) {
            order.setBillingFullName(in.fullName());
            order.setBillingPhone(in.phone());
            order.setBillingEmail(in.email());
            order.setBillingLine1(in.line1());
            order.setBillingLine2(in.line2());
            order.setBillingHouseNumber(in.houseNumber());
            order.setBillingCity(in.city());
            order.setBillingState(in.state());
            order.setBillingPostalCode(in.postalCode());
            order.setBillingCountry(in.country());
        } else {
            order.setShippingFullName(in.fullName());
            order.setShippingPhone(in.phone());
            order.setShippingEmail(in.email());
            order.setShippingLine1(in.line1());
            order.setShippingLine2(in.line2());
            order.setShippingHouseNumber(in.houseNumber());
            order.setShippingCity(in.city());
            order.setShippingState(in.state());
            order.setShippingPostalCode(in.postalCode());
            order.setShippingCountry(in.country());
        }
    }

    private String generateOrderNumber() {
        long ts = Instant.now().getEpochSecond();
        int rnd = RNG.nextInt(9000) + 1000;
        return "NX-" + ts + "-" + rnd;
    }

    /** El idioma de quien compró, que es quien lee los pasos del seguimiento. */
    private String buyerLanguage(Order o) {
        return Languages.shortened(o.getUserId() == null
                ? null
                : userRepository.findById(o.getUserId()).map(UserEntity::getLanguage).orElse(null));
    }

    /**
     * Deja constancia en el seguimiento de un paso que marcó una persona, no el transportista.
     *
     * <p>Se etiqueta como ADMIN para que el timeline distinga lo que informó el carrier de lo que se
     * anotó a mano, y se escribe en un try-catch: perder una línea del seguimiento es un incordio, pero
     * tumbar la transición del pedido por ello sería peor.
     *
     * <p><b>Sólo si el hito no está ya contado.</b> Estas transiciones no las dispara únicamente el botón
     * del panel: {@code FulfillmentSyncScheduler} llama a {@code shipOrder}/{@code deliverOrder} cuando el
     * transportista informa del avance, precisamente para que salgan el correo y el webhook. Por ese
     * camino el hito llega dos veces —el evento del carrier y esta anotación— y el cliente lo lee dos
     * veces en su seguimiento: se vio en la certificación del 18-ago-2026, con «Entregado al destinatario»
     * repetido con dos segundos de diferencia, y antes «Recogido por el transportista» seguido de
     * «Paquete recogido por el transportista», que es el mismo hecho con otras palabras.
     *
     * <p>La anotación no se puede quitar sin más: hay pedidos que avanzan a mano, sin transportista que
     * informe, y sin ella el cliente ve la barra en «Entregado» y el detalle parado en «Envío registrado»
     * —que es justo cuando escribe preguntando dónde está su pedido—.
     */
    private void appendManualStep(Order o, OrderStatus status, OrderMessage step) {
        try {
            if (alreadyReportedByCarrier(o, status)) {
                return;
            }
            trackingRepository.save(OrderTrackingEventEntity.builder().orderId(o.getId()).status(status.name())
                    .description(step.of(buyerLanguage(o))).location(o.getShippingCountry()).source("ADMIN")
                    .occurredAt(Instant.now()).createdAt(Instant.now()).build());
        } catch (RuntimeException e) {
            log.warn("No se pudo anotar el paso {} en el seguimiento del pedido {}: {}", status, o.getOrderNumber(),
                    e.getMessage());
        }
    }

    /**
     * ¿El transportista ya contó este hito en el seguimiento?
     *
     * <p>Se compara por ESTADO y no por el texto: la descripción la escribe el carrier en sus términos
     * y en su idioma —«Delivered to recipient», «Entregado al destinatario»—, así que cotejar
     * descripciones daría por nuevo lo que ya está contado en cuanto cambie una palabra.
     *
     * <p>Sólo cuentan los eventos del carrier: los {@code ADMIN} son estas mismas anotaciones y los
     * {@code SYSTEM} son transiciones internas, así que tomarlos por información del transportista
     * silenciaría el paso en los pedidos que avanzan a mano, que son los que más lo necesitan.
     */
    private boolean alreadyReportedByCarrier(Order o, OrderStatus status) {
        for (OrderTrackingEventEntity event : trackingRepository.findByOrderIdOrderByOccurredAtAsc(o.getId())) {
            boolean fromCarrier = event.getSource() != null && !"ADMIN".equals(event.getSource())
                    && !"SYSTEM".equals(event.getSource());
            if (fromCarrier && status.name().equals(event.getStatus())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Los productos del pedido, que el enrutador necesita para decidir qué líneas admiten la mercancía:
     * la de ropa de YunExpress solo lleva textil. Las líneas cuyo producto ya no está en el catálogo se
     * omiten en vez de bloquear: no hay ficha que consultar y dejar el pedido sin envío sería peor.
     */
    private java.util.List<ProductEntity> productsOf(Order order) {
        java.util.List<ProductEntity> products = new java.util.ArrayList<>();
        if (order.getItems() == null) {
            return products;
        }
        for (OrderItem item : order.getItems()) {
            if (item.getProductId() == null) {
                continue;
            }
            productRepository.findById(item.getProductId()).ifPresent(products::add);
        }
        return products;
    }

    /**
     * Las líneas del pedido para repartirlas en bultos y contar sus partidas arancelarias. Es el mismo cálculo
     * que se le mostró al cliente en el checkout y el que hace la emisión, para que lo cobrado y lo declarado
     * coincidan: con el peso Y LAS MEDIDAS reales (antes iban a cero, y el reparto podía contar otros bultos
     * que la emisión).
     */
    private java.util.List<CustomsDutyLinesService.Line> customsLinesOf(Order order) {
        java.util.List<CustomsDutyLinesService.Line> lines = new java.util.ArrayList<>();
        for (OrderItem item : order.getItems()) {
            if (item.getProductId() == null) {
                continue;
            }
            ProductEntity p = productRepository.findById(item.getProductId()).orElse(null);
            if (p == null) {
                continue;
            }
            ProductVariantEntity v = p.getVariants().stream()
                    .filter(x -> item.getVariantId() != null && item.getVariantId().equals(x.getId())).findFirst()
                    .orElse(null);
            // La descripción tiene que ser la MISMA que se le transmite al transportista, o el arancel
            // que se cobra y el que se declara cuentan líneas distintas. Allí manda el título inglés
            // CONGELADO en el pedido y solo a falta de él el del producto (ver `englishName` en
            // YunExpressFulfillmentService); aquí se replica ese orden, que además es el correcto: un
            // pedido antiguo debe seguir contando por lo que se declaró, no por cómo se llame el
            // producto hoy.
            // El SNAPSHOT manda sobre todo lo demás: si el grupo se aprobó después de cobrar, este
            // pedido sigue contando por lo que se declaró. Sin esta prioridad, la vista previa habría
            // contado una línea y el despacho contaría dos, y esos 3 EUR los pondría el comercio.
            String declaredDescription = item.getDeclaredDescription() != null
                    && !item.getDeclaredDescription().isBlank()
                            ? item.getDeclaredDescription()
                            : item.getProductTitles() != null && item.getProductTitles().get("en") != null
                                    && !item.getProductTitles().get("en").isBlank()
                                            ? item.getProductTitles().get("en")
                                            : DeclarationLine.descriptionOf(p);
            lines.add(new CustomsDutyLinesService.Line(p.getId(), p.getHsCode(), declaredDescription,
                    p.getCountryOfOrigin(), Math.max(1, item.getQuantity()), item.getUnitPriceCents(),
                    ProductWeight.unitGrams(p, v),
                    ParcelAggregator.dimension(p.getLengthMm(), v != null ? v.getLengthMm() : null),
                    ParcelAggregator.dimension(p.getWidthMm(), v != null ? v.getWidthMm() : null),
                    ParcelAggregator.dimension(p.getHeightMm(), v != null ? v.getHeightMm() : null),
                    ParcelAggregator.hasBattery(p), CustomsDutyLinesService.groupOf(p)));
        }
        return lines;
    }

    /**
     * Los productos del pedido, para que la bolsa los cuente UNA VEZ CADA UNO.
     *
     * <p>Con su cantidad: el subsidio va en el precio de cada unidad y la bolsa cuenta el de cada una
     * (13-dic-2026).
     */
    private List<ProductSubsidyService.Units> orderUnits(Order order) {
        List<ProductSubsidyService.Units> out = new ArrayList<>();
        for (OrderItem item : order.getItems()) {
            if (item.getProductId() == null) {
                continue;
            }
            ProductEntity p = productRepository.findById(item.getProductId()).orElse(null);
            if (p != null) {
                out.add(new ProductSubsidyService.Units(p, item.getQuantity()));
            }
        }
        return out;
    }
}
