package com.nx036.dropshipping.application.usecase.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.api.exception.WebhookProcessingException;
import com.nx036.dropshipping.application.service.CartService;
import com.nx036.dropshipping.application.service.OrderAmounts;
import com.nx036.dropshipping.application.service.OrderChargeService;
import com.nx036.dropshipping.application.service.OrderEmailService;
import com.nx036.dropshipping.application.service.PartnerPlanSyncService;
import com.nx036.dropshipping.application.service.StockService;
import com.nx036.dropshipping.application.service.SubscriptionNotificationService;
import com.nx036.dropshipping.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.application.usecase.CustomerSubscriptionUseCase;
import com.nx036.dropshipping.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.application.usecase.RechargeOptions;
import com.nx036.dropshipping.application.usecase.WalletUseCase;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.DomainException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.ErrorMessages;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.AfterCommitEffects;
import com.nx036.dropshipping.common.application.service.AuditLogger;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.common.infrastructure.integration.payment.PaymentClientHolder;
import com.nx036.dropshipping.common.infrastructure.integration.payment.ProdLikeProfile;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.domain.enums.OrderStatus;
import com.nx036.dropshipping.domain.enums.PaymentMethod;
import com.nx036.dropshipping.domain.enums.PaymentStatus;
import com.nx036.dropshipping.domain.model.Order;
import com.nx036.dropshipping.domain.model.Payment;
import com.nx036.dropshipping.domain.model.Wallet;
import com.nx036.dropshipping.domain.repository.OrderRepository;
import com.nx036.dropshipping.domain.repository.PaymentRepository;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.infrastructure.integration.payment.PayPalGateway;
import com.nx036.dropshipping.infrastructure.integration.payment.PaymentGateway;
import com.nx036.dropshipping.infrastructure.integration.payment.StripeGateway;
import com.nx036.dropshipping.infrastructure.integration.stripe.StripeService;
import com.nx036.dropshipping.infrastructure.persistence.entity.PaymentEntity;
import com.nx036.dropshipping.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.messaging.application.usecase.NotificationUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.stripe.exception.StripeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates wallet recharges and order payments across the 3 payment gateways.
 * Idempotency-Key is honored: the same key returns the same {@link Payment} without
 * re-initiating with the provider. Once a payment reaches SUCCEEDED, the wallet is
 * credited (deposit) or the order is marked PAID.
 *
 * <p>Operates on the {@link Payment} domain model and delegates persistence to the
 * domain port. The gateway collaborators require the managed {@code PaymentEntity}
 * (they read the generated id + the managed user), so the JPA adapter is used to
 * fetch the persisted entity for the gateway call only. Logic moved verbatim out of
 * the legacy {@code PaymentService}, preserving the money semantics exactly.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentUseCaseImpl implements PaymentUseCase {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String AMOUNT_USD_CENTS = "amount_usd_cents";
    private static final String ORDER_PAYMENT = "ORDER_PAYMENT";
    private static final String MOCK_CONFIRM = "mock_confirm";
    private static final String PAYPAL_MOCK = "paypal_mock_";
    private static final String AMOUNTCENTS = "amountCents";
    private static final String PAYMENTID = "paymentId";
    private static final String NO_MATCH = "no-match";
    private static final String PI_MOCK = "pi_mock_";
    private static final String CS_MOCK = "cs_mock_";
    private static final String ORDERID = "orderId";
    private static final String METHOD = "method";
    private static final String STATUS = "status";
    private static final String ERROR = "error";
    private static final String PAYMENT_INTENT = "paymentIntent";
    /** Código de ErrorCode: el pedido está cancelado o sustituido y ya no admite cobro (HTTP 409). */
    private static final String ORDER_NOT_PAYABLE = "ORDER_NOT_PAYABLE";
    /** Pagos que esperan al comprador: el único estado en el que un pedido cerrado puede anularlos. */
    private static final List<PaymentStatus> PAYMENTS_IN_PROGRESS = List.of(PaymentStatus.PENDING,
            PaymentStatus.PROCESSING, PaymentStatus.REQUIRES_ACTION);
    /**
     * El dinero no se ha podido devolver al método original. El texto que lee el cliente lo resuelve
     * {@code ErrorCode} en su idioma; el motivo literal de la pasarela viaja en el detalle y en el log.
     */
    private static final String REFUND_NOT_POSSIBLE = "REFUND_NOT_POSSIBLE";
    /** Código con el que Stripe rechaza devolver un cargo que ya está devuelto por completo. */
    private static final String STRIPE_ALREADY_REFUNDED = "charge_already_refunded";

    private final List<PaymentGateway> gateways;
    private final PaymentRepository paymentRepository;
    private final PaymentJpaRepositoryAdapter paymentJpaRepositoryAdapter;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;

    /** Perfiles Spring activos: se usa para prohibir los pagos simulados en pro/pre (fail-closed). */
    @Value("${spring.profiles.active:}")
    private String activeProfiles;
    private final WalletUseCase walletUseCase;
    private final StripeService stripeService;
    private final AuditLogger auditLogger;
    private final PartnerPlanSyncService partnerPlanSyncService;
    private final CustomerSubscriptionUseCase customerSubscriptionUseCase;
    private final SubscriptionNotificationService subscriptionNotificationService;
    private final ObjectMapper objectMapper;
    private final OrderEmailService orderEmailService;
    private final CurrencyRateService currencyRateService;
    /** La cuenta del pedido, compartida con el checkout, la ficha del cliente y el panel. */
    private final OrderAmounts orderAmounts;
    private final StockService stockService;
    /** Al cobrar hay que dejar anotado qué comprar en 1688 y a qué proveedor. */
    private final SupplierPurchaseService supplierPurchaseService;
    /** Avisos al responsable cuando una pasarela deja de cobrar. */
    private final OpsAlertService opsAlertService;
    private final OrderChargeService orderChargeService;
    /** La cesta sincronizada: lo comprado sale de ella en cuanto el pedido queda PAGADO. */
    private final CartService cartService;
    /** El aviso del pago en el buzón de la app (y, por él, el push «mis pedidos»). */
    private final NotificationUseCase notificationUseCase;
    /** Correo, PDF y aviso del cobro: tras el commit, nunca dentro de la transacción que sostiene el cerrojo. */
    private final AfterCommitEffects afterCommitEffects;

    @Override
    @Transactional
    public Payment initiateRecharge(UUID userId, PaymentMethod method, Long amountUsdCents, String currencyDisplay,
            BigDecimal amountDisplay, String idempotencyKey, String cryptoChain) {
        // El importe canónico en USD se calcula EN EL BACKUP a partir de lo que el usuario introdujo en su
        // divisa activa (amountDisplay + currencyDisplay). Solo se usa amountUsdCents del cliente como
        // fallback si no llega importe en divisa (compatibilidad hacia atrás).
        assertPayPalAvailable(method);
        long usdCents = resolveRechargeUsdCents(amountUsdCents, currencyDisplay, amountDisplay);
        if (usdCents < 100)
            throw new BusinessException(OrderErrorCode.RECHARGE_BELOW_MINIMUM, "1 USD");
        if (usdCents > 1_000_000_00L)
            throw new BusinessException(OrderErrorCode.RECHARGE_ABOVE_MAXIMUM, "1.000.000 USD");

        // idempotency
        Optional<Payment> existing = existingByIdempotencyKey(idempotencyKey, userId);
        if (existing.isPresent()) {
            log.info("Returning existing payment for idempotency-key={}", idempotencyKey);
            return existing.get();
        }

        if (userRepository.findById(userId).isEmpty())
            throw new NotFoundException(IdentityErrorCode.USER_NOT_FOUND);
        Wallet wallet = walletUseCase.getOrCreate(userId);

        // Moneda de cobro de la recarga: MISMA lógica que el checkout. Con Stripe (CARD) se cobra en EUR si
        // el usuario trabaja la web en EUR; en cualquier otra divisa se cobra el equivalente en USD. PayPal
        // liquida en USD y USDT en USDT. El saldo del wallet SIEMPRE se acredita en USD canónico.
        String displayCcy = currencyDisplay != null && !currencyDisplay.isBlank() ? currencyDisplay : "USD";
        boolean stripeEur = method == PaymentMethod.CARD && "EUR".equalsIgnoreCase(displayCcy);
        String settlementCcy = settlementCurrencyFor(method, stripeEur);
        BigDecimal settlementAmount = rechargeSettlementAmount(settlementCcy, displayCcy, usdCents, amountDisplay);

        Payment p = Payment.builder().userId(userId).walletId(wallet.getId()).method(method)
                .status(PaymentStatus.PENDING).amountDisplay(amountDisplay).currencyDisplay(currencyDisplay)
                .amountUsdCents(usdCents).settlementCurrency(settlementCcy).settlementAmount(settlementAmount)
                // Desde dónde se paga decide a qué dirección devuelve la pasarela al terminar. Se
                // guarda con el pago porque su respuesta llega después, en otra petición, y para
                // entonces ya no hay cabecera que mirar.
                .clientTarget(PaymentClientHolder.get()).idempotencyKey(idempotencyKey).build();
        p = paymentRepository.save(p);

        PaymentGateway gw = resolveGateway(method);
        PaymentGateway.InitiateResult result = initiateOrAlert(gw, p.getId(), "recarga de saldo");

        p.setProvider(gw.providerName());
        p.setProviderRef(result.providerRef());
        p.setProviderResponse(result.raw() != null ? result.raw() : new HashMap<>());
        applyCryptoDetails(p, result);
        p.setStatus(PaymentStatus.REQUIRES_ACTION);
        p = paymentRepository.save(p);

        auditLogger.log("payment.initiate", p.getUserEmail(),
                Map.of(PAYMENTID, p.getId(), METHOD, method, AMOUNT_USD_CENTS, usdCents));

        // attach client metadata to provider_response so the controller can return it
        Map<String, Object> meta = new HashMap<>(p.getProviderResponse());
        putRedirectMetadata(meta, result);
        putCryptoMetadata(meta, result, p.getCryptoExpiresAt());
        p.setProviderResponse(meta);
        return paymentRepository.save(p);
    }

    /**
     * Moneda en la que se liquida el cobro. El orden de comprobación es el importante: USDT manda sobre
     * todo lo demás (la cripto se liquida en su propia moneda); solo después se mira si Stripe puede
     * cobrar en EUR. Cualquier otro caso liquida en USD, la divisa canónica del sistema.
     */
    private static String settlementCurrencyFor(PaymentMethod method, boolean stripeEur) {
        if (method == PaymentMethod.USDT) {
            return "USDT";
        }
        return stripeEur ? "EUR" : "USD";
    }

    /**
     * Pago ya creado con esa Idempotency-Key POR ESTA MISMA PERSONA, si lo hay.
     *
     * <p>El filtro por propietario no es una precaución: sin él esto era un IDOR. Se buscaba solo por
     * clave y se devolvía el pago tal cual, con su `clientSecret` dentro —el secreto con el que se
     * autentica el cobro en la pasarela—. Quien acertara con la clave de otra persona recibía su cobro,
     * y acertar no era descabellado: la compone el cliente a partir de método, importe y divisa, que
     * son pocos valores.
     *
     * <p>El checkout ya lo hacía bien (`findFirstByUserIdAndIdempotencyKeyAndStatusIn`); aquí faltaba.
     * Cerrarlo en el servidor es lo que hace que deje de importar cuánta entropía ponga cada cliente
     * en su clave.
     *
     * <p>Una clave que choque con la de otra persona cae aquí como «no hay nada que reutilizar» y se
     * abre un cobro nuevo, que es lo correcto: ese cobro es de quien lo pide.
     */
    private Optional<Payment> existingByIdempotencyKey(String idempotencyKey, UUID userId) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return paymentRepository.findByIdempotencyKey(idempotencyKey)
                .filter(payment -> userId != null && userId.equals(payment.getUserId()));
    }

    /** Fija en el pago la dirección cripto que devolvió la pasarela y su vencimiento (30 min). */
    private static void applyCryptoDetails(Payment p, PaymentGateway.InitiateResult result) {
        if (result.cryptoAddress() == null) {
            return;
        }
        p.setCryptoAddress(result.cryptoAddress());
        p.setCryptoChain(result.cryptoChain());
        p.setQrUrl(result.qrUrl());
        p.setCryptoExpiresAt(Instant.now().plus(Duration.ofMinutes(30)));
    }

    /** Datos que el front necesita para terminar el pago fuera de la app (secret de Stripe, URL de PayPal). */
    private static void putRedirectMetadata(Map<String, Object> meta, PaymentGateway.InitiateResult result) {
        if (result.clientSecret() != null) {
            meta.put("clientSecret", result.clientSecret());
        }
        if (result.approveUrl() != null) {
            meta.put("approveUrl", result.approveUrl());
        }
    }

    /** Datos de la dirección cripto (solo USDT); {@code expiresAt} es el vencimiento ya fijado en el pago. */
    private static void putCryptoMetadata(Map<String, Object> meta, PaymentGateway.InitiateResult result,
            Instant expiresAt) {
        if (result.cryptoAddress() == null) {
            return;
        }
        meta.put("cryptoAddress", result.cryptoAddress());
        meta.put("cryptoChain", result.cryptoChain());
        meta.put("qrUrl", result.qrUrl());
        meta.put("expiresAt", expiresAt != null ? expiresAt.toString() : null);
    }

    /**
     * Importe a cobrar de la recarga en la moneda de liquidación:
     * <ul>
     *   <li>USD → el USD canónico (amountUsdCents / 100).</li>
     *   <li>Liquidación == divisa que ve el usuario (EUR) y viene su importe → se cobra EXACTAMENTE lo que
     *       introdujo, sin reconvertir (evita desfases de céntimos).</li>
     *   <li>En otro caso → se convierte el USD canónico a la moneda de liquidación con la tasa del día.</li>
     * </ul>
     */
    private BigDecimal rechargeSettlementAmount(String settlementCcy, String displayCcy, long amountUsdCents,
            BigDecimal amountDisplay) {
        BigDecimal usd = BigDecimal.valueOf(amountUsdCents).movePointLeft(2);
        if ("USD".equalsIgnoreCase(settlementCcy)) {
            return usd;
        }
        if (amountDisplay != null && settlementCcy.equalsIgnoreCase(displayCcy)) {
            return amountDisplay;
        }
        return currencyRateService.usdTo(usd, settlementCcy);
    }

    /** Importes base de recarga (en USD) sobre los que se generan los presets de cada divisa. */
    private static final int[] RECHARGE_PRESETS_USD = {10, 25, 50, 100, 250, 500};

    /**
     * Importe canónico en USD (céntimos) de la recarga. Se calcula EN EL BACKEND a partir de lo que el
     * usuario introdujo en su divisa activa; solo se cae al {@code amountUsdCents} del cliente si no llega
     * importe en divisa (compatibilidad).
     */
    private long resolveRechargeUsdCents(Long amountUsdCents, String currencyDisplay, BigDecimal amountDisplay) {
        if (amountDisplay != null && amountDisplay.signum() > 0) {
            String ccy = currencyDisplay != null && !currencyDisplay.isBlank() ? currencyDisplay : "USD";
            return currencyRateService.toUsd(amountDisplay, ccy).movePointRight(2).setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();
        }
        if (amountUsdCents != null && amountUsdCents > 0) {
            return amountUsdCents;
        }
        throw new BusinessException(OrderErrorCode.RECHARGE_AMOUNT_REQUIRED);
    }

    @Override
    public RechargeOptions rechargeOptions(String currency) {
        String ccy = currency != null && !currency.isBlank() ? currency.toUpperCase(Locale.ROOT) : "USD";
        // EUR/USD conservan los importes estándar (10/25/50/…); el resto se convierten y se REDONDEAN a un
        // número "bonito" (2 cifras significativas) para no mostrar cantidades como 41 234 o 353 217.
        boolean standard = "USD".equals(ccy) || "EUR".equals(ccy);
        List<RechargeOptions.Preset> presets = new ArrayList<>(RECHARGE_PRESETS_USD.length);
        for (int base : RECHARGE_PRESETS_USD) {
            BigDecimal amount = standard
                    ? BigDecimal.valueOf(base)
                    : niceRound(currencyRateService.usdTo(BigDecimal.valueOf(base), ccy));
            presets.add(new RechargeOptions.Preset(amount, currencyRateService.formatDisplay(amount, ccy)));
        }
        return new RechargeOptions(ccy, currencyRateService.symbolOf(ccy), presets);
    }

    /** Redondea a 2 cifras significativas (41 234 → 41 000; 1 490 → 1 500; 306 → 310). */
    private static BigDecimal niceRound(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        double d = value.doubleValue();
        int magnitude = (int) Math.floor(Math.log10(d)); // p.ej. 41234 → 4
        BigDecimal step = BigDecimal.TEN.pow(Math.max(0, magnitude - 1)); // 2 cifras significativas
        return value.divide(step, 0, RoundingMode.HALF_UP).multiply(step);
    }

    @Override
    @Transactional
    public Payment confirmSucceeded(UUID paymentId, Map<String, Object> providerPayload) {
        return doConfirmSucceeded(paymentId, providerPayload);
    }

    /**
     * Cuerpo de la confirmación, deliberadamente sin anotar.
     *
     * <p>Aquí dentro (webhooks, captura de PayPal, confirmación de un pago mock…) se llamaba a
     * {@code this.confirmSucceeded(...)}: una invocación directa NO pasa por el proxy de Spring, así que
     * la {@code @Transactional} del método invocado nunca se aplicaba —era una promesa que nadie cumplía
     * (java:S6809)—. Con la anotación solo en el punto de entrada público, la transacción está donde de
     * verdad actúa y el resto del cobro entra por aquí. Mismo criterio en el resto de métodos {@code do…}
     * y en {@link #requireOrderPayment(UUID, UUID)} de esta clase.
     */
    private Payment doConfirmSucceeded(UUID paymentId, Map<String, Object> providerPayload) {
        // Con cerrojo: webhook y vuelta del comprador confirman el mismo pago casi a la vez. La segunda espera
        // aquí hasta el commit de la primera y entra viendo SUCCEEDED, sin repetir el asiento (PRO, 18-dic).
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        if (p.getStatus() == PaymentStatus.SUCCEEDED)
            return p;
        // Un pago devuelto no vuelve a cobrarse por una confirmación tardía: Stripe reenvía webhooks
        // horas después, y aceptarlo dejaba el pago «cobrado», abonaba otra vez una recarga y mandaba al
        // cliente el correo «pago confirmado» de un dinero ya devuelto (PRE, 19-nov-2026).
        if (p.getStatus() == PaymentStatus.REFUNDED) {
            log.warn("Confirmación ignorada: el pago {} ya está reembolsado", p.getId());
            return p;
        }

        p.setStatus(PaymentStatus.SUCCEEDED);
        Map<String, Object> merged = new HashMap<>(
                p.getProviderResponse() != null ? p.getProviderResponse() : Map.of());
        merged.put("confirmed_at", Instant.now().toString());
        merged.putAll(providerPayload);
        p.setProviderResponse(merged);
        p = paymentRepository.save(p);

        boolean isOrderPayment = ORDER_PAYMENT.equals(p.getPurpose()) && p.getOrderId() != null;
        if (isOrderPayment) {
            settleOrderPayment(p);
        } else {
            creditWalletRecharge(p);
        }
        return p;
    }

    /**
     * El cobro externo (Stripe/PayPal/USDT) ya capturó el dinero: marcamos la orden como PAID para que el
     * FulfillmentService la recoja, descontamos existencias y enviamos la factura.
     *
     * <p>El paso a PAID solo se da desde PENDING/AWAITING_PAYMENT. Así una segunda confirmación (webhook
     * duplicado o reproceso) encuentra la orden ya avanzada, no la hace retroceder y NO vuelve a descontar
     * stock ni a tocar la cesta; el audit y el email, en cambio, se emiten aunque la orden ya estuviera
     * pagada.
     */
    private void settleOrderPayment(Payment p) {
        // Con la fila del pedido bloqueada (el pago ya lo está: mismo orden que la cancelación sin cobro).
        Order order = orderRepository.findByIdForUpdate(p.getOrderId()).orElse(null);
        if (order != null
                && (order.getStatus() == OrderStatus.CANCELLED || order.getStatus() == OrderStatus.REFUNDED)) {
            refundSurplusPayment(p, order);
            return;
        }
        // El pedido ya lo pagó OTRO cobro (dos pestañas, tarjeta y saldo): este dinero sobra y vuelve por donde
        // vino. Antes se quedaba cobrado y nadie se enteraba.
        if (order != null && paidByAnotherCharge(p, order)) {
            refundSurplusPayment(p, order);
            return;
        }
        // ¿Es ESTA confirmación la que paga el pedido? Distinguirlo de "el pedido ya estaba pagado" es lo
        // que hace que un webhook repetido no vuelva a tocar la cesta.
        boolean acabaDePagarse = order != null
                && (order.getStatus() == OrderStatus.PENDING || order.getStatus() == OrderStatus.AWAITING_PAYMENT);
        if (acabaDePagarse) {
            order.setStatus(OrderStatus.PAID);
            order = orderRepository.save(order);
            stockService.deductForOrder(order);
        }
        // El dinero ya está cobrado: hay que comprar la mercancía en 1688. Se planifica aunque el pedido
        // ya estuviera pagado (webhook duplicado o reproceso) porque planPurchases es idempotente y así
        // un fallo transitorio en el primer intento se recupera solo en el siguiente.
        if (order != null && order.getStatus() == OrderStatus.PAID) {
            supplierPurchaseService.planPurchases(order);
        }
        auditLogger.log("order_payment.succeeded", p.getUserEmail(), Map.of(PAYMENTID, p.getId(), ORDERID,
                p.getOrderId(), METHOD, p.getMethod(), AMOUNT_USD_CENTS, p.getAmountUsdCents()));
        if (order != null) {
            // Factura en PDF, correo y aviso del buzón DESPUÉS del commit: dentro mantenían el cerrojo del
            // pago ~5 s y un fallo del correo podía tumbar el cobro ya hecho (PRO, 18-dic-2026).
            Order paid = order;
            afterCommitEffects.execute("correo y aviso del pago " + p.getId(),
                    () -> sendPaymentConfirmedEmail(p, paid));
        }
        // La cesta, al final y solo si el pedido acaba de quedar PAGADO. Al final porque el borrado se
        // confirma en su propia transacción: si se hiciera antes y algo posterior tumbara la del cobro,
        // la persona se quedaría sin pedido Y sin cesta. Y solo en la transición real, para que una
        // segunda confirmación no borre lo que haya vuelto a añadir después de comprar.
        if (acabaDePagarse) {
            clearPurchasedFromCart(order);
        }
    }

    private boolean paidByAnotherCharge(Payment p, Order order) {
        return order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.AWAITING_PAYMENT
                && (paymentRepository.findByOrderIdOrderByCreatedAtDesc(order.getId()).stream().anyMatch(
                        other -> other.getStatus() == PaymentStatus.SUCCEEDED && !other.getId().equals(p.getId()))
                        || orderChargeService.paidWithBalance(order.getId()));
    }

    /**
     * Un cobro que llega cuando el pedido ya está cerrado (cancelado por sustitución o caducidad, o
     * reembolsado): el comprador dejó una pestaña de pago abierta y pagó a destiempo, o el webhook llegó
     * después de que se cancelara. No hay nada que preparar —ni compra al proveedor, ni stock, ni cesta, ni
     * correo de «pago confirmado»—: el dinero se devuelve por el mismo método y el pago queda REFUNDED.
     *
     * <p>También el segundo cobro de un pedido que ya pagó otro.
     *
     * <p>Si la devolución falla (cripto no reembolsable, pasarela caída) el pago se queda SUCCEEDED, se
     * avisa al responsable y NO se propaga: tumbar aquí el webhook solo lo reintentaría tres días contra un
     * error que no se arregla solo.
     */
    private void refundSurplusPayment(Payment p, Order order) {
        try {
            doRefundOrderPayment(p, order.getId(), 0);
            auditLogger.log("order_payment.refunded_surplus", p.getUserEmail(),
                    Map.of(PAYMENTID, p.getId(), ORDERID, order.getId(), METHOD, p.getMethod(), "orderStatus",
                            order.getStatus(), AMOUNT_USD_CENTS, p.getAmountUsdCents()));
        } catch (RuntimeException e) {
            log.error("Cobro sobrante {} del pedido {} ({}): no se pudo devolver", p.getId(), order.getId(),
                    order.getStatus(), e);
            opsAlertService.paymentFailed(String.valueOf(p.getProvider()), "devolver un cobro sobrante",
                    order.getOrderNumber(), ErrorMessages.humanize(e));
        }
    }

    /**
     * Saca de la cesta las líneas del pedido recién pagado.
     *
     * <p>Un fallo limpiando NUNCA puede tumbar el cobro: el pedido ya está pagado y eso es lo que cuenta.
     * Perder un pago por no poder borrar una fila sería mucho peor que dejar restos en la cesta, así que
     * el problema se registra —con el motivo en claro, sin SQL— y el cobro sigue su curso.
     */
    private void clearPurchasedFromCart(Order order) {
        try {
            cartService.removePurchased(order);
        } catch (RuntimeException e) {
            log.warn("Pedido {} PAGADO pero no se pudo vaciar la cesta: {}", order.getId(), ErrorMessages.humanize(e),
                    e);
        }
    }

    /** Email de confirmación de pago + FACTURA al comprador. */
    private void sendPaymentConfirmedEmail(Payment p, Order order) {
        String email = p.getUserEmail() != null
                ? p.getUserEmail()
                : userRepository.findById(p.getUserId()).map(u -> u.getEmail()).orElse(null);
        String locale = userRepository.findById(p.getUserId()).map(u -> u.getLanguage()).orElse(null);
        orderEmailService.paymentConfirmed(order, email, locale, p.getMethod() != null ? p.getMethod().name() : null,
                p.getSettlementCurrency());
        leavePaymentNotice(order, locale);
    }

    /**
     * El pago confirmado también al buzón de la app. Best-effort: el pedido ya está pagado y un buzón caído no
     * puede tumbar el cobro.
     */
    private void leavePaymentNotice(Order order, String locale) {
        try {
            notificationUseCase.orderPaid(order.getUserId(), order.getId(), order.getOrderNumber(), locale);
        } catch (RuntimeException e) {
            log.warn("Pedido {} PAGADO pero no se pudo dejar el aviso en el buzón: {}", order.getId(),
                    ErrorMessages.humanize(e));
        }
    }

    /** Recarga de wallet: acreditar saldo. */
    private void creditWalletRecharge(Payment p) {
        String idempKey = "deposit-" + p.getId();
        walletUseCase.deposit(p.getUserId(), p.getAmountUsdCents(), p.getId(), idempKey,
                "Wallet recharge via " + p.getMethod());
        auditLogger.log("payment.succeeded", p.getUserEmail(),
                Map.of(PAYMENTID, p.getId(), METHOD, p.getMethod(), AMOUNT_USD_CENTS, p.getAmountUsdCents()));
    }

    @Override
    @Transactional
    public Payment markFailed(UUID paymentId, String errorMessage, Map<String, Object> providerPayload) {
        return doMarkFailed(paymentId, errorMessage, providerPayload);
    }

    private Payment doMarkFailed(UUID paymentId, String errorMessage, Map<String, Object> providerPayload) {
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        // Un pago ya cobrado (o devuelto) no pasa a FALLIDO por un evento tardío o una vuelta que perdió la
        // carrera: el dinero está cobrado y el pedido pagado.
        if (p.getStatus() == PaymentStatus.SUCCEEDED || p.getStatus() == PaymentStatus.REFUNDED) {
            log.warn("Fallo ignorado: el pago {} ya está {}", p.getId(), p.getStatus());
            return p;
        }
        p.setStatus(PaymentStatus.FAILED);
        p.setErrorMessage(errorMessage);
        Map<String, Object> merged = new HashMap<>(
                p.getProviderResponse() != null ? p.getProviderResponse() : Map.of());
        merged.putAll(providerPayload != null ? providerPayload : Map.of());
        p.setProviderResponse(merged);
        return paymentRepository.save(p);
    }

    /** El dinero aún no ha llegado: ni saldo ni pedido pagado. Lo cierra el aviso de PayPal, o una persona. */
    private Payment leavePendingPayPal(Payment p, Map<String, Object> resp) {
        p.setStatus(PaymentStatus.PROCESSING);
        Map<String, Object> merged = new HashMap<>(
                p.getProviderResponse() != null ? p.getProviderResponse() : Map.of());
        merged.putAll(resp);
        p.setProviderResponse(merged);
        opsAlertService.paymentFailed("paypal", "completar la captura", String.valueOf(p.getId()),
                "PayPal ha dejado la captura PENDIENTE. El pago no se da por cobrado hasta que la complete.");
        return paymentRepository.save(p);
    }

    @Override
    @Transactional
    public Payment capturePayPal(UUID userId, UUID paymentId) {
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        assertPaymentOwnedBy(p, userId); // IDOR: solo el dueño del pago puede capturarlo
        return doCapturePayPal(paymentId);
    }

    private Payment doCapturePayPal(UUID paymentId) {
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        if (p.getMethod() != PaymentMethod.PAYPAL)
            throw new BusinessException(OrderErrorCode.PAYPAL_PAYMENT_EXPECTED);
        if (p.getStatus() != PaymentStatus.SUCCEEDED) {
            assertOrderPayable(p); // no se captura el dinero de un pedido ya cerrado
        }
        PaymentGateway gw = resolveGateway(PaymentMethod.PAYPAL);
        if (!(gw instanceof PayPalGateway pp)) {
            throw new BusinessException(OrderErrorCode.PAYPAL_NOT_CONFIGURED);
        }
        Map<String, Object> resp = pp.capture(p.getProviderRef());
        rejectFabricatedReplyInRealEnvironment(resp);
        String status = String.valueOf(resp.getOrDefault(STATUS, ""));
        if (Boolean.TRUE.equals(resp.get("mock"))) {
            return doConfirmSucceeded(p.getId(), resp);
        }
        // La ORDEN sale COMPLETED aunque el dinero no haya llegado: quien lo dice es la CAPTURA. Un eCheck o una
        // revisión de riesgo la dejan PENDING, y darla por cobrada regalaba saldo o mercancía si se denegaba.
        String capture = PayPalGateway.extractCaptureStatus(resp);
        if ("COMPLETED".equalsIgnoreCase(status) && "COMPLETED".equalsIgnoreCase(capture)) {
            return doConfirmSucceeded(p.getId(), resp);
        }
        if ("COMPLETED".equalsIgnoreCase(status) && "PENDING".equalsIgnoreCase(capture)) {
            return leavePendingPayPal(p, resp);
        }
        return doMarkFailed(p.getId(), "PayPal capture returned " + status + "/" + capture, resp);
    }

    @Override
    @Transactional
    public Payment confirmOrderPayment(UUID userId, UUID orderId, UUID paymentId) {
        Payment p = requireOrderPayment(orderId, paymentId);
        assertPaymentOwnedBy(p, userId);
        if (p.getStatus() == PaymentStatus.SUCCEEDED) {
            return p; // idempotente
        }
        // Proveedor deshabilitado / mock-mode: el providerRef lleva el prefijo sintético.
        String ref = p.getProviderRef() != null ? p.getProviderRef() : "";
        boolean mock = ref.startsWith(CS_MOCK) || ref.startsWith(PAYPAL_MOCK) || ref.startsWith(PI_MOCK);
        if (mock) {
            // FAIL-CLOSED: marcar un pedido como pagado por vía sintética (sin pasarela real) SOLO fuera de
            // pro/pre. Evita que, si prod arranca con pagos deshabilitados, se confirmen pedidos gratis.
            assertMockAllowed();
            return doConfirmSucceeded(p.getId(), Map.of(MOCK_CONFIRM, true, ORDERID, orderId.toString()));
        }
        if (p.getMethod() == PaymentMethod.PAYPAL) {
            // El comprador ya aprobó la orden en PayPal; capturamos del lado servidor.
            return doCapturePayPal(p.getId());
        }
        if (p.getMethod() == PaymentMethod.CARD) {
            assertOrderPayable(p); // un pedido cerrado no se confirma desde la vuelta: lo reembolsa el webhook
            PaymentGateway gw = resolveGateway(PaymentMethod.CARD);
            if (!(gw instanceof StripeGateway sg)) {
                throw new BusinessException(OrderErrorCode.CARD_PAYMENTS_DISABLED);
            }
            Map<String, Object> resp = sg.retrieveCheckoutSession(p.getProviderRef());
            rejectFabricatedReplyInRealEnvironment(resp);
            String status = String.valueOf(resp.getOrDefault(STATUS, ""));
            if ("paid".equals(status) || Boolean.TRUE.equals(resp.get("mock"))) {
                return doConfirmSucceeded(p.getId(), resp);
            }
            return doMarkFailed(p.getId(), "Stripe session status: " + status, resp);
        }
        throw new BusinessException(OrderErrorCode.PAYMENT_METHOD_UNSUPPORTED, p.getMethod());
    }

    /**
     * Un pedido solo admite cobro mientras espera el pago (PENDING / AWAITING_PAYMENT). Cancelado, sustituido
     * por otro, caducado o ya pagado, no: capturar o confirmar ahí cobraba un pedido cerrado (PRO, 18-dic: el
     * mismo comprador acabó con cuatro pedidos de la misma cesta). Un pago de recarga no tiene pedido y pasa.
     */
    private void assertOrderPayable(Payment p) {
        if (p.getOrderId() == null) {
            return;
        }
        orderRepository.findById(p.getOrderId()).ifPresent(PaymentUseCaseImpl::requirePayableOrder);
    }

    /**
     * Solo se cobra un pedido que está por pagar. Es una lista de lo que SÍ vale, no de lo que no: con la
     * contraria, un pedido enviado o entregado se podía volver a «pagar» con saldo —sin descontar nada, porque
     * el cargo es único por pedido—, retrocedía a PAID y desde ahí el comprador lo cancelaba y se le devolvía.
     */
    private static void requirePayableOrder(Order order) {
        if (order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            throw new DomainException(ErrorCode.ORDER_NOT_PAYABLE)
                    .because("Order " + order.getId() + " is " + order.getStatus() + " and cannot be paid");
        }
    }

    @Override
    @Transactional
    public void lockPayments(UUID orderId) {
        paymentRepository.findByOrderIdOrderByCreatedAtDesc(orderId)
                .forEach(p -> paymentRepository.findByIdForUpdate(p.getId()));
    }

    @Override
    @Transactional
    public boolean cancelPaymentsInProgress(UUID orderId) {
        boolean charged = false;
        for (Payment listed : paymentRepository.findByOrderIdOrderByCreatedAtDesc(orderId)) {
            // Con cerrojo: si la confirmación de este pago está en marcha, esperamos a su commit y lo vemos
            // ya SUCCEEDED en vez de cancelarlo por debajo de ella.
            Payment p = paymentRepository.findByIdForUpdate(listed.getId()).orElse(null);
            if (p == null) {
                continue;
            }
            if (p.getStatus() == PaymentStatus.SUCCEEDED) {
                charged = true;
            } else if (PAYMENTS_IN_PROGRESS.contains(p.getStatus()) && p.getMethod() != PaymentMethod.USDT) {
                voidPayment(p);
            }
        }
        return charged;
    }

    private void voidPayment(Payment p) {
        p.setStatus(PaymentStatus.CANCELLED);
        Map<String, Object> merged = new HashMap<>(
                p.getProviderResponse() != null ? p.getProviderResponse() : Map.of());
        merged.put("cancelled_at", Instant.now().toString());
        p.setProviderResponse(merged);
        paymentRepository.save(p);
        PaymentMethod method = p.getMethod();
        String ref = p.getProviderRef();
        // La pasarela, DESPUÉS del commit: es red ajena, no debe sostener el cerrojo del pago ni tumbar el
        // checkout que sustituye al pedido. Si falla, el pago ya está CANCELLED aquí y un cobro tardío lo
        // reembolsa settleOrderPayment.
        afterCommitEffects.execute("anular el cobro " + p.getId() + " en la pasarela",
                () -> voidAtGateway(method, ref));
    }

    private void voidAtGateway(PaymentMethod method, String ref) {
        boolean simulado = ref == null || ref.isBlank() || ref.startsWith(CS_MOCK) || ref.startsWith(PI_MOCK)
                || ref.startsWith(PAYPAL_MOCK);
        if (simulado || method != PaymentMethod.CARD) {
            return; // PayPal no tiene anulación de una orden sin aprobar: sin capturar no se cobra nada
        }
        try {
            if (ref.startsWith("cs_")) {
                PaymentGateway gw = resolveGateway(PaymentMethod.CARD);
                if (gw instanceof StripeGateway sg) {
                    Object status = sg.expireCheckoutSession(ref).get(STATUS);
                    log.info("Stripe: sesión {} de un pedido cerrado, estado {}", ref, status);
                }
            } else if (ref.startsWith("pi_")) {
                stripeService.cancelPaymentIntent(ref);
            }
        } catch (StripeException | RuntimeException e) {
            log.warn("No se pudo anular en Stripe el cobro {} de un pedido cerrado: {}", ref, e.getMessage());
        }
    }

    @Override
    @Transactional
    public Payment refundOrderPayment(UUID orderId, UUID paymentId, long amountCents) {
        return doRefundOrderPayment(requireOrderPayment(orderId, paymentId), orderId, amountCents);
    }

    private Payment doRefundOrderPayment(Payment p, UUID orderId, long amountCents) {
        if (p.getStatus() != PaymentStatus.SUCCEEDED) {
            throw new BusinessException(OrderErrorCode.PAYMENT_NOT_REFUNDABLE, p.getStatus());
        }
        Map<String, Object> pr = p.getProviderResponse() != null ? p.getProviderResponse() : Map.of();
        Map<String, Object> result;

        if (p.getMethod() == PaymentMethod.PAYPAL) {
            result = refundWithPayPal(p, pr, amountCents);
        } else if (p.getMethod() == PaymentMethod.CARD) {
            result = refundWithStripe(p, pr, amountCents);
        } else {
            throw new BusinessException(OrderErrorCode.PAYMENT_METHOD_UNSUPPORTED, p.getMethod());
        }

        p.setStatus(PaymentStatus.REFUNDED);
        // Se RELEE la respuesta del proveedor en vez de reusar `pr`: al resolver el PaymentIntent contra
        // Stripe puede haberse completado con el identificador que faltaba, y ese dato debe persistirse.
        Map<String, Object> merged = new HashMap<>(
                p.getProviderResponse() != null ? p.getProviderResponse() : Map.of());
        merged.put("refund", result);
        merged.put("refunded_at", Instant.now().toString());
        p.setProviderResponse(merged);
        p = paymentRepository.save(p);
        auditLogger.log("order_payment.refunded", p.getUserEmail(),
                Map.of(PAYMENTID, p.getId(), ORDERID, orderId, METHOD, p.getMethod(), AMOUNTCENTS, amountCents));
        return p;
    }

    /**
     * Devolución por PayPal. Se reembolsa sobre la CAPTURA, no sobre la orden: si la respuesta guardada no
     * trae el id de captura (pagos simulados) se cae al providerRef. Un estado que no sea COMPLETED ni
     * PENDING aborta con excepción para que el pago NO se marque como devuelto sin que PayPal lo confirme.
     */
    private Map<String, Object> refundWithPayPal(Payment p, Map<String, Object> providerResponse, long amountCents) {
        PaymentGateway gw = resolveGateway(PaymentMethod.PAYPAL);
        if (!(gw instanceof PayPalGateway pp)) {
            throw new BusinessException(OrderErrorCode.PAYPAL_NOT_CONFIGURED);
        }
        String captureId = PayPalGateway.extractCaptureId(providerResponse);
        if (captureId == null) {
            captureId = p.getProviderRef(); // fallback (mock)
        }
        Map<String, Object> result = pp.refund(captureId, amountCents);
        rejectFabricatedReplyInRealEnvironment(result);
        String status = String.valueOf(result.getOrDefault(STATUS, ""));
        boolean ok = "COMPLETED".equalsIgnoreCase(status) || "PENDING".equalsIgnoreCase(status)
                || Boolean.TRUE.equals(result.get("mock"));
        if (!ok) {
            throw new BusinessException(OrderErrorCode.PAYPAL_REFUND_FAILED, status);
        }
        return result;
    }

    /**
     * Devolución por Stripe: se reembolsa el PaymentIntent que resuelve
     * {@link #resolveStripePaymentIntent(Payment, Map, StripeGateway)}. Igual que en PayPal, un estado
     * distinto de succeeded/pending aborta para no dar por devuelto un dinero que Stripe no ha devuelto.
     */
    private Map<String, Object> refundWithStripe(Payment p, Map<String, Object> providerResponse, long amountCents) {
        PaymentGateway gw = resolveGateway(PaymentMethod.CARD);
        if (!(gw instanceof StripeGateway sg)) {
            throw new BusinessException(OrderErrorCode.CARD_PAYMENTS_DISABLED);
        }
        String paymentIntentId = resolveStripePaymentIntent(p, providerResponse, sg);
        Map<String, Object> result = sg.refund(paymentIntentId, amountCents);
        rejectFabricatedReplyInRealEnvironment(result);
        String status = String.valueOf(result.getOrDefault(STATUS, ""));
        boolean ok = "succeeded".equalsIgnoreCase(status) || "pending".equalsIgnoreCase(status)
                || Boolean.TRUE.equals(result.get("mock"));
        if (!ok && String.valueOf(result.get(ERROR)).contains(STRIPE_ALREADY_REFUNDED)) {
            // El cargo ya está devuelto ENTERO en Stripe: es justo el resultado que se pedía. Pasa cuando una
            // cancelación anterior falló después de devolver el dinero y la transacción deshizo lo nuestro;
            // sin esto cada reintento daba 422 y el pedido quedaba «pagado» con el dinero ya en la tarjeta.
            log.warn("Stripe: el cobro {} ya estaba devuelto; se da el pago por reembolsado", p.getId());
            return result;
        }
        if (!ok) {
            // El motivo que da Stripe («No such payment_intent», «charge_already_refunded»…) viaja en la
            // excepción: antes solo se escribía en el log del servidor y quien cancelaba veía un 422 mudo,
            // imposible de diagnosticar sin acceso a la infraestructura.
            Object reason = result.get(ERROR);
            throw new BusinessException(ErrorCode.REFUND_NOT_POSSIBLE)
                    .withDetail(reason != null ? List.of(String.valueOf(reason)) : null)
                    .because("Stripe refund failed: " + status + (reason != null ? " — " + reason : ""));
        }
        return result;
    }

    /**
     * Identificador con el que Stripe puede devolver el dinero. SIEMPRE tiene que ser un PaymentIntent:
     * el {@code cs_…} de una sesión de Checkout no es reembolsable.
     *
     * <p>El cobro con tarjeta va por Checkout hospedado y Stripe <b>no</b> crea el PaymentIntent al crear
     * la sesión, así que al iniciar el pago no hay nada que guardar. El {@code pi_…} solo se conocía al
     * confirmar desde la vuelta del navegador; si ganaba la carrera el webhook {@code payment_intent
     * .succeeded} —que llega en el mismo segundo del cobro— la confirmación posterior se saltaba por
     * idempotencia y el identificador no llegaba a guardarse nunca. Al reembolsar se le mandaba a Stripe
     * la cadena {@code "null"} (o el {@code cs_…} de respaldo) y respondía {@code resource_missing}.
     *
     * <p>Por eso se busca en todas las claves donde puede haber quedado, y como último recurso se le
     * pregunta a Stripe por la sesión. Lo recuperado se guarda en el pago, de forma que los cobros
     * antiguos se curan solos la primera vez que se reembolsan.
     */
    private String resolveStripePaymentIntent(Payment p, Map<String, Object> providerResponse, StripeGateway sg) {
        String ref = p.getProviderRef() != null ? p.getProviderRef() : "";
        if (ref.startsWith(CS_MOCK) || ref.startsWith(PI_MOCK)) {
            return ref; // mock-mode: la pasarela responde con un éxito sintético, no llega a llamar a Stripe
        }
        String stored = firstPaymentIntent(providerResponse.get(PAYMENT_INTENT),
                providerResponse.get("stripe_payment_intent"), providerResponse.get("id"), ref);
        if (stored != null) {
            return stored;
        }
        String sessionId = firstCheckoutSession(ref, providerResponse.get("id"));
        if (sessionId == null) {
            throw new BusinessException(ErrorCode.REFUND_NOT_POSSIBLE)
                    .because("No hay ningún PaymentIntent asociado a este cobro: no se puede reembolsar en Stripe.");
        }
        Map<String, Object> session = sg.retrieveCheckoutSession(sessionId);
        String recovered = asPaymentIntent(session.get(PAYMENT_INTENT));
        if (recovered == null) {
            throw new BusinessException(ErrorCode.REFUND_NOT_POSSIBLE)
                    .because("Stripe no devuelve el PaymentIntent de la sesión " + sessionId + ": "
                            + session.getOrDefault(ERROR, session.getOrDefault(STATUS, "sin detalle")));
        }
        Map<String, Object> healed = new HashMap<>(providerResponse);
        healed.put(PAYMENT_INTENT, recovered);
        p.setProviderResponse(healed);
        return recovered;
    }

    /** Primer valor de los candidatos que sea un PaymentIntent de Stripe, o {@code null} si no hay ninguno. */
    private static String firstPaymentIntent(Object... candidates) {
        for (Object candidate : candidates) {
            String intent = asPaymentIntent(candidate);
            if (intent != null) {
                return intent;
            }
        }
        return null;
    }

    /** Primer valor de los candidatos que sea una sesión de Checkout, o {@code null} si no hay ninguna. */
    private static String firstCheckoutSession(Object... candidates) {
        for (Object candidate : candidates) {
            if (candidate instanceof String value && value.startsWith("cs_")) {
                return value;
            }
        }
        return null;
    }

    private static String asPaymentIntent(Object value) {
        return value instanceof String text && text.startsWith("pi_") ? text : null;
    }

    @Override
    @Transactional
    public Payment confirmMockRecharge(UUID userId, UUID paymentId) {
        assertMockAllowed();
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        // Propietario: no permitir confirmar el pago de otro usuario (no filtramos pagos ajenos → 404).
        if (p.getUserId() == null || !p.getUserId().equals(userId)) {
            throw new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND);
        }
        // SEGURIDAD: esta vía "mock" acredita el saldo SIN pasar por la pasarela real. Debe aceptar EXCLUSIVAMENTE
        // pagos sintéticos de mock-mode (providerRef con prefijo *_mock_). Un checkout REAL de Stripe/PayPal
        // (cs_test_/cs_live_/pi_...) que aún no se ha cobrado NUNCA se acredita aquí; de lo contrario cualquier
        // usuario iniciaría una recarga y la "confirmaría" gratis (dinero libre en producción). El pago real se
        // confirma solo con confirmRecharge, que verifica el estado en la pasarela.
        String ref = p.getProviderRef() != null ? p.getProviderRef() : "";
        boolean mock = ref.startsWith(CS_MOCK) || ref.startsWith(PAYPAL_MOCK) || ref.startsWith(PI_MOCK);
        if (!mock) {
            throw new BusinessException(ErrorCode.PAYMENT_REQUIRES_REAL_CONFIRMATION);
        }
        return doConfirmSucceeded(p.getId(), Map.of(MOCK_CONFIRM, true));
    }

    @Override
    @Transactional
    public Payment confirmRecharge(UUID userId, UUID paymentId) {
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        if (p.getUserId() == null || !p.getUserId().equals(userId)) {
            throw new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND); // no filtramos pagos ajenos
        }
        if (p.getStatus() == PaymentStatus.SUCCEEDED) {
            return p; // idempotente: el wallet ya se acreditó
        }
        // Proveedor deshabilitado / mock-mode: el providerRef lleva un prefijo sintético.
        String ref = p.getProviderRef() != null ? p.getProviderRef() : "";
        boolean mock = ref.startsWith(CS_MOCK) || ref.startsWith(PAYPAL_MOCK) || ref.startsWith(PI_MOCK);
        if (mock) {
            // FAIL-CLOSED: acreditar un pago sintético (sin pasarela real) SOLO se permite fuera de pro/pre.
            // Si prod arranca con las pasarelas deshabilitadas, initiate() genera refs mock; sin este guard
            // cualquiera "confirmaría" una recarga y tendría saldo gratis. En pro/pre esto lanza excepción.
            assertMockAllowed();
            return doConfirmSucceeded(p.getId(), Map.of(MOCK_CONFIRM, true));
        }
        if (p.getMethod() == PaymentMethod.PAYPAL) {
            return doCapturePayPal(p.getId()); // el usuario ya aprobó en PayPal; capturamos del lado servidor
        }
        if (p.getMethod() == PaymentMethod.CARD) {
            PaymentGateway gw = resolveGateway(PaymentMethod.CARD);
            if (!(gw instanceof StripeGateway sg)) {
                throw new BusinessException(OrderErrorCode.CARD_PAYMENTS_DISABLED);
            }
            Map<String, Object> resp = sg.retrieveCheckoutSession(p.getProviderRef());
            rejectFabricatedReplyInRealEnvironment(resp);
            String status = String.valueOf(resp.getOrDefault(STATUS, ""));
            if ("paid".equals(status) || Boolean.TRUE.equals(resp.get("mock"))) {
                return doConfirmSucceeded(p.getId(), resp); // acredita el wallet (branch no-order)
            }
            throw new BusinessException(OrderErrorCode.PAYMENT_NOT_COMPLETED, status);
        }
        throw new BusinessException(OrderErrorCode.PAYMENT_METHOD_UNSUPPORTED, p.getMethod());
    }

    @Override
    @Transactional(readOnly = true)
    public Payment find(UUID id) {
        return paymentRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Payment> listForUser(UUID userId) {
        return paymentRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    private PaymentGateway resolveGateway(PaymentMethod method) {
        return gateways.stream().filter(g -> g.supports(method)).findFirst()
                .orElseThrow(() -> new BusinessException(OrderErrorCode.PAYMENT_METHOD_UNSUPPORTED, method));
    }

    /**
     * Arranca el pago en la pasarela y, si falla, avisa al responsable antes de propagar el error.
     *
     * <p>Un fallo aquí no lo puede resolver el cliente: significa que ese método de pago no está
     * cobrando. Sin aviso, solo se detecta cuando alguien reclama o mirando los logs, y mientras tanto
     * se pierden ventas. El error se relanza tal cual para que el flujo de pago siga comportándose igual.
     */
    private PaymentGateway.InitiateResult initiateOrAlert(PaymentGateway gw, UUID paymentId, String operation) {
        try {
            return gw.initiate(managedEntity(paymentId));
        } catch (RuntimeException e) {
            opsAlertService.paymentFailed(gw.providerName(), operation, paymentId.toString(),
                    e.getMessage() != null ? e.getMessage() : e.toString());
            throw e;
        }
    }

    /** Fetches the managed entity for the gateway call (gateways read the persisted id + user). */
    private PaymentEntity managedEntity(UUID paymentId) {
        return paymentJpaRepositoryAdapter.findById(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
    }

    /* ============================================================
     *  Partner / customer order payment (CARD / PAYPAL / USDT / WALLET)
     * ============================================================ */

    @Override
    @Transactional
    public Payment initiateOrderPayment(UUID orderId, UUID userId, PaymentMethod method, String idempotencyKey) {
        return doInitiateOrderPayment(orderId, userId, method, idempotencyKey);
    }

    private Payment doInitiateOrderPayment(UUID orderId, UUID userId, PaymentMethod method, String idempotencyKey) {
        if (method == null)
            throw new BusinessException(OrderErrorCode.PAYMENT_METHOD_REQUIRED);
        assertPayPalAvailable(method);

        Optional<Payment> existing = existingByIdempotencyKey(idempotencyKey, userId);
        if (existing.isPresent())
            return existing.get();

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        assertOrderOwnedBy(order, userId);
        requirePayableOrder(order);

        long amountUsdCents = order.getTotalCents();
        if (amountUsdCents < 100)
            throw new BusinessException(OrderErrorCode.ORDER_TOTAL_TOO_LOW, "1 USD");

        UUID payerUserId = order.getUserId() != null ? order.getUserId() : userId;
        if (payerUserId == null)
            throw new BusinessException(OrderErrorCode.PAYER_NOT_RESOLVED);
        if (userRepository.findById(payerUserId).isEmpty())
            throw new NotFoundException(IdentityErrorCode.USER_NOT_FOUND);
        Wallet wallet = walletUseCase.getOrCreate(payerUserId);

        // Moneda de cobro: con Stripe (CARD) se cobra en EUR si el usuario navega en EUR; en cualquier
        // otra moneda se cobra el equivalente en USD. El resto de métodos liquidan en USD (o USDT).
        // El monto se calcula SUMANDO el precio por línea convertido a la moneda de cobro (2 decimales
        // hacia arriba por línea, igual que el carrito y el catálogo) — NO convirtiendo el total una vez,
        // para que lo cobrado coincida EXACTAMENTE con lo que el cliente vio en el carrito.
        String displayCcy = CurrencyHolder.get();
        boolean stripeEur = method == PaymentMethod.CARD && "EUR".equalsIgnoreCase(displayCcy);
        String settlementCcy = settlementCurrencyFor(method, stripeEur);
        BigDecimal settlementAmount = perLineSettlementAmount(order, settlementCcy);

        Payment p = Payment.builder().userId(payerUserId).walletId(wallet.getId()).method(method)
                .status(PaymentStatus.PENDING).amountUsdCents(amountUsdCents)
                // amountDisplay va emparejado con currencyDisplay: dejar aquí el importe en USD mientras
                // la divisa dice EUR hacía que el pago declarase 10,87 € cuando a la pasarela iban 9,54 €.
                // Lo cobrado siempre fue correcto; el dato publicado contradecía a la pasarela.
                .amountDisplay(perLineSettlementAmount(order, displayCcy)).currencyDisplay(displayCcy)
                .settlementCurrency(settlementCcy).settlementAmount(settlementAmount).idempotencyKey(idempotencyKey)
                .clientTarget(PaymentClientHolder.get()).orderId(orderId).purpose(ORDER_PAYMENT).build();
        p = paymentRepository.save(p);

        PaymentGateway gw = resolveGateway(method);
        PaymentGateway.InitiateResult result = initiateOrAlert(gw, p.getId(), "cobro del pedido");

        p.setProvider(gw.providerName());
        p.setProviderRef(result.providerRef());
        Map<String, Object> meta = result.raw() != null ? new HashMap<>(result.raw()) : new HashMap<>();
        putRedirectMetadata(meta, result);
        // El vencimiento se fija en el pago ANTES de copiarlo a la metadata: el front y el registro deben
        // publicar exactamente el mismo instante, no dos "ahora + 30 min" calculados por separado.
        applyCryptoDetails(p, result);
        putCryptoMetadata(meta, result, p.getCryptoExpiresAt());
        p.setProviderResponse(meta);
        p.setStatus(PaymentStatus.REQUIRES_ACTION);
        p = paymentRepository.save(p);

        auditLogger.log("order_payment.initiate", p.getUserEmail(),
                Map.of(ORDERID, orderId, PAYMENTID, p.getId(), METHOD, method, AMOUNTCENTS, amountUsdCents));
        return p;
    }

    /**
     * Monto a cobrar en {@code ccy} = SUMA del precio por línea convertido a esa moneda (2 decimales hacia
     * arriba por línea, igual que el carrito y el catálogo) + el envío convertido. Así lo cobrado coincide
     * con el total que el cliente ve en el carrito (que también suma línea a línea), evitando el desfase de
     * céntimos de convertir el total una sola vez.
     */
    private BigDecimal perLineSettlementAmount(Order order, String ccy) {
        // USDT cobra el total canónico en dólares tal cual, sin conversión.
        if ("USDT".equalsIgnoreCase(ccy)) {
            return BigDecimal.valueOf(order.getTotalCents()).movePointLeft(2);
        }
        // La cuenta la hace OrderAmounts, que es donde vive para todos: el resumen del checkout, la ficha
        // del cliente, el panel y este cobro. Cuando cada uno la hacía por su cuenta se desviaron, y aquí
        // faltaba restar el descuento de referido: al cliente se le cobraba el descuento que se le acababa
        // de enseñar en pantalla.
        return orderAmounts.totalOf(order, ccy);
    }

    @Override
    @Transactional(noRollbackFor = StripeException.class)
    public SavedCardPayResult payOrderWithSavedCard(UUID userId, UUID orderId, String paymentMethodId,
            String idempotencyKey) throws StripeException {
        if (!stripeService.isEnabled()) {
            throw new BusinessException(OrderErrorCode.CARD_PAYMENTS_DISABLED);
        }
        // Con la fila del pedido bloqueada, y ANTES de buscar la clave: Stripe cobra en el acto, así que dos
        // peticiones a la vez (doble clic, reintento del móvil) cobraban dos veces. La segunda espera aquí y
        // encuentra el pago de la primera o el pedido ya PAGADO.
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        assertOrderOwnedBy(order, userId);
        Optional<Payment> existing = existingByIdempotencyKey(idempotencyKey, userId);
        if (existing.isPresent()) {
            Payment p0 = existing.get();
            return new SavedCardPayResult(p0.getStatus() == PaymentStatus.SUCCEEDED ? "succeeded" : "pending", null,
                    p0.getId());
        }
        if (order.getStatus() == OrderStatus.PAID) {
            return new SavedCardPayResult("succeeded", null, null);
        }
        requirePayableOrder(order);
        long amountUsdCents = order.getTotalCents();
        if (amountUsdCents < 100) {
            throw new BusinessException(OrderErrorCode.ORDER_TOTAL_TOO_LOW, "1 USD");
        }
        UUID payerUserId = order.getUserId() != null ? order.getUserId() : userId;
        UserEntity user = userRepository.findById(payerUserId)
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
        String customerId = user.getStripeCustomerId();
        if (customerId == null || customerId.isBlank()) {
            throw new BusinessException(OrderErrorCode.SAVED_CARD_REQUIRED);
        }
        // IDOR: la tarjeta debe pertenecer al Customer de Stripe del usuario.
        boolean owned = stripeService.listCards(customerId).stream().anyMatch(pm -> pm.getId().equals(paymentMethodId));
        if (!owned) {
            throw new NotFoundException(OrderErrorCode.CARD_NOT_FOUND);
        }
        Wallet wallet = walletUseCase.getOrCreate(payerUserId);
        String displayCcy = CurrencyHolder.get();
        boolean stripeEur = "EUR".equalsIgnoreCase(displayCcy);
        String settlementCcy = settlementCurrencyFor(PaymentMethod.CARD, stripeEur);
        BigDecimal settlementAmount = perLineSettlementAmount(order, settlementCcy);
        long minor = settlementAmount.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();

        Payment p = Payment.builder().userId(payerUserId).walletId(wallet.getId()).method(PaymentMethod.CARD)
                .status(PaymentStatus.PENDING).amountUsdCents(amountUsdCents)
                .amountDisplay(perLineSettlementAmount(order, displayCcy)).currencyDisplay(displayCcy)
                .settlementCurrency(settlementCcy).settlementAmount(settlementAmount).idempotencyKey(idempotencyKey)
                .orderId(orderId).purpose(ORDER_PAYMENT).provider("stripe").build();
        p = paymentRepository.save(p);

        StripeService.OffSessionResult r = stripeService.chargeSavedCardOffSession(customerId, paymentMethodId, minor,
                settlementCcy, orderId.toString(), p.getId().toString());
        p.setProviderRef(r.id());
        paymentRepository.save(p);

        if ("succeeded".equals(r.status())) {
            // Éxito inmediato (sin 3DS): reutiliza la liquidación estándar → marca el pedido PAGADO.
            doConfirmSucceeded(p.getId(), Map.of("stripe_payment_intent", r.id(), "off_session", true));
            return new SavedCardPayResult("succeeded", null, p.getId());
        }
        // La tarjeta exige autenticación (3DS): el navegador la completa con el client_secret y luego confirma.
        return new SavedCardPayResult("requires_action", r.clientSecret(), p.getId());
    }

    @Override
    @Transactional(noRollbackFor = StripeException.class)
    public Payment confirmSavedCardPayment(UUID userId, UUID orderId, UUID paymentId) throws StripeException {
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        if (p.getUserId() == null || !p.getUserId().equals(userId) || !orderId.equals(p.getOrderId())) {
            throw new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND); // no filtramos pagos ajenos
        }
        if (p.getStatus() == PaymentStatus.SUCCEEDED) {
            return p;
        }
        String status = stripeService.paymentIntentStatus(p.getProviderRef());
        if ("succeeded".equals(status)) {
            return doConfirmSucceeded(p.getId(),
                    Map.of("stripe_payment_intent", p.getProviderRef(), "confirmed_3ds", true));
        }
        throw new BusinessException(OrderErrorCode.PAYMENT_NOT_COMPLETED, status);
    }

    @Override
    @Transactional
    public Payment chargeWalletForOrder(UUID orderId, UUID userId, String idempotencyKey) {
        return doChargeWalletForOrder(orderId, userId, idempotencyKey);
    }

    private Payment doChargeWalletForOrder(UUID orderId, UUID userId, String idempotencyKey) {
        // El dueño, antes de tocar ningún cobro suyo; se repite abajo con la fila ya bloqueada.
        orderRepository.findById(orderId).ifPresent(o -> assertOrderOwnedBy(o, userId));
        // Las sesiones de tarjeta o PayPal que quedaran abiertas se anulan: pagarlas después sería cobrar dos
        // veces. Va antes del pedido por el orden de cerrojos (pago y luego pedido) y, si el cobro con saldo no
        // sale, el rollback las deja como estaban.
        if (cancelPaymentsInProgress(orderId)) {
            throw new DomainException(ErrorCode.ORDER_NOT_PAYABLE)
                    .because("Order " + orderId + " already has a settled payment");
        }
        // Con la fila del pedido bloqueada: una cancelación sin cobro simultánea (sustitución o caducidad)
        // espera a este cobro y lo ve, o este cobro espera a ella y ve el pedido CANCELLED.
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        assertOrderOwnedBy(order, userId);
        requirePayableOrder(order);
        UUID payerUserId = order.getUserId() != null ? order.getUserId() : userId;
        if (payerUserId == null)
            throw new BusinessException(OrderErrorCode.PAYER_NOT_RESOLVED);

        long amountUsdCents = order.getTotalCents();
        if (userRepository.findById(payerUserId).isEmpty())
            throw new NotFoundException(IdentityErrorCode.USER_NOT_FOUND);
        Wallet wallet = walletUseCase.getOrCreate(payerUserId);

        // El WalletUseCase.charge ya valida saldo y maneja idempotencia. La clave del cargo va ACOTADA AL
        // PEDIDO ("order-charge-<orderId>"), no la del cliente: así dos peticiones concurrentes al MISMO
        // pedido con claves idem distintas deduplican en el wallet y solo se debita UNA vez (el guard PAID
        // solo cubre el caso secuencial).
        String walletKey = WalletUseCase.orderChargeKey(orderId);
        walletUseCase.charge(payerUserId, amountUsdCents, orderId, walletKey, "Order " + order.getOrderNumber());

        // Registramos el payment en SUCCEEDED para auditoría uniforme.
        Payment p = Payment.builder().userId(payerUserId).walletId(wallet.getId()).method(PaymentMethod.CARD) // sentinel: wallet no es un PaymentMethod del enum
                .status(PaymentStatus.SUCCEEDED).amountUsdCents(amountUsdCents)
                .amountDisplay(BigDecimal.valueOf(amountUsdCents).movePointLeft(2)).currencyDisplay("USD")
                .settlementCurrency("USD").provider("wallet").idempotencyKey(idempotencyKey).orderId(orderId)
                .purpose(ORDER_PAYMENT)
                .providerResponse(Map.of("walletId", wallet.getId().toString(), "settled", "atomic")).build();
        p = paymentRepository.save(p);

        // La orden pasa a PAID — el FulfillmentService la recogerá.
        order.setStatus(OrderStatus.PAID);
        order = orderRepository.save(order);
        supplierPurchaseService.planPurchases(order);

        auditLogger.log("order_payment.wallet", p.getUserEmail(),
                Map.of(ORDERID, orderId, PAYMENTID, p.getId(), AMOUNTCENTS, amountUsdCents));
        // Email de confirmación de pago + FACTURA (pago con saldo del wallet).
        String email = userRepository.findById(payerUserId).map(u -> u.getEmail()).orElse(null);
        String locale = userRepository.findById(payerUserId).map(u -> u.getLanguage()).orElse(null);
        orderEmailService.paymentConfirmed(order, email, locale, "WALLET");
        leavePaymentNotice(order, locale);
        // Con saldo el cobro es inmediato: el pedido ya está PAGADO y lo comprado sale de la cesta. Va al
        // final por lo mismo que en el cobro externo, y el guard de arriba (un pedido PAID no se vuelve a
        // cobrar) hace que este punto solo se alcance una vez por pedido.
        clearPurchasedFromCart(order);
        return p;
    }

    @Override
    @Transactional
    public Payment initiateOrderPaymentView(UUID orderId, UUID userId, PaymentMethod method, boolean wallet,
            String idempotencyKey) {
        return doInitiateOrderPaymentView(orderId, userId, method, wallet, idempotencyKey);
    }

    private Payment doInitiateOrderPaymentView(UUID orderId, UUID userId, PaymentMethod method, boolean wallet,
            String idempotencyKey) {
        return wallet
                ? doChargeWalletForOrder(orderId, userId, idempotencyKey)
                : doInitiateOrderPayment(orderId, userId, method, idempotencyKey);
    }

    @Override
    @Transactional
    public Payment initiatePartnerOrderPayment(Jwt jwt, UUID orderId, boolean wallet, PaymentMethod method,
            String idempotencyKey) {
        // Cross-tenant: el pedido DEBE pertenecer a este partner. assertOrderOwnedBy tolera userId==null (los
        // pedidos de partner no tienen userId), así que sin esta comprobación un partner podía pagar/forzar a
        // PAID el pedido de OTRO partner conociendo su UUID.
        assertOrderOwnedByPartner(jwt, orderId);
        UUID userId = resolvePartnerUserId(jwt);
        return doInitiateOrderPaymentView(orderId, userId, method, wallet, idempotencyKey);
    }

    /**
     * Resolve the partner userId from the JWT. In the demo a deterministic UUID is derived
     * from the subject; in production this would look up partner_app by client_id and return
     * the owner.
     */
    private UUID resolvePartnerUserId(Jwt jwt) {
        return UUID.nameUUIDFromBytes(("partner:" + jwt.getSubject()).getBytes());
    }

    @Override
    @Transactional
    public Payment initiateMeOrderPayment(UUID userId, UUID orderId, boolean wallet, PaymentMethod method,
            String idempotencyKey) {
        return doInitiateOrderPaymentView(orderId, userId, method, wallet, idempotencyKey);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Payment> listOrderPayments(UUID orderId) {
        return paymentRepository.findByOrderIdOrderByCreatedAtDesc(orderId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Payment> listOrderPaymentsForPartner(Jwt jwt, UUID orderId) {
        assertOrderOwnedByPartner(jwt, orderId);
        return listOrderPayments(orderId);
    }

    @Override
    @Transactional(readOnly = true)
    public Payment getOrderPayment(UUID orderId, UUID paymentId) {
        return requireOrderPayment(orderId, paymentId);
    }

    @Override
    @Transactional(readOnly = true)
    public Payment getOrderPaymentForPartner(Jwt jwt, UUID orderId, UUID paymentId) {
        assertOrderOwnedByPartner(jwt, orderId);
        return requireOrderPayment(orderId, paymentId);
    }

    /**
     * IDOR entre partners: un partner solo puede leer los pagos de SUS pedidos. El pedido debe pertenecer al
     * partner del JWT (partnerAppId == id derivado del subject); si es de otro partner o del escaparate
     * (partnerAppId null), 404 — sin filtrar su existencia.
     */
    private void assertOrderOwnedByPartner(Jwt jwt, UUID orderId) {
        UUID partnerId = resolvePartnerUserId(jwt);
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        if (order.getPartnerAppId() == null || !order.getPartnerAppId().equals(partnerId)) {
            throw new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND);
        }
    }

    /**
     * IDOR: la orden debe pertenecer al usuario que paga/confirma. Si es de otro, 404 (no filtramos la
     * existencia de pedidos ajenos ni permitimos cargar el wallet del dueño desde otra cuenta). Se tolera
     * {@code order.userId == null}: son los pedidos de socio, que ya han pasado por
     * {@link #assertOrderOwnedByPartner}, y quien paga lo hace siempre con su propio dinero.
     */
    private void assertOrderOwnedBy(Order order, UUID userId) {
        if (order.getUserId() != null && userId != null && !order.getUserId().equals(userId)) {
            throw new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND);
        }
    }

    /** IDOR: el pago debe ser del usuario autenticado (mismo criterio que {@code confirmMockRecharge}). */
    private void assertPaymentOwnedBy(Payment p, UUID userId) {
        if (p.getUserId() == null || userId == null || !p.getUserId().equals(userId)) {
            throw new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND);
        }
    }

    /** ¿Estamos en un entorno productivo (pro/pre)? Ahí los pagos simulados están PROHIBIDOS. */
    private boolean isProdLikeProfile() {
        return ProdLikeProfile.isActive(activeProfiles);
    }

    /**
     * En pro/pre, PayPal sin credenciales solo sabría devolver una aprobación simulada que luego se
     * rechaza («pagos simulados no permitidos»). Se corta AQUÍ, antes de crear el pago, con un error
     * claro. No toca tarjeta, saldo ni USDT.
     */
    private void assertPayPalAvailable(PaymentMethod method) {
        if (method == PaymentMethod.PAYPAL && isProdLikeProfile() && !resolveGateway(method).isAvailable()) {
            throw new BusinessException(ErrorCode.PAYPAL_NOT_AVAILABLE);
        }
    }

    /**
     * Fail-closed: si la app corre en pro/pre, NUNCA se acepta una confirmación "mock" (que acredita el
     * wallet o marca el pedido pagado sin pasar por la pasarela real). Cierra el agujero de arrancar en
     * producción con la pasarela deshabilitada y obtener dinero/pedidos gratis.
     */
    private void assertMockAllowed() {
        if (isProdLikeProfile()) {
            throw new BusinessException(ErrorCode.MOCK_PAYMENT_DISABLED);
        }
    }

    /**
     * Fail-closed ante una respuesta FABRICADA por la pasarela.
     *
     * <p>Cuando Stripe o PayPal están inactivos no llaman a nadie: devuelven ellos mismos el éxito
     * ({@code {status: succeeded|paid|COMPLETED, mock: true}}). Y como esa respuesta trae estado de
     * éxito, la acepta la primera condición de cada sitio sin llegar a mirar la marca {@code mock}.
     *
     * <p>Eso importa porque {@code enabled} y la credencial son variables INDEPENDIENTES y el validador de
     * arranque no cubre las pasarelas: producción puede levantar con la pasarela «activa» y sin clave. A
     * partir de ahí un pedido se daba por cobrado sin cobro —y se despachaba—, y una cancelación marcaba
     * el pago devuelto, cancelaba el pedido y mandaba el correo de «reembolso procesado» sin que se
     * moviera un euro, dejando además bloqueado el reintento correcto (devolver exige que el pago siga
     * en SUCCEEDED).
     *
     * <p>El guarda hermano {@link #assertMockAllowed()} solo cubre el pago INICIADO con la pasarela
     * apagada, que se reconoce por el prefijo sintético del {@code providerRef}. Este cubre el otro
     * caso: referencia real, pasarela que se apaga DESPUÉS.
     */
    private void rejectFabricatedReplyInRealEnvironment(Map<String, Object> providerReply) {
        if (providerReply != null && Boolean.TRUE.equals(providerReply.get("mock"))) {
            assertMockAllowed();
        }
    }

    /** Pago de esa orden o 404. Sin anotar: lo usan confirmar y devolver, que ya abren su transacción. */
    private Payment requireOrderPayment(UUID orderId, UUID paymentId) {
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        if (!orderId.equals(p.getOrderId())) {
            throw new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND);
        }
        return p;
    }

    @Override
    @Transactional
    public Payment confirmMockOrderPayment(UUID userId, UUID orderId, UUID paymentId) {
        assertMockAllowed();
        Payment p = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND));
        // El pago debe corresponder a la orden indicada (evita confirmar un pago de otra orden)...
        if (p.getOrderId() == null || !p.getOrderId().equals(orderId)) {
            throw new NotFoundException(OrderErrorCode.PAYMENT_NOT_FOUND);
        }
        // ...y debe ser del usuario autenticado (IDOR: no confirmar/pagar el pedido de otro).
        assertPaymentOwnedBy(p, userId);
        // SEGURIDAD (idéntico a confirmMockRecharge): esta vía marca la orden como PAGADA SIN pasar por la
        // pasarela real. Solo se admite para pagos sintéticos de mock-mode (providerRef *_mock_). Un checkout
        // REAL de Stripe/PayPal (cs_test_/cs_live_/pi_...) no cobrado NUNCA se confirma aquí; de lo contrario
        // cualquiera crearía una orden con tarjeta y la marcaría PAGADA gratis (y se enviaría la mercancía).
        String ref = p.getProviderRef() != null ? p.getProviderRef() : "";
        boolean mock = ref.startsWith(CS_MOCK) || ref.startsWith(PAYPAL_MOCK) || ref.startsWith(PI_MOCK);
        if (!mock) {
            throw new BusinessException(ErrorCode.PAYMENT_REQUIRES_REAL_CONFIRMATION);
        }
        return doConfirmSucceeded(p.getId(), Map.of(MOCK_CONFIRM, true, ORDERID, orderId.toString()));
    }

    /* ============================================================
     *  Provider webhook handling (signature verified in the controller)
     * ============================================================ */

    @SuppressWarnings("unchecked")
    @Override
    @Transactional
    public String handleStripeEvent(String eventType, String payload) {
        try {
            Map<String, Object> root = objectMapper.readValue(payload, Map.class);
            Map<String, Object> data = (Map<String, Object>) ((Map<String, Object>) root.get("data")).get("object");
            String intentId = String.valueOf(data.get("id"));
            Map<String, Object> meta = (Map<String, Object>) data.getOrDefault("metadata", Map.of());
            String paymentIdStr = meta != null ? String.valueOf(meta.get(PAYMENTID)) : null;
            if (paymentIdStr == null || "null".equals(paymentIdStr)) {
                Payment p = paymentRepository.findByProviderAndProviderRef("stripe", intentId).orElse(null);
                if (p != null)
                    paymentIdStr = p.getId().toString();
            }

            if ("customer.subscription.created".equals(eventType) || "customer.subscription.updated".equals(eventType)
                    || "customer.subscription.deleted".equals(eventType)) {
                String stripeSubId = String.valueOf(data.get("id"));
                String stripeStatus = String.valueOf(data.get(STATUS));
                // Sincroniza la CustomerSubscription local (estado, fin de periodo, cancelación) + el tier
                // del partner. Cubre renovación, fallo de cobro (PAST_DUE) y cancelación desde Stripe.
                customerSubscriptionUseCase.syncFromStripe(stripeSubId, stripeStatus,
                        asEpoch(data.get("current_period_end")), asEpoch(data.get("cancel_at")));
                partnerPlanSyncService.onSubscriptionEvent(stripeSubId, stripeStatus, eventType);
                return "ok";
            }

            if ("invoice.payment_failed".equals(eventType)) {
                // Fallo de cobro recurrente de la suscripción: la factura lleva el id de la suscripción de
                // Stripe. Avisamos al dueño (in-app + email) para que revise/actualice su método de pago.
                subscriptionNotificationService.planPaymentFailed(String.valueOf(data.get("subscription")));
                return "ok";
            }

            if (eventType.startsWith("charge.dispute.") || "charge.refunded".equals(eventType)) {
                notifyMoneyMovement(eventType, data);
                return "ok";
            }

            // String.valueOf(null) devuelve la CADENA "null", no null: sin este segundo control un evento
            // sin metadata que además no casa con ningún pago se colaba hasta UUID.fromString("null") y
            // reventaba. Antes daba igual porque el fallo se tragaba; ahora haría que Stripe reintentase
            // tres días un evento que no va a casar nunca.
            if (paymentIdStr == null || "null".equals(paymentIdStr) || paymentIdStr.isBlank()) {
                return NO_MATCH;
            }
            UUID paymentId = UUID.fromString(paymentIdStr);
            if ("payment_intent.succeeded".equals(eventType)) {
                // El evento trae el PaymentIntent en `id`, no bajo la clave que luego busca el reembolso.
                // Se anota explícitamente: si este webhook gana la carrera a la vuelta del navegador —lo
                // habitual, llega en el mismo segundo del cobro—, es la ÚNICA ocasión de guardarlo, porque
                // la confirmación posterior se salta por idempotencia y ya no consulta la sesión.
                Map<String, Object> confirmed = new HashMap<>(data);
                confirmed.put(PAYMENT_INTENT, intentId);
                doConfirmSucceeded(paymentId, confirmed);
            } else if ("payment_intent.payment_failed".equals(eventType)) {
                doMarkFailed(paymentId, "Stripe: payment_failed", data);
            }
        } catch (Exception e) {
            throw webhookFailure("stripe", eventType, e);
        }
        return "ok";
    }

    /**
     * Un contracargo, o una devolución hecha desde el panel de Stripe, se lleva dinero sin que la tienda se
     * entere: el saldo recargado o el pedido siguen como si nada. No se deshace solo —hay plazo para responder
     * a la disputa y puede haber mercancía en camino—, pero quien decide tiene que saberlo.
     */
    private void notifyMoneyMovement(String eventType, Map<String, Object> data) {
        String intentId = String.valueOf(data.get("payment_intent"));
        // Con cerrojo: si la devolución la está haciendo la tienda, Stripe avisa antes de que esté guardada. Se espera
        // a que termine y se mira el pago tal como quedó; si no, cada reembolso nuestro daría una falsa alarma.
        Payment p = paymentRepository.findByStripeIntent(intentId)
                .flatMap(found -> paymentRepository.findByIdForUpdate(found.getId())).orElse(null);
        boolean refunded = p != null && p.getStatus() == PaymentStatus.REFUNDED;
        boolean esDevolucion = "charge.refunded".equals(eventType);
        if (refunded && esDevolucion) {
            return; // la devolución la hizo la tienda
        }
        String status = String.valueOf(data.get(STATUS));
        Object centimos = data.get(esDevolucion ? "amount_refunded" : "amount");
        String amount = stripeAmount(centimos, String.valueOf(data.get("currency")));
        String destination = affectedUsers(p);
        opsAlertService.chargeMoved(whatHappensToCharge(eventType, status) + " · " + destination + " · " + amount,
                "Importe: " + amount + "\nAfecta a: " + destination + "\nCobro en Stripe: " + intentId
                        + (refunded
                                ? "\n\nOjo: este cobro ya lo devolvió la tienda. Responde a la disputa con esa prueba."
                                : "")
                        + "\n\nLa tienda no cambia nada por su cuenta: revísalo en Stripe y, si procede, congela el saldo o "
                        + "para el envío.",
                String.join(":", eventType, String.valueOf(data.get("id")), status, String.valueOf(centimos)));
    }

    private static String whatHappensToCharge(String eventType, String status) {
        return switch (eventType) {
            case "charge.refunded" -> "devolución hecha desde Stripe";
            case "charge.dispute.created" -> "disputa abierta, hay plazo para responder";
            case "charge.dispute.funds_withdrawn" -> "el banco ha retirado el dinero de una disputa";
            case "charge.dispute.funds_reinstated" -> "el dinero de una disputa ha sido devuelto a la cuenta";
            case "charge.dispute.closed" -> switch (status) {
                case "won" -> "disputa ganada";
                case "lost" -> "disputa perdida";
                default -> "disputa cerrada (" + status + ")";
            };
            default -> "una disputa ha cambiado (" + status + ")";
        };
    }

    private String affectedUsers(Payment p) {
        if (p == null) {
            return "un cobro que no está en la tienda";
        }
        if (p.getOrderId() == null) {
            return "recarga de saldo del usuario " + p.getUserId();
        }
        return "pedido " + orderRepository.findById(p.getOrderId()).map(Order::getOrderNumber)
                .orElseGet(() -> p.getOrderId().toString());
    }

    /** Stripe da los importes en la unidad mínima de la moneda: 1983 son 19,83 EUR, pero 1983 JPY son 1983. */
    private String stripeAmount(Object centimos, String currency) {
        String codigo = currency.toUpperCase(Locale.ROOT);
        return centimos instanceof Number n
                ? BigDecimal.valueOf(n.longValue(), currencyRateService.decimalsOf(codigo)).toPlainString() + " "
                        + codigo
                : "sin importe";
    }

    /**
     * Un fallo procesando el evento NO puede saldarse con un 200.
     *
     * <p>Devolver "ok" le decía a la pasarela que el evento quedó atendido, así que no lo reintentaba
     * nunca más: el cobro seguía hecho en su lado mientras aquí el pedido no pasaba a PAID o el saldo no
     * se acreditaba, y del incidente solo quedaba una línea de log que nadie mira. Se avisa al
     * responsable y se propaga para que el controlador responda 5xx y la pasarela reenvíe el evento
     * —Stripe reintenta durante tres días—.
     */
    private WebhookProcessingException webhookFailure(String provider, String eventType, Exception cause) {
        log.error("{} webhook processing failed for {}: {}", provider, eventType, cause.getMessage(), cause);
        opsAlertService.paymentFailed(provider, "webhook " + eventType, "-",
                cause.getMessage() != null ? cause.getMessage() : cause.toString());
        return new WebhookProcessingException(provider, eventType, cause);
    }

    /** Convierte un valor JSON (Number/String/null) a epoch-segundos Long, o null. */
    private static Long asEpoch(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    @Transactional
    public String handlePayPalEvent(String payload) {
        try {
            Map<String, Object> root = objectMapper.readValue(payload, Map.class);
            String eventType = String.valueOf(root.get("event_type"));
            Map<String, Object> resource = (Map<String, Object>) root.get("resource");
            // En los eventos de CAPTURA `id` es el de la captura; la orden, que es lo que guardamos, va aparte.
            Payment p = paymentRepository.findByProviderAndProviderRef("paypal", PayPalGateway.eventOrder(resource))
                    .orElse(null);
            if (p == null)
                return NO_MATCH;
            if (eventType != null && eventType.contains("CAPTURE.COMPLETED")) {
                doConfirmSucceeded(p.getId(), Map.of("webhook_capture", resource));
            } else if (eventType != null && eventType.contains("DENIED")) {
                doMarkFailed(p.getId(), "PayPal: " + eventType, resource);
            }
        } catch (Exception e) {
            throw webhookFailure("paypal", "-", e);
        }
        return "ok";
    }

    @SuppressWarnings("unchecked")
    @Override
    @Transactional
    public String handleCoinbaseEvent(String payload) {
        try {
            Map<String, Object> root = objectMapper.readValue(payload, Map.class);
            Map<String, Object> event = (Map<String, Object>) root.get("event");
            String type = event != null ? String.valueOf(event.get("type")) : "";
            Map<String, Object> data = event != null ? (Map<String, Object>) event.get("data") : Map.of();
            String chargeCode = String.valueOf(data.get("code"));
            Payment p = paymentRepository.findByProviderAndProviderRef("coinbase", chargeCode).orElse(null);
            if (p == null)
                return NO_MATCH;
            if ("charge:confirmed".equals(type)) {
                doConfirmSucceeded(p.getId(), data);
            } else if ("charge:failed".equals(type) || "charge:delayed".equals(type)) {
                doMarkFailed(p.getId(), "Coinbase: " + type, data);
            }
        } catch (Exception e) {
            throw webhookFailure("coinbase", "-", e);
        }
        return "ok";
    }
}
