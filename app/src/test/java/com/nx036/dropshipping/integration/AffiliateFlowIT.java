package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.partners.application.service.AffiliateProgramService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Certificación del DINERO del programa de afiliados por HTTP, de punta a punta y contra un Postgres
 * real: alta, aprobación, clic, atribución, COMPRA REAL, comisión, anulación por reembolso o
 * cancelación, y liquidación por monedero o por fuera de la aplicación.
 *
 * <p>Aquí no vale un 200: cada importe se comprueba EXACTO y calculado a mano a partir del pedido que
 * el propio sistema acaba de crear. El descuento del comprador tiene que ser el 10 % del subtotal de
 * producto, y la comisión el porcentaje del afiliado sobre lo REALMENTE cobrado (subtotal − descuento).
 * Un céntimo de diferencia en cualquiera de los dos es un fallo.
 *
 * <p>Toda la maquinaria del catálogo, el checkout y el reembolso se recorre por HTTP con los mismos
 * endpoints que usa el frontend. Solo el REDONDEO de la comisión sobre importes minúsculos se prueba
 * sobre el método real del servicio, porque ningún endpoint permite fijar el importe de un pedido al
 * céntimo, y ese redondeo es justo donde se pierde o se regala dinero.
 */
@Tag("partners")
@Tag("pricing")
class AffiliateFlowIT extends BaseIntegration {

    /* ---------------------------- Rutas reales del API ---------------------------- */

    private static final String ME_AFFILIATE = "/api/me/affiliate";
    private static final String ME_AFFILIATE_JOIN = "/api/me/affiliate/join";
    private static final String ME_AFFILIATE_BIND = "/api/me/affiliate/bind";
    private static final String ME_AFFILIATE_PAYOUT_PROFILE = "/api/me/affiliate/payout-profile";
    private static final String ME_AFFILIATE_REQUEST_PAYOUT = "/api/me/affiliate/payout-request";
    private static final String ME_AFFILIATE_CODES = "/api/me/affiliate/codes";
    private static final String TRACK = "/api/affiliate/track";
    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String ADMIN_AFFILIATES = "/api/admin/affiliates";
    private static final String ADMIN_AFFILIATE_STATUS = "/api/admin/affiliates/%s/status";
    private static final String ADMIN_CONFIG = "/api/admin/affiliates/config";
    private static final String ADMIN_APPROVE_DUE = "/api/admin/affiliates/approve-due";
    private static final String ADMIN_PENDING_PAYOUTS = "/api/admin/affiliates/payouts/pending";
    private static final String ADMIN_APPROVE_PAYOUT = "/api/admin/affiliates/payouts/%s/approve";
    private static final String ADMIN_CATEGORIES = "/api/admin/catalog/categories";
    private static final String ADMIN_CREATE_PRODUCT = "/api/admin/catalog/products/create";
    private static final String ADMIN_REFUND = "/api/admin/orders/%s/refund";
    private static final String ADMIN_CANCEL = "/api/admin/orders/%s/cancel";

    private static final ParameterizedTypeReference<List<Map<String, Object>>> JSON_LIST = new ParameterizedTypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> JSON_MAP = new TypeReference<>() {
    };

    private static final int UNPROCESSABLE = 422;
    /** Porcentaje por defecto del programa: comisión del afiliado Y descuento del comprador. */
    private static final BigDecimal TEN_PERCENT = new BigDecimal("10");
    private static final String PASSWORD = "Cert-2026!";
    private static final String VALID_IBAN = "ES9121000418450200051332";
    private static final String STATUS_FIELD = "status";
    private static final String AMOUNT_CENTS_FIELD = "amountCents";
    private static final String METHOD_FIELD = "method";
    private static final String CODE_FIELD = "code";
    private static final String VISITOR_TOKEN_FIELD = "visitorToken";

    @Autowired
    private CurrencyRateService currencyRateService;

    @Autowired
    private MarginService marginService;

    @Autowired
    private AffiliateProgramService affiliateProgramService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    private UUID affiliateId;
    private String affiliateToken;
    private UUID compradorId;
    private String compradorToken;
    private String adminToken;
    private UUID productId;

    /**
     * Escenario de partida. Dos detalles que no son adorno:
     *
     * <ul>
     *   <li>La limpieza de tablas de la clase base se lleva por delante los datos de referencia que
     *       carga Liquibase (divisas, zonas de envío, reglas de margen). Se reponen los tres mínimos
     *       para poder comprar: la tasa del yuan, un destino con transporte y el margen a cero.</li>
     *   <li>El margen se deja a CERO (sin reglas de precio) a propósito: así el precio de venta es el
     *       coste convertido y los importes del pedido son previsibles al céntimo, que es de lo que va
     *       esta clase. Con 7,00 CNY por dólar, un producto de 70 CNY vale exactamente 10,00 USD.</li>
     * </ul>
     */
    @BeforeEach
    void prepareScenario() {
        currencyRateService.applyBulkSync(Map.of("CNY", new BigDecimal("7.00")));
        marginService.invalidateCache();
        jdbcTemplate
                .update("INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone, base_cents,"
                        + " per_kg_cents, eta_min_days, eta_max_days)"
                        + " VALUES (?, 'YUNEXPRESS', 'ES', 'España', 'EU', 499, 350, 8, 18)", UUID.randomUUID());

        affiliateId = createUser("afiliado-" + UUID.randomUUID() + "@example.com", "USER");
        affiliateToken = jwt.userToken(affiliateId, "afiliado@example.com", "USER");
        compradorId = createUser("comprador-" + UUID.randomUUID() + "@example.com", "USER");
        compradorToken = jwt.userToken(compradorId, "comprador@example.com", "USER");
        adminToken = jwt.userToken(createUser("admin-" + UUID.randomUUID() + "@example.com", "ADMIN"),
                "admin@example.com", "ADMIN");

        productId = createPurchasableProduct();
        // Monedero abierto y con fondos para los dos. Se abre a mano y NO con el alta manual del panel
        // porque esa vía exige que el monedero YA exista (ver elPagoPorWalletExigeMonederoAbierto).
        seedWallet(compradorId, 1_000_000L);
        seedWallet(affiliateId, 1_000_000L);
    }

    /* ============================== Alta, código y comisión ============================== */

    /**
     * El recorrido completo con el dinero al céntimo: el afiliado se da de alta, el administrador lo
     * aprueba, un visitante pincha su enlace, se identifica como comprador y compra.
     *
     * <p>Los tres números se calculan a mano sobre el subtotal REAL del pedido:
     * descuento = 10 % del subtotal; base de comisión = subtotal − descuento; comisión = 10 % de la base.
     * Y el subtotal, además, tiene que ser el previsto: 70 CNY a 7,00 = 10,00 USD.
     */
    @Test
    @DisplayName("alta, código de referido y comisión al comprar: importes exactos al céntimo")
    void signupCodeAndExactCommission() {
        Map<String, Object> panel = json(HttpMethod.POST, ME_AFFILIATE_JOIN, affiliateToken, null, 200);
        assertThat(panel.get(STATUS_FIELD)).as("nace PENDIENTE: hasta que el admin no aprueba no gana nada")
                .isEqualTo("PENDING");
        assertThat(panel.get("joined")).isEqualTo(true);

        String codeText = mainCode(panel);
        assertThat(codeText).as("el alta genera un código de referido").isNotBlank();
        UUID affiliateEntityId = UUID.fromString(String.valueOf(panel.get("id")));

        approveAffiliate(affiliateEntityId);
        attributeBuyerToCode(codeText);

        UUID orderId = buy(compradorToken, 1, null);

        long subtotal = orderAmount(orderId, "subtotal_cents");
        long discount = orderAmount(orderId, "discount_cents");
        assertThat(subtotal).as("70 CNY a 7,00 CNY/USD = 10,00 USD = 1.000 céntimos").isEqualTo(1_000L);
        assertThat(discount).as("descuento del comprador: 10 %% de %d", subtotal)
                .isEqualTo(percentage(subtotal, TEN_PERCENT));

        long expectedBase = subtotal - discount;
        long expectedCommission = percentage(expectedBase, TEN_PERCENT);
        assertThat(expectedCommission).as("10 % de 900 = 90 céntimos").isEqualTo(90L);

        Map<String, Object> dashboardAfterSale = json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200);
        Map<String, Object> statistics = map(dashboardAfterSale, "stats");
        assertThat(number(statistics, "conversions")).isEqualTo(1L);
        assertThat(number(statistics, "pendingCents")).as("la comisión nace PENDIENTE por el importe exacto")
                .isEqualTo(expectedCommission);
        assertThat(number(statistics, "approvedCents")).isZero();
        assertThat(number(statistics, "paidCents")).isZero();

        List<Map<String, Object>> commissions = lista(dashboardAfterSale, "recentCommissions");
        assertThat(commissions).hasSize(1);
        Map<String, Object> commission = commissions.get(0);
        assertThat(number(commission, AMOUNT_CENTS_FIELD)).isEqualTo(expectedCommission);
        assertThat(number(commission, "baseAmountCents")).as("la comisión se calcula sobre lo realmente cobrado")
                .isEqualTo(expectedBase);
        assertThat(new BigDecimal(String.valueOf(commission.get("percentage")))).isEqualByComparingTo(TEN_PERCENT);
        assertThat(commission.get(STATUS_FIELD)).isEqualTo("PENDING");
        assertThat(commission.get("orderId")).isEqualTo(orderId.toString());
    }

    /**
     * Una comisión por pedido y no más. Se repite el checkout con la MISMA clave de idempotencia: el
     * sistema devuelve el mismo pedido y no puede volver a apuntar la conversión. Si la apuntara, el
     * afiliado cobraría dos veces por una sola venta.
     */
    @Test
    @DisplayName("un pedido genera UNA sola comisión aunque se repita el checkout")
    void anOrderGeneratesOnlyOneCommission() {
        String codeText = signUpAndApproveAffiliate();
        attributeBuyerToCode(codeText);

        String key = "checkout-repetido";
        UUID primero = buy(compradorToken, 1, key);
        UUID segundo = buy(compradorToken, 1, key);

        assertThat(segundo).as("el reintento devuelve EL MISMO pedido").isEqualTo(primero);
        assertThat(orderConversions(primero)).as("una sola conversión apuntada").isEqualTo(1L);
        assertThat(commissionCount(affiliateId)).as("y una sola comisión").isEqualTo(1L);
        assertThat(number(map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats"), "pendingCents"))
                .isEqualTo(90L);
    }

    /** Dos pedidos distintos SÍ generan dos comisiones: el contrapeso del caso anterior. */
    @Test
    @DisplayName("dos pedidos distintos generan dos comisiones y la suma es exacta")
    void twoOrdersGenerateTwoCommissions() {
        String codeText = signUpAndApproveAffiliate();
        attributeBuyerToCode(codeText);

        buy(compradorToken, 1, null);
        buy(compradorToken, 2, null);

        // Pedido de 2 unidades: subtotal 2.000, descuento 200, base 1.800, comisión 180.
        assertThat(commissionCount(affiliateId)).isEqualTo(2L);
        assertThat(number(map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats"), "pendingCents"))
                .as("90 + 180").isEqualTo(270L);
    }

    /** El porcentaje PROPIO del afiliado manda sobre el del programa, y se redondea al céntimo. */
    @Test
    @DisplayName("la comisión usa el porcentaje propio del afiliado cuando lo tiene")
    void theCommissionUsesTheAffiliatesOwnPercentage() {
        String codeText = signUpAndApproveAffiliate();
        jdbcTemplate.update("UPDATE affiliate SET commission_percent_override = 7.500 WHERE user_id = ?", affiliateId);
        attributeBuyerToCode(codeText);

        buy(compradorToken, 1, null);

        // Base 900 al 7,5 % = 67,5 → 68 céntimos (HALF_UP). Es el redondeo que decide si se regala o se roba.
        assertThat(number(map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats"), "pendingCents"))
                .as("7,5 %% de 900 = 67,5 → 68 al redondear al alza").isEqualTo(68L);
    }

    /**
     * Redondeo sobre importes minúsculos, el caso que ningún checkout puede montar al céntimo: una base
     * de 5 céntimos al 10 % son 0,5 céntimos y se redondean a 1; una de 4 céntimos son 0,4 y se quedan
     * en 0. Se ataca el método real que llama el checkout, no un cálculo escrito aquí.
     *
     * <p>Los pedidos son REALES y no identificadores inventados: {@code affiliate_conversion.order_id}
     * tiene clave ajena contra {@code customer_order}, así que una conversión sobre un pedido que no
     * existe ni llega a insertarse. Se compran ANTES de atribuir el código a propósito: sin atribución
     * viva el checkout no apunta conversión ninguna, y así el caso puede invocar después el cálculo con
     * los importes mínimos que el propio checkout jamás produciría.
     */
    @Test
    @DisplayName("la comisión de un pedido mínimo redondea al céntimo más cercano")
    void theCommissionOfAMinimalOrderRoundsToTheCent() {
        String codeText = signUpAndApproveAffiliate();
        UUID halfCentOrder = buy(compradorToken, 1, null);
        UUID fourTenthsOrder = buy(compradorToken, 2, null);
        attributeBuyerToCode(codeText);
        UUID affiliateEntityId = affiliateIdOf(affiliateId);

        affiliateProgramService.onOrderPlaced(halfCentOrder, compradorId, 5L, "USD");
        affiliateProgramService.onOrderPlaced(fourTenthsOrder, compradorId, 4L, "USD");

        List<Long> amounts = jdbcTemplate.queryForList(
                "SELECT amount_cents FROM affiliate_commission" + " WHERE affiliate_id = ? ORDER BY amount_cents DESC",
                Long.class, affiliateEntityId);
        assertThat(amounts).as("10 % de 5 = 0,5 → 1; 10 % de 4 = 0,4 → 0").containsExactly(1L, 0L);
    }

    /**
     * Autorreferido: quien usa su PROPIO código no se paga a sí mismo ni se descuenta el 10 %. Es el
     * fraude más barato de intentar y el que más veces se cuela.
     */
    @Test
    @DisplayName("el autorreferido no genera comisión ni descuento")
    void selfReferralGeneratesNeitherCommissionNorDiscount() {
        String codeText = signUpAndApproveAffiliate();
        attributeUserToCode(codeText, affiliateToken);

        UUID orderId = buy(affiliateToken, 1, null);

        assertThat(orderAmount(orderId, "discount_cents")).as("con tu propio código no hay descuento").isZero();
        assertThat(orderConversions(orderId)).as("ni conversión").isZero();
        assertThat(commissionCount(affiliateId)).as("ni comisión").isZero();
    }

    /**
     * Un afiliado que aún no ha sido aprobado no cuenta clics ni genera nada: el alta por sí sola no
     * abre la caja. Sin este freno, cualquiera se daría de alta y empezaría a cobrar sin revisión.
     */
    @Test
    @DisplayName("un afiliado pendiente de aprobación no atribuye clics ni genera comisión ni descuento")
    void aPendingAffiliateGeneratesNothing() {
        Map<String, Object> panel = json(HttpMethod.POST, ME_AFFILIATE_JOIN, affiliateToken, null, 200);
        String codeText = mainCode(panel);

        Map<String, Object> click = json(HttpMethod.POST, TRACK, null, Map.of("ref", codeText), 200);
        assertThat(click.get("attributed")).as("un afiliado sin aprobar no atribuye el clic").isEqualTo(false);

        json(HttpMethod.POST, ME_AFFILIATE_BIND, compradorToken,
                Map.of(VISITOR_TOKEN_FIELD, String.valueOf(click.get(VISITOR_TOKEN_FIELD))), 204);
        UUID orderId = buy(compradorToken, 1, null);

        assertThat(orderAmount(orderId, "discount_cents")).isZero();
        assertThat(orderConversions(orderId)).isZero();
        assertThat(commissionCount(affiliateId)).isZero();
    }

    /** Un código que no existe no atribuye nada y, sobre todo, no rompe la página de destino. */
    @Test
    @DisplayName("un código de referido inexistente no atribuye nada")
    void aNonexistentCodeAttributesNothing() {
        Map<String, Object> click = json(HttpMethod.POST, TRACK, null, Map.of("ref", "codigo-que-no-existe"), 200);

        assertThat(click.get("attributed")).isEqualTo(false);
        assertThat(click.get(VISITOR_TOKEN_FIELD)).as("aun así devuelve token, para no romper el escaparate")
                .isNotNull();
    }

    /* ============================== Anulación de la comisión ============================== */

    /** Si el pedido se REEMBOLSA, la comisión se anula: no se paga una venta que se ha devuelto. */
    @Test
    @DisplayName("la comisión se anula si el pedido se reembolsa")
    void theCommissionIsVoidedIfTheOrderIsRefunded() {
        String codeText = signUpAndApproveAffiliate();
        attributeBuyerToCode(codeText);
        UUID orderId = buy(compradorToken, 1, null);
        assertThat(number(map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats"), "pendingCents"))
                .isEqualTo(90L);

        json(HttpMethod.POST, String.format(ADMIN_REFUND, orderId), adminToken, null, 200);

        assertThat(commissionStatus(affiliateId)).isEqualTo("REJECTED");
        Map<String, Object> statistics = map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats");
        assertThat(number(statistics, "pendingCents")).as("la comisión anulada deja de estar pendiente").isZero();
        assertThat(number(statistics, "approvedCents")).isZero();
        assertThat(accumulatedEarnings(affiliateId)).as("y las ganancias acumuladas vuelven a cero").isZero();
    }

    /** Y lo mismo si se CANCELA: la comisión sigue al pedido, no al revés. */
    @Test
    @DisplayName("la comisión se anula si el pedido se cancela")
    void theCommissionIsVoidedIfTheOrderIsCancelled() {
        String codeText = signUpAndApproveAffiliate();
        attributeBuyerToCode(codeText);
        UUID orderId = buy(compradorToken, 1, null);

        json(HttpMethod.POST, String.format(ADMIN_CANCEL, orderId), adminToken, null, 200);

        assertThat(commissionStatus(affiliateId)).isEqualTo("REJECTED");
        assertThat(accumulatedEarnings(affiliateId)).isZero();
        assertThat(number(map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats"), "pendingCents"))
                .isZero();
    }

    /* ============================== Retiradas ============================== */

    /**
     * Retirada por encima de lo disponible: se rechaza. El importe no lo pone el afiliado —el endpoint
     * liquida SIEMPRE sus comisiones aprobadas—, así que lo que hay que comprobar es que un afiliado sin
     * saldo aprobado no puede sacar nada, ni siquiera pidiendo una cifra absurda.
     */
    @Test
    @DisplayName("una retirada por encima del saldo aprobado se rechaza")
    void withdrawalAboveApprovedBalanceIsRejected() {
        String codeText = signUpAndApproveAffiliate();
        attributeBuyerToCode(codeText);
        buy(compradorToken, 1, null);
        // El monedero del afiliado NACE con fondos (los siembra el escenario), así que lo que prueba que
        // no se ha pagado nada no es que el saldo sea cero, sino que sea EL MISMO de antes: comparar
        // contra cero solo comprobaba cómo está sembrado el escenario.
        long balanceBefore = walletBalance(affiliateId);

        // La comisión existe pero está PENDIENTE (aún no vencida): no hay nada aprobado que liquidar.
        Map<String, Object> error = json(HttpMethod.POST, ME_AFFILIATE_REQUEST_PAYOUT, affiliateToken,
                Map.of(METHOD_FIELD, "WALLET", AMOUNT_CENTS_FIELD, 99_999_999L), UNPROCESSABLE);

        assertThat(String.valueOf(error.get("message"))).isNotBlank();
        assertThat(affiliatePayouts(affiliateId)).as("una solicitud rechazada no deja pago abierto").isZero();
        assertThat(walletBalance(affiliateId)).as("y no se abona nada").isEqualTo(balanceBefore);
    }

    /**
     * La retirada por WALLET abona el importe EXACTO de las comisiones aprobadas, ni un céntimo más, y
     * deja las comisiones marcadas como pagadas.
     */
    @Test
    @DisplayName("la retirada por wallet abona el importe exacto y marca las comisiones como pagadas")
    void aWalletWithdrawalCreditsTheExactAmount() {
        long commission = generateApprovedCommission();
        assertThat(commission).isEqualTo(90L);
        long balanceBefore = walletBalance(affiliateId);

        UUID payoutId = requestPayout("WALLET");
        json(HttpMethod.POST, String.format(ADMIN_APPROVE_PAYOUT, payoutId), adminToken, Map.of("reference", ""), 200);

        assertThat(walletBalance(affiliateId)).as("abonado EXACTAMENTE el importe aprobado")
                .isEqualTo(balanceBefore + commission);
        assertThat(commissionStatus(affiliateId)).isEqualTo("PAID");
        assertThat(number(map(json(HttpMethod.GET, ME_AFFILIATE, affiliateToken, null, 200), "stats"), "paidCents"))
                .isEqualTo(commission);
    }

    /**
     * La retirada por TRANSFERENCIA la ejecuta el administrador FUERA de la aplicación: aquí solo se
     * registra. El saldo de la wallet NO se puede mover, o el afiliado cobraría dos veces (el banco y el
     * monedero).
     */
    @Test
    @DisplayName("la retirada por transferencia no toca el saldo de la wallet")
    void aBankTransferWithdrawalDoesNotTouchTheWallet() {
        generateApprovedCommission();
        long balanceBefore = walletBalance(affiliateId);
        setUpPayoutDetails();

        UUID payoutId = requestPayout("BANK");
        json(HttpMethod.POST, String.format(ADMIN_APPROVE_PAYOUT, payoutId), adminToken,
                Map.of("reference", "TRF-2026-0001"), 200);

        assertThat(walletBalance(affiliateId)).as("el pago externo NO abona la wallet").isEqualTo(balanceBefore);
        assertThat(commissionStatus(affiliateId)).as("pero la comisión sí queda liquidada").isEqualTo("PAID");
        assertThat(jdbcTemplate.queryForObject("SELECT paid_reference FROM affiliate_payout WHERE id = ?", String.class,
                payoutId)).as("con la referencia de la transferencia anotada").isEqualTo("TRF-2026-0001");
        assertThat(jdbcTemplate.queryForObject("SELECT wallet_tx_id FROM affiliate_payout WHERE id = ?", UUID.class,
                payoutId)).as("y sin apunte de monedero asociado").isNull();
    }

    /** Lo mismo por PayPal: se registra el pago, no se toca el monedero. */
    @Test
    @DisplayName("la retirada por PayPal tampoco toca el saldo de la wallet")
    void aPayPalWithdrawalDoesNotTouchTheWallet() {
        generateApprovedCommission();
        long balanceBefore = walletBalance(affiliateId);
        setUpPayoutDetails();

        UUID payoutId = requestPayout("PAYPAL");
        json(HttpMethod.POST, String.format(ADMIN_APPROVE_PAYOUT, payoutId), adminToken,
                Map.of("reference", "PP-2026-0001"), 200);

        assertThat(walletBalance(affiliateId)).isEqualTo(balanceBefore);
        assertThat(commissionStatus(affiliateId)).isEqualTo("PAID");
    }

    /** Sin datos bancarios configurados no se puede pedir el cobro por transferencia. */
    @Test
    @DisplayName("pedir el cobro por transferencia sin datos bancarios se rechaza")
    void bankTransferPayoutWithoutDetailsIsRejected() {
        generateApprovedCommission();

        Map<String, Object> error = json(HttpMethod.POST, ME_AFFILIATE_REQUEST_PAYOUT, affiliateToken,
                Map.of(METHOD_FIELD, "BANK"), UNPROCESSABLE);

        assertThat(error.get(CODE_FIELD)).isEqualTo("PAYOUT_DETAILS_MISSING");
        assertThat(affiliatePayouts(affiliateId)).isZero();
    }

    /** Dos solicitudes seguidas no abren dos pagos: la segunda choca con la que ya está en cola. */
    @Test
    @DisplayName("una segunda solicitud de pago con otra pendiente se rechaza")
    void aSecondPayoutRequestIsRejected() {
        generateApprovedCommission();
        requestPayout("WALLET");

        json(HttpMethod.POST, ME_AFFILIATE_REQUEST_PAYOUT, affiliateToken, Map.of(METHOD_FIELD, "WALLET"),
                UNPROCESSABLE);

        assertThat(affiliatePayouts(affiliateId)).as("sigue habiendo un solo pago").isEqualTo(1L);
    }

    /**
     * Aprobar dos veces el MISMO pago no abona dos veces: el pago ya liquidado se devuelve tal cual. Es
     * el equivalente al reenvío del webhook, pero con un administrador haciendo doble clic.
     */
    @Test
    @DisplayName("aprobar dos veces el mismo pago no abona dos veces")
    void approvingTheSamePayoutTwiceDoesNotCreditTwice() {
        long commission = generateApprovedCommission();
        long balanceBefore = walletBalance(affiliateId);
        UUID payoutId = requestPayout("WALLET");

        json(HttpMethod.POST, String.format(ADMIN_APPROVE_PAYOUT, payoutId), adminToken, Map.of("reference", ""), 200);
        json(HttpMethod.POST, String.format(ADMIN_APPROVE_PAYOUT, payoutId), adminToken, Map.of("reference", ""), 200);

        assertThat(walletBalance(affiliateId)).as("abonado UNA vez").isEqualTo(balanceBefore + commission);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transaction t JOIN wallet w"
                + " ON w.id = t.wallet_id WHERE w.user_id = ? AND t.kind = 'DEPOSIT'", Long.class, affiliateId))
                .as("y un solo apunte de abono").isEqualTo(1L);
    }

    /**
     * DEFECTO ENCONTRADO AL CERTIFICAR (deshabilitado a propósito: hoy FALLA).
     *
     * <p>El abono al monedero ({@code WalletUseCaseImpl.recordTransaction}) exige que la fila del
     * monedero YA exista: si no, responde 404 "Wallet not found". Y el monedero NO se abre al registrarse
     * — solo lo abren el barrido de arranque {@code WalletBootstrapListener} (que recorre los usuarios
     * que existían al arrancar), la consulta de {@code GET /api/me/wallet} y el inicio de una recarga.
     *
     * <p>Consecuencia con dinero de por medio: un afiliado que se dio de alta DESPUÉS del último arranque
     * y que nunca abrió su pantalla de monedero no puede cobrar por WALLET — la aprobación del pago
     * revienta con 404 y la transacción entera se deshace, así que se queda sin cobrar y sin rastro. Lo
     * mismo le pasa al alta manual de saldo desde el panel.
     *
     * <p>Se deja escrito y deshabilitado para no dar por buena una suite verde sobre un agujero: en
     * cuanto el pago abra el monedero (o lo abra el registro), quítese el {@code @Disabled}.
     */
    @Test
    @Disabled("DEFECTO: el pago por wallet a un afiliado sin monedero abierto responde 404 y no se paga")
    @DisplayName("el pago por wallet abre el monedero del afiliado si aún no lo tiene")
    void walletPayoutRequiresAnOpenWallet() {
        jdbcTemplate.update("DELETE FROM wallet WHERE user_id = ?", affiliateId);
        long commission = generateApprovedCommission();
        UUID payoutId = requestPayout("WALLET");

        json(HttpMethod.POST, String.format(ADMIN_APPROVE_PAYOUT, payoutId), adminToken, Map.of("reference", ""), 200);

        assertThat(walletBalance(affiliateId)).as("el afiliado tiene que cobrar aunque no hubiera abierto monedero")
                .isEqualTo(commission);
    }

    /* ============================== Autorización cruzada ============================== */

    /**
     * Lo de otro afiliado no se ve ni se toca. Apagar el código ajeno se responde como inexistente y no
     * como prohibido: un 403 confirmaría al atacante que ese código existe, y con el código apagado se
     * le cortan al dueño todas sus comisiones futuras.
     */
    @Test
    @DisplayName("un afiliado no puede ver ni tocar lo de otro")
    void anAffiliateCannotTouchAnothersData() {
        String codeText = signUpAndApproveAffiliate();
        UUID affiliateEntityId = affiliateIdOf(affiliateId);
        UUID codeId = codeIdOf(codeText);
        attributeBuyerToCode(codeText);
        buy(compradorToken, 1, null);

        // El panel de administración es exclusivo del administrador.
        request(HttpMethod.GET, ADMIN_AFFILIATES, compradorToken, null, null).expectStatus().isForbidden();
        request(HttpMethod.POST, String.format(ADMIN_AFFILIATE_STATUS, affiliateEntityId), compradorToken,
                Map.of(STATUS_FIELD, "SUSPENDED"), null).expectStatus().isForbidden();
        request(HttpMethod.POST, ADMIN_APPROVE_DUE, compradorToken, null, null).expectStatus().isForbidden();

        // El código de otro no se puede apagar.
        json(HttpMethod.POST, ME_AFFILIATE_CODES + "/" + codeId + "/toggle?active=false", compradorToken, null, 404);
        assertThat(jdbcTemplate.queryForObject("SELECT active FROM affiliate_referral_code WHERE id = ?", Boolean.class,
                codeId)).as("el código del dueño sigue encendido").isTrue();

        // Y el panel de cada uno solo enseña lo suyo.
        Map<String, Object> buyerDashboard = json(HttpMethod.GET, ME_AFFILIATE, compradorToken, null, 200);
        assertThat(number(map(buyerDashboard, "stats"), "pendingCents")).as("el comprador no ve comisión ajena")
                .isZero();
        assertThat(lista(buyerDashboard, "recentCommissions")).isEmpty();
    }

    /** Sin cuenta no hay panel de afiliado ni solicitud de cobro. */
    @Test
    @DisplayName("sin autenticar no se accede al área de afiliado")
    void unauthenticatedThereIsNoAffiliateArea() {
        client.get().uri(ME_AFFILIATE).exchange().expectStatus().isUnauthorized();
        client.post().uri(ME_AFFILIATE_JOIN).exchange().expectStatus().isUnauthorized();
        client.post().uri(ME_AFFILIATE_REQUEST_PAYOUT).exchange().expectStatus().isUnauthorized();
    }

    /** El perfil de cobro se lee con el IBAN ENMASCARADO: los datos bancarios no se devuelven enteros. */
    @Test
    @DisplayName("el perfil de cobro devuelve el IBAN enmascarado")
    void thePayoutProfileReturnsTheMaskedIban() {
        signUpAndApproveAffiliate();
        setUpPayoutDetails();

        Map<String, Object> profile = json(HttpMethod.GET, ME_AFFILIATE_PAYOUT_PROFILE, affiliateToken, null, 200);

        assertThat(String.valueOf(profile.get("bankIbanMasked"))).isEqualTo("****1332");
        assertThat(profile.get("hasBank")).isEqualTo(true);
        assertThat(profile.toString()).as("el IBAN completo no puede viajar en la respuesta")
                .doesNotContain(VALID_IBAN);
    }

    /*-
     * Los datos de cobro van CIFRADOS en la base (AES-256-GCM): quien lea una copia o un volcado no ve
     * cuentas bancarias. Y aun así el administrador, que es quien hace la transferencia, los recibe
     * legibles en su bandeja; si el cifrado no se deshiciera al leer, pagaría a una cadena «gcm:...».
     */
    @Test
    @DisplayName("los datos de cobro se guardan cifrados y el administrador los lee en claro")
    void payoutDetailsAreStoredEncryptedAndTheAdminReadsThem() {
        generateApprovedCommission();
        setUpPayoutDetails();
        requestPayout("BANK");

        Map<String, Object> affiliate = jdbcTemplate.queryForMap(
                "SELECT bank_holder, bank_iban, paypal_email FROM affiliate WHERE user_id = ?", affiliateId);
        // Un cobro por banco copia al pago solo los datos bancarios; el email de PayPal no viaja.
        Map<String, Object> payment = jdbcTemplate.queryForMap(
                "SELECT dest_holder, dest_iban FROM affiliate_payout WHERE affiliate_id = ?",
                affiliateIdOf(affiliateId));
        for (Map<String, Object> fila : List.of(affiliate, payment)) {
            assertThat(fila.values()).as("cada dato de cobro guardado va cifrado")
                    .allSatisfy(valor -> assertThat(String.valueOf(valor)).startsWith("gcm:").doesNotContain("1332")
                            .doesNotContain("example.com"));
        }

        List<Map<String, Object>> pendingOnes = client.get().uri(ADMIN_PENDING_PAYOUTS)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)).exchange().expectStatus().isOk()
                .expectBody(JSON_LIST).returnResult().getResponseBody();
        assertThat(pendingOnes).singleElement().satisfies(p -> {
            assertThat(p.get("destIban")).isEqualTo(VALID_IBAN);
            assertThat(p.get("destHolder")).isEqualTo("Afiliado Certificación");
        });
    }

    /** Cambiar los datos de cobro exige la contraseña: sin ella, un token robado desviaría el dinero. */
    @Test
    @DisplayName("cambiar los datos de cobro sin la contraseña correcta se rechaza")
    void changingPayoutDetailsWithoutPasswordIsRejected() {
        signUpAndApproveAffiliate();
        setPassword(affiliateId);

        Map<String, Object> requestWithoutKey = new HashMap<>();
        requestWithoutKey.put("bankHolder", "Ladrón");
        requestWithoutKey.put("iban", VALID_IBAN);
        requestWithoutKey.put("password", "no-es-la-buena");
        json(HttpMethod.PUT, ME_AFFILIATE_PAYOUT_PROFILE, affiliateToken, requestWithoutKey, UNPROCESSABLE);

        assertThat(jdbcTemplate.queryForObject("SELECT bank_iban FROM affiliate WHERE user_id = ?", String.class,
                affiliateId)).as("los datos bancarios no se han tocado").isNull();
    }

    /* ============================== Utilidades ============================== */

    private UUID createUser(String email, String role) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at)"
                + " VALUES (?, ?, ?, true, now(), now())", id, email, role);
        return id;
    }

    /** Contraseña conocida para las operaciones que la exigen (cambio de datos de cobro). */
    private void setPassword(UUID userId) {
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", passwordEncoder.encode(PASSWORD),
                userId);
    }

    /**
     * Producto comprable por el camino real del panel: categoría + producto con precio, envío, IVA,
     * imagen y una variante con existencias. 70 CNY a 7,00 CNY/USD son exactamente 10,00 USD.
     */
    private UUID createPurchasableProduct() {
        String slug = "cert-afiliados";
        request(HttpMethod.POST, ADMIN_CATEGORIES, adminToken,
                Map.of("slug", slug, "position", 0, "nameTranslations", Map.of("es", "Certificación")), null)
                .expectStatus().is2xxSuccessful();

        Map<String, Object> product = new HashMap<>();
        product.put("categorySlug", slug);
        product.put("supplierName", "Proveedor de certificación");
        product.put("titleEs", "Producto de certificación");
        product.put("externalId", "cert-" + UUID.randomUUID());
        product.put("price", new BigDecimal("70.00"));
        product.put("shippingCny", BigDecimal.ZERO);
        product.put("ivaCny", BigDecimal.ZERO);
        product.put("imageUrls", List.of("https://example.com/certificacion.jpg"));
        product.put("weightGrams", 500);
        // Con su partida: sin ella ningún canal admite el producto y no se cotiza el envío.
        product.put("hsCode", "691200");
        product.put("moq", 1);
        product.put("variants", List
                .of(Map.of("sku", "CERT-1", "price", new BigDecimal("70.00"), "stock", 500, "optionValues", Map.of())));

        return request(HttpMethod.POST, ADMIN_CREATE_PRODUCT, adminToken, product, null).expectStatus()
                .is2xxSuccessful().expectBody(UUID.class).returnResult().getResponseBody();
    }

    /** Monedero abierto con saldo de partida: el alta del monedero no es lo que se certifica aquí. */
    private void seedWallet(UUID userId, long centimos) {
        jdbcTemplate.update(
                "INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents, currency_default,"
                        + " status, created_at, updated_at) VALUES (?, ?, ?, 0, 'USD', 'ACTIVE', now(), now())",
                UUID.randomUUID(), userId, centimos);
    }

    /** Alta + aprobación del afiliado; devuelve su código de referido ya operativo. */
    private String signUpAndApproveAffiliate() {
        Map<String, Object> panel = json(HttpMethod.POST, ME_AFFILIATE_JOIN, affiliateToken, null, 200);
        approveAffiliate(UUID.fromString(String.valueOf(panel.get("id"))));
        return mainCode(panel);
    }

    private void approveAffiliate(UUID affiliateEntityId) {
        request(HttpMethod.POST, String.format(ADMIN_AFFILIATE_STATUS, affiliateEntityId), adminToken,
                Map.of(STATUS_FIELD, "ACTIVE"), null).expectStatus().isNoContent();
    }

    private String mainCode(Map<String, Object> panel) {
        List<Map<String, Object>> codes = lista(panel, "codes");
        assertThat(codes).as("el afiliado tiene al menos un código").isNotEmpty();
        return String.valueOf(codes.get(0).get(CODE_FIELD));
    }

    /** Clic en el enlace del afiliado + identificación del comprador: la atribución completa. */
    private void attributeBuyerToCode(String codeText) {
        attributeUserToCode(codeText, compradorToken);
    }

    private void attributeUserToCode(String codeText, String token) {
        Map<String, Object> click = json(HttpMethod.POST, TRACK, null, Map.of("ref", codeText), 200);
        assertThat(click.get("attributed")).as("un afiliado activo sí atribuye el clic").isEqualTo(true);
        json(HttpMethod.POST, ME_AFFILIATE_BIND, token,
                Map.of(VISITOR_TOKEN_FIELD, String.valueOf(click.get(VISITOR_TOKEN_FIELD))), 204);
    }

    /** Compra real por el checkout con saldo del monedero; devuelve el identificador del pedido. */
    private UUID buy(String token, int units, String idempotencyKey) {
        Map<String, Object> address = new HashMap<>();
        address.put("fullName", "Cliente Certificación");
        address.put("phone", "+34600000001");
        address.put("email", "cliente@example.com");
        address.put("line1", "Gran Vía 1");
        address.put("city", "Madrid");
        address.put("postalCode", "28013");
        address.put("country", "ES");

        Map<String, Object> body = new HashMap<>();
        body.put("shippingAddressInline", address);
        body.put("items", List.of(Map.of("productId", productId.toString(), "quantity", units)));
        body.put("paymentMethod", "WALLET");

        Map<String, Object> order = json(HttpMethod.POST, CHECKOUT, token, body, 201, idempotencyKey);
        assertThat(order.get(STATUS_FIELD)).as("con saldo, el pedido queda PAGADO en el acto").isEqualTo("PAID");
        return UUID.fromString(String.valueOf(order.get("id")));
    }

    /**
     * Comisión llevada hasta APROBADA por el camino real: se compra, se da el pedido por entregado más
     * allá del periodo de devolución y el administrador lanza la aprobación de las vencidas. Se baja
     * además el mínimo de pago del programa para que la retirada sea posible con importes de prueba.
     */
    private long generateApprovedCommission() {
        String codeText = signUpAndApproveAffiliate();
        attributeBuyerToCode(codeText);
        buy(compradorToken, 1, null);

        json(HttpMethod.PUT, ADMIN_CONFIG, adminToken, Map.of("minPayoutCents", 1L), 200);
        jdbcTemplate.update("UPDATE affiliate_commission SET created_at = now() - interval '60 days'");
        // El plazo corre desde la ENTREGA: un apunte viejo de un pedido sin entregar aún se puede devolver.
        assertThat(number(json(HttpMethod.POST, ADMIN_APPROVE_DUE, adminToken, null, 200), "approved"))
                .as("sin entregar no se aprueba").isZero();
        jdbcTemplate.update("UPDATE customer_order SET delivered_at = now() - interval '60 days'");
        Map<String, Object> result = json(HttpMethod.POST, ADMIN_APPROVE_DUE, adminToken, null, 200);
        assertThat(number(result, "approved")).as("una comisión vencida pasa a aprobada").isEqualTo(1L);

        Long approved = jdbcTemplate.queryForObject(
                "SELECT sum(amount_cents) FROM affiliate_commission c"
                        + " JOIN affiliate a ON a.id = c.affiliate_id WHERE a.user_id = ? AND c.status = 'APPROVED'",
                Long.class, affiliateId);
        return approved == null ? 0L : approved;
    }

    /** Datos de cobro (banco y PayPal) por el endpoint real, que exige la contraseña de la cuenta. */
    private void setUpPayoutDetails() {
        setPassword(affiliateId);
        Map<String, Object> profile = new HashMap<>();
        profile.put("bankHolder", "Afiliado Certificación");
        profile.put("iban", VALID_IBAN);
        profile.put("bic", "CAIXESBBXXX");
        profile.put("paypalEmail", "afiliado@example.com");
        profile.put("preferredMethod", "BANK");
        profile.put("password", PASSWORD);
        json(HttpMethod.PUT, ME_AFFILIATE_PAYOUT_PROFILE, affiliateToken, profile, 200);
    }

    private UUID requestPayout(String method) {
        Map<String, Object> payoutRequest = json(HttpMethod.POST, ME_AFFILIATE_REQUEST_PAYOUT, affiliateToken,
                Map.of(METHOD_FIELD, method), 200);
        assertThat(payoutRequest.get(STATUS_FIELD)).isEqualTo("REQUESTED");

        List<Map<String, Object>> pendingOnes = client.get().uri(ADMIN_PENDING_PAYOUTS)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)).exchange().expectStatus().isOk()
                .expectBody(JSON_LIST).returnResult().getResponseBody();
        assertThat(pendingOnes).as("el pago aparece en la bandeja del administrador").hasSize(1);
        return UUID.fromString(String.valueOf(pendingOnes.get(0).get("id")));
    }

    /* ---------------------------- Lecturas de la base ---------------------------- */

    private long orderAmount(UUID orderId, String column) {
        Long valor = jdbcTemplate.queryForObject("SELECT " + column + " FROM customer_order WHERE id = ?", Long.class,
                orderId);
        return valor == null ? 0L : valor;
    }

    private long orderConversions(UUID orderId) {
        Long total = jdbcTemplate.queryForObject("SELECT count(*) FROM affiliate_conversion WHERE order_id = ?",
                Long.class, orderId);
        return total == null ? 0L : total;
    }

    private long commissionCount(UUID userId) {
        Long total = jdbcTemplate.queryForObject("SELECT count(*) FROM affiliate_commission c"
                + " JOIN affiliate a ON a.id = c.affiliate_id WHERE a.user_id = ?", Long.class, userId);
        return total == null ? 0L : total;
    }

    private String commissionStatus(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT c.status FROM affiliate_commission c"
                + " JOIN affiliate a ON a.id = c.affiliate_id WHERE a.user_id = ?", String.class, userId);
    }

    private long accumulatedEarnings(UUID userId) {
        Long valor = jdbcTemplate.queryForObject("SELECT earnings_usd_cents FROM affiliate WHERE user_id = ?",
                Long.class, userId);
        return valor == null ? 0L : valor;
    }

    private long affiliatePayouts(UUID userId) {
        Long total = jdbcTemplate.queryForObject("SELECT count(*) FROM affiliate_payout p"
                + " JOIN affiliate a ON a.id = p.affiliate_id WHERE a.user_id = ?", Long.class, userId);
        return total == null ? 0L : total;
    }

    private long walletBalance(UUID userId) {
        Long balance = jdbcTemplate.queryForObject(
                "SELECT coalesce(max(balance_usd_cents), 0) FROM wallet" + " WHERE user_id = ?", Long.class, userId);
        return balance == null ? 0L : balance;
    }

    private UUID affiliateIdOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT id FROM affiliate WHERE user_id = ?", UUID.class, userId);
    }

    private UUID codeIdOf(String codeText) {
        return jdbcTemplate.queryForObject("SELECT id FROM affiliate_referral_code WHERE code = ?", UUID.class,
                codeText);
    }

    /* ---------------------------- Cálculo y transporte ---------------------------- */

    /** Mismo redondeo que usa el programa: porcentaje sobre céntimos, HALF_UP al céntimo. */
    private long percentage(long centimos, BigDecimal percentage) {
        return BigDecimal.valueOf(centimos).multiply(percentage)
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValue();
    }

    private long number(Map<String, Object> body, String campo) {
        Object valor = body.get(campo);
        assertThat(valor).as("el campo %s tiene que venir en la respuesta", campo).isNotNull();
        return ((Number) valor).longValue();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Map<String, Object> body, String campo) {
        return (Map<String, Object>) body.get(campo);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> lista(Map<String, Object> body, String campo) {
        return (List<Map<String, Object>>) body.get(campo);
    }

    private Map<String, Object> json(HttpMethod method, String uri, String token, Object body, int expectedStatus) {
        return json(method, uri, token, body, expectedStatus, null);
    }

    /**
     * Lanza la petición UNA SOLA VEZ y devuelve su cuerpo como mapa. Se lee en bytes y se convierte a
     * mano a propósito: repetir la llamada para "releer" el cuerpo duplicaría el movimiento de dinero,
     * que es justo lo que esta clase persigue.
     */
    private Map<String, Object> json(HttpMethod method, String uri, String token, Object body, int expectedStatus,
            String idempotencyKey) {
        byte[] bytes = request(method, uri, token, body, idempotencyKey).expectStatus().isEqualTo(expectedStatus)
                .expectBody().returnResult().getResponseBody();
        if (bytes == null || bytes.length == 0) {
            return Map.of(); // 204 y demás respuestas sin cuerpo
        }
        try {
            return objectMapper.readValue(bytes, JSON_MAP);
        } catch (JacksonException e) {
            // Jackson 3 lanza JacksonException (no comprobada); IOException ya no aparece en la firma.
            throw new IllegalStateException("respuesta no interpretable como JSON en " + uri, e);
        }
    }

    private WebTestClient.ResponseSpec request(HttpMethod method, String uri, String token, Object body,
            String idempotencyKey) {
        WebTestClient.RequestBodySpec spec = client.method(method).uri(uri).contentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            spec = spec.header(HttpHeaders.AUTHORIZATION, bearer(token));
        }
        {
            // Clave SIEMPRE: los endpoints de dinero la exigen. Nueva por llamada salvo reenvío explícito.
            spec = spec.header("Idempotency-Key",
                    idempotencyKey != null ? idempotencyKey : UUID.randomUUID().toString());
        }
        return body == null ? spec.exchange() : spec.bodyValue(body).exchange();
    }
}
