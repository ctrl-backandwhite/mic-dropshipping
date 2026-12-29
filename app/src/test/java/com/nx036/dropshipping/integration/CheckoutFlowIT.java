package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.orders.application.service.OrderExpiryService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Recorrido COMPLETO del checkout por HTTP: carrito → cotización → pedido pagado con saldo.
 *
 * <p>Por qué existe: la suite tenía 88 pruebas de integración y ninguna recorría un checkout entero. Los
 * tres fallos que costaron dinero —el doble gasto del 14-ago, el arancel cobrado de más y el cupón que se
 * sumaba a la rebaja— pasaron por delante de una suite verde porque nadie comprobaba el IMPORTE, solo el
 * código de estado. Aquí la regla es innegociable: <b>cada respuesta con dinero se contrasta contra un
 * número calculado a mano</b>, en céntimos. Un 200 con la cifra equivocada es un fallo.
 *
 * <p><b>Cómo se consigue que las cuentas sean predecibles.</b> {@code BaseIntegration} vacía TODAS las
 * tablas antes de cada prueba, incluidas las que traen los seeds (tarifas de envío, IVA por país, reglas
 * de margen, aduanas). Eso deja el cálculo desnudo y cada prueba siembra solo lo que necesita:
 * <ul>
 *   <li>producto en USD ({@code currency='USD'}) → la conversión de divisa es la identidad;</li>
 *   <li>sin {@code price_rule} → sin margen: el precio de venta ES el coste, y el número esperado se
 *       escribe a mano en la prueba en vez de depender del 150% que haya configurado producción;</li>
 *   <li>zona de envío con {@code per_kg_cents = 0} → el porte es una constante y el peso no lo mueve;</li>
 *   <li>sin {@code country_tax_rate} ni {@code country_customs_rule} → impuesto y despacho a cero salvo
 *       en las pruebas que los siembran a propósito.</li>
 * </ul>
 *
 * <p>El envío total se cobra igual en la vista previa ({@code POST /api/shipping/quote}) y en el pedido
 * ({@code POST /api/me/orders/checkout}) porque los dos pasan por {@code CheckoutTotalsService}; varias
 * pruebas comparan las dos respuestas AL CÉNTIMO precisamente para que no vuelvan a separarse.
 */
// Sin reparto en bultos de 2 kg (13-dic-2026): estas pruebas miden importes de línea, redondeos y
// desbordamientos con cantidades enormes, no el envío. El reparto lo prueban QuoteByParcelsTest y
// SplitIntoParcelsOf2KgTest.
@org.springframework.test.context.TestPropertySource(properties = {"nexadrop.yunexpress.max-parcel-weight-grams=0",
        "nexadrop.envio.max-peso-por-bulto-gramos=0"})
@Tag("orders")
@Tag("shipping")
@Tag("pricing")
class CheckoutFlowIT extends BaseIntegration {

    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String QUOTE = "/api/shipping/quote";
    private static final String ADDRESSES = "/api/me/addresses";
    private static final String MY_ORDERS = "/api/me/orders";
    /** Cesta sincronizada del usuario: la que tiene que quedar vacía al pagar. */
    private static final String CART = "/api/me/cart";
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private static final ParameterizedTypeReference<List<Map<String, Object>>> CART_LINES = new ParameterizedTypeReference<>() {
    };

    /** País con cobertura sembrada en cada prueba. */
    private static final String COUNTRY = "ES";
    /** País deliberadamente SIN fila en {@code carrier_shipping_zone}: destino no soportado. */
    private static final String COUNTRY_WITHOUT_COVERAGE = "FR";

    /** Tarifa plana del transportista: base fija y 0 por kilo, para que el porte no dependa del peso. */
    private static final int SHIPPING_CENTS = 500;
    /** Precio de proveedor del producto base, en USD. Sin margen → 10,00 $ de venta = 1000 céntimos. */
    private static final String BASE_PRICE = "10.0000";
    private static final int UNIT_CENTS = 1000;
    /**
     * Saldo cómodo para las pruebas que no van sobre el saldo. Tiene que cubrir también el caso del tope
     * de cantidad (100.000 unidades a 10,00 $ = 1.000.000 $), o ese borde fallaría por falta de fondos y
     * no por lo que se quiere medir.
     */
    private static final long AMPLE_BALANCE = 500_000_000L;

    /** Tope de unidades por línea que aplican el DTO ({@code @Max}) y el dominio a la vez. */
    private static final int MAX_QUANTITY = 100_000;
    /** Tope de líneas por pedido ({@code @Size(max = 100)}). */
    private static final int MAX_LINES = 100;

    /**
     * USE_BIG_DECIMAL_FOR_FLOATS: sin él Jackson lee los importes como {@code double} y una comparación
     * "al céntimo" pasaría a depender del binario en coma flotante, que es justo lo que no queremos medir.
     */
    // Jackson 3: el ObjectMapper es INMUTABLE, la configuración se fija al construirlo.
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /**
     * Las reglas de margen viven en una caché de 5 minutos que se calienta al arrancar el contexto, ANTES
     * de que el TRUNCATE se lleve las reglas sembradas. Sin invalidarla, la primera prueba tarificaría con
     * el margen de los seeds y las siguientes sin él: el mismo test daría números distintos según el orden.
     */
    @Autowired
    private MarginService marginService;

    private UUID userId;
    private String token;
    private UUID productId;
    private UUID addressId;

    @BeforeEach
    void prepareScenario() {
        marginService.invalidateCache();
        userId = UUID.randomUUID();
        token = jwt.userToken(userId, "checkout@nx036.local", "USER");
        insertUser(userId, "checkout@nx036.local");
        creditWallet(userId, AMPLE_BALANCE);
        insertZone(COUNTRY, SHIPPING_CENTS);
        productId = insertProduct(BASE_PRICE, "0");
        addressId = createAddress(COUNTRY);
    }

    /* ==================================================================================
     *  A · El recorrido completo y el importe exacto
     * ================================================================================== */

    @Test
    @DisplayName("carrito → cotización → pedido con WALLET: cobra el importe exacto y deja el saldo cuadrado")
    void fullCheckoutFlowChargesTheExactAmount() {
        // 3 × 10,00 $ + 5,00 $ de envío, sin IVA ni aduana configurados.
        int expectedSubtotal = 3 * UNIT_CENTS;
        int expectedTotal = expectedSubtotal + SHIPPING_CENTS;
        long balanceBefore = balanceInDb();

        JsonNode quote = body(quote(3, null).expectStatus().isOk());
        assertThat(quote.get("supported").asBoolean()).isTrue();
        assertThat(quote.get("subtotalUsdCents").asInt()).isEqualTo(expectedSubtotal);
        assertThat(quote.get("amountUsdCents").asInt()).isEqualTo(SHIPPING_CENTS);

        JsonNode order = body(checkout(orderOf(3), null).expectStatus().isCreated());

        assertThat(order.get("status").asText()).isEqualTo("PAID");
        assertThat(cents(order, "subtotal")).isEqualTo(expectedSubtotal);
        assertThat(cents(order, "shipping")).isEqualTo(SHIPPING_CENTS);
        assertThat(cents(order, "tax")).isZero();
        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total")).as("3 unidades a 10,00 $ más 5,00 $ de envío son 35,00 $, ni un céntimo más")
                .isEqualTo(expectedTotal);

        assertThat(ordersInDb()).isEqualTo(1);
        assertThat(totalChargedInDb()).isEqualTo(expectedTotal);
        assertThat(balanceInDb()).as("del monedero tiene que salir EXACTAMENTE el total del pedido")
                .isEqualTo(balanceBefore - expectedTotal);
        assertThat(walletCharges()).isEqualTo(expectedTotal);
        // El pedido guarda por separado el porte y el arancel que cobró (v210): son la base del valor que se
        // declara al transportista. Sin arancel configurado, todo el envío es porte.
        assertThat(jdbcTemplate.queryForObject("SELECT porte_cobrado_cents FROM customer_order", Integer.class))
                .as("porte cobrado guardado").isEqualTo(SHIPPING_CENTS);
        assertThat(jdbcTemplate.queryForObject("SELECT arancel_cobrado_cents FROM customer_order", Integer.class))
                .as("arancel cobrado guardado").isZero();
    }

    /**
     * Lo que sobra de la subvención del arancel vuelve al comprador (19-dic-2026). Tres unidades de la misma partida
     * con 5,00 $ de arancel dentro del precio de cada una: la aduana cobra 5,00 $ por la partida del bulto y sobran
     * 10,00 $, que se descuentan antes del impuesto como «descuento por tu compra». El pedido lo suma a su descuento
     * (así lo restan el total, el cobro y la declaración) y lo guarda aparte para desglosarlo.
     */
    @Test
    @DisplayName("el sobrante de la subvención del arancel se devuelve como descuento por la compra, al céntimo")
    void dutySubsidyLeftoverIsReturnedAsPurchaseDiscount() {
        // El comprador es de España (su país de precio) y la regla de España cobra 5,00 $ por partida. El subsidio se
        // guarda en euros: con 1 EUR = 1 USD la cuenta se escribe a mano.
        jdbcTemplate.update("UPDATE users SET country = 'ES' WHERE id = ?", userId);
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active)"
                + " VALUES (gen_random_uuid(), 'EUR', 'Euro', '€', 'es-ES', 1.00, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " group_declaration_lines, active, created_at, updated_at) VALUES (gen_random_uuid(), ?, 'DDP', 0,"
                + " 'USD', 'SURCHARGE', 5.00, 'USD', true, true, now(), now())", COUNTRY);
        jdbcTemplate.update("UPDATE product SET duty_user_eur = 5.00 WHERE id = ?", productId);
        int unit = UNIT_CENTS + 500;
        int leftover = 3 * 500 - 500;
        int expectedTotal = 3 * unit - leftover + SHIPPING_CENTS;

        JsonNode quote = body(quote(3, null).expectStatus().isOk());
        assertThat(quote.get("subtotalUsdCents").asInt()).as("el subsidio va dentro del precio de cada unidad")
                .isEqualTo(3 * unit);
        assertThat(quote.get("purchaseDiscountUsdCents").asInt()).isEqualTo(leftover);
        assertThat(textCents(quote.get("purchaseDiscountFormatted").asText())).isEqualTo(leftover);
        assertThat(quote.get("totalUsdCents").asInt()).isEqualTo(expectedTotal);
        assertThat(textCents(quote.get("totalFormatted").asText())).isEqualTo(expectedTotal);

        JsonNode order = body(checkout(orderOf(3), null).expectStatus().isCreated());

        assertThat(cents(order, "total")).isEqualTo(expectedTotal);
        assertThat(cents(order, "purchaseDiscount")).isEqualTo(leftover);
        assertThat(cents(order, "discount")).as("sin cupón ni referido").isZero();
        assertThat(totalChargedInDb()).isEqualTo(expectedTotal);
        assertThat(jdbcTemplate.queryForObject("SELECT discount_cents FROM customer_order", Integer.class))
                .as("el sobrante va sumado al descuento: lo restan el total, el cobro y la declaración")
                .isEqualTo(leftover);
        assertThat(jdbcTemplate.queryForObject("SELECT descuento_compra_cents FROM customer_order", Integer.class))
                .isEqualTo(leftover);
        assertThat(jdbcTemplate.queryForObject("SELECT arancel_cobrado_cents FROM customer_order", Integer.class))
                .as("el arancel real lo cubrió la bolsa").isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT customs_duty_cents FROM customer_order", Integer.class))
                .as("lo que cobra la aduana no cambia").isEqualTo(500);
    }

    @Test
    @DisplayName("los 150 se cuentan en NETO: diez unidades de 15,50 con 5,00 de subvención pagan el arancel de 5,00 y devuelven 45,00")
    void the150ExemptionThresholdIsMeasuredOnWhatTheBuyerPays() {
        // Qué se rompía: el umbral de 150 por bulto del derecho fijo se medía sobre el precio de lista. Diez unidades de
        // 15,50 suman 155,00 brutos (> 150): la partida no se contaba, el arancel salía 0 y se «devolvían» 50,00. Neto son
        // 110,00 (155 − 45): la aduana SÍ cobra los 5,00 y solo sobran 45,00 de la bolsa de 50,00.
        jdbcTemplate.update("UPDATE users SET country = 'ES' WHERE id = ?", userId);
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active)"
                + " VALUES (gen_random_uuid(), 'EUR', 'Euro', '€', 'es-ES', 1.00, true) ON CONFLICT (code) DO NOTHING");
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount,"
                + " de_minimis_currency, over_threshold_policy, per_article_fee_amount, per_article_fee_currency,"
                + " group_declaration_lines, active, created_at, updated_at) VALUES (gen_random_uuid(), ?, 'DDP', 150,"
                + " 'USD', 'SURCHARGE', 5.00, 'USD', true, true, now(), now())", COUNTRY);
        // 10,50 de proveedor + 5,00 de subvención del arancel dentro del precio = 15,50 por unidad.
        jdbcTemplate.update("UPDATE product SET base_price = 10.50, duty_user_eur = 5.00 WHERE id = ?", productId);
        int unit = 1_550;
        int total = 10 * unit - 4_500 + SHIPPING_CENTS;

        JsonNode quote = body(quote(10, null).expectStatus().isOk());
        assertThat(quote.get("subtotalUsdCents").asInt()).isEqualTo(10 * unit);
        assertThat(quote.get("purchaseDiscountUsdCents").asInt()).as("sobran 45 de los 50").isEqualTo(4_500);
        assertThat(quote.get("totalUsdCents").asInt()).isEqualTo(total);

        JsonNode order = body(checkout(orderOf(10), null).expectStatus().isCreated());

        assertThat(cents(order, "total")).as("lo mostrado es lo cobrado").isEqualTo(total);
        assertThat(cents(order, "purchaseDiscount")).isEqualTo(4_500);
        assertThat(jdbcTemplate.queryForObject("SELECT customs_duty_cents FROM customer_order", Integer.class))
                .as("la aduana cobra los 5,00 de la única partida").isEqualTo(500);
        assertThat(jdbcTemplate.queryForObject("SELECT arancel_cobrado_cents FROM customer_order", Integer.class))
                .as("y los cubre la bolsa").isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT descuento_compra_cents FROM customer_order", Integer.class))
                .isEqualTo(4_500);
    }

    @Test
    @DisplayName("la vista previa del checkout y el pedido realmente cobrado coinciden al céntimo")
    void previewAndOrderMatchToTheCent() {
        JsonNode previousOne = body(quote(4, null).expectStatus().isOk());
        JsonNode order = body(checkout(orderOf(4), null).expectStatus().isCreated());

        assertThat(previousOne.get("subtotalUsdCents").asInt()).isEqualTo(cents(order, "subtotal"));
        assertThat(previousOne.get("amountUsdCents").asInt()).isEqualTo(cents(order, "shipping"));
        assertThat(previousOne.get("discountCents").asInt()).isEqualTo(cents(order, "discount"));
        assertThat(textCents(previousOne.get("totalFormatted").asText()))
                .as("lo que se le enseña al cliente antes de pagar es lo que se le cobra")
                .isEqualTo(cents(order, "total"));
    }

    /* ==================================================================================
     *  B · El precio lo pone el SERVIDOR
     * ================================================================================== */

    @Test
    @DisplayName("un precio unitario inyectado en el cuerpo de la línea se ignora: manda el catálogo")
    void unitPriceInjectedInTheBodyIsIgnored() {
        String tamperedBody = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","items":[
                  {"productId":"%s","quantity":3,"unitPriceCents":1,"price":0.01,"lineTotalCents":3,
                   "unitPriceUsd":0.01,"costCents":0}]}
                """.formatted(addressId, productId);

        JsonNode order = body(checkout(tamperedBody, null).expectStatus().isCreated());

        assertThat(cents(order, "subtotal")).isEqualTo(3 * UNIT_CENTS);
        assertThat(cents(order, "total"))
                .as("con el precio del atacante el pedido costaría 0,03 $; el servidor cobra 35,00 $")
                .isEqualTo(3 * UNIT_CENTS + SHIPPING_CENTS);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - (3 * UNIT_CENTS + SHIPPING_CENTS));
    }

    @Test
    @DisplayName("los totales inyectados en la raíz del cuerpo (total, descuento, envío) se ignoran")
    void totalsInjectedAtTheRootAreIgnored() {
        String tamperedBody = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","total":0.01,"subtotal":0,
                 "totalCents":1,"subtotalCents":0,"discountCents":999999,"shippingCents":0,"taxCents":0,
                 "currency":"USD","status":"PAID",
                 "items":[{"productId":"%s","quantity":2}]}
                """.formatted(addressId, productId);

        JsonNode order = body(checkout(tamperedBody, null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).as("el descuento no se pide, se gana").isZero();
        assertThat(cents(order, "shipping")).isEqualTo(SHIPPING_CENTS);
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    /* ==================================================================================
     *  C · Subtotal = Σ(unitario × cantidad), sin desviación de redondeo
     * ================================================================================== */

    @Test
    @DisplayName("el subtotal es la suma de unitario × cantidad, sin desviación de redondeo")
    void subtotalIsTheSumOfUnitPriceTimesQuantity() {
        // 10,0050 $ de coste redondea al céntimo MÁS CERCANO → 10,01 $ la unidad. Siete unidades son
        // 70,07 $. Quien redondee el total en vez de la unidad se queda en 70,04 $ y cobra de menos.
        productId = insertProduct("10.0050", "0");

        JsonNode order = body(checkout(orderOf(7), null).expectStatus().isCreated());

        assertThat(cents(order, "subtotal")).isEqualTo(7 * 1001);
        assertThat(cents(order, "subtotal")).as("no es round(10,0050 × 7) = 7004").isNotEqualTo(7004);
        assertThat(cents(order, "total")).isEqualTo(7 * 1001 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("el medio céntimo del precio unitario redondea hacia arriba, igual que el catálogo")
    void unitPriceHalfCentRoundsUp() {
        productId = insertProduct("10.0050", "0");

        JsonNode order = body(checkout(orderOf(1), null).expectStatus().isCreated());

        assertThat(cents(order, "subtotal")).as("10,005 → 10,01, no 10,00").isEqualTo(1001);
    }

    @Test
    @DisplayName("el total escala linealmente con la cantidad: la diferencia es exactamente el precio unitario")
    void totalScalesLinearlyWithQuantity() {
        JsonNode oneUnit = body(checkout(orderOf(1), null).expectStatus().isCreated());
        JsonNode threeUnits = body(checkout(orderOf(3), null).expectStatus().isCreated());

        assertThat(cents(oneUnit, "total")).isEqualTo(UNIT_CENTS + SHIPPING_CENTS);
        assertThat(cents(threeUnits, "total")).isEqualTo(3 * UNIT_CENTS + SHIPPING_CENTS);
        assertThat(cents(threeUnits, "total") - cents(oneUnit, "total"))
                .as("el envío es plano, así que la diferencia son dos unidades justas").isEqualTo(2 * UNIT_CENTS);
    }

    @Test
    @DisplayName("dos líneas del mismo producto suman igual que una sola línea con la cantidad total")
    void twoLinesOfTheSameProductAddUpLikeOne() {
        String twoLines = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","items":[
                  {"productId":"%s","quantity":2},{"productId":"%s","quantity":3}]}
                """.formatted(addressId, productId, productId);

        JsonNode order = body(checkout(twoLines, null).expectStatus().isCreated());

        assertThat(cents(order, "subtotal")).isEqualTo(5 * UNIT_CENTS);
        assertThat(cents(order, "total")).isEqualTo(5 * UNIT_CENTS + SHIPPING_CENTS);
    }

    /* ==================================================================================
     *  D · Impuesto del país de destino
     * ================================================================================== */

    @Test
    @DisplayName("el impuesto del país se calcula sobre (subtotal − descuento) + envío, al céntimo")
    void taxIsComputedOnSubtotalPlusShipping() {
        insertVat(COUNTRY, 2100);
        // Base imponible = 3 × 1000 + 500 = 3500 → 21% = 735 exactos.
        int subtotal = 3 * UNIT_CENTS;
        int expectedTax = 735;

        JsonNode order = body(checkout(orderOf(3), null).expectStatus().isCreated());

        assertThat(savedTax(order)).isEqualTo(expectedTax);
        assertThat(cents(order, "tax")).as("va dentro de los importes: no hay línea que sumar").isZero();
        assertThat(cents(order, "subtotal")).isEqualTo(3630);
        assertThat(cents(order, "shipping")).isEqualTo(605);
        assertThat(cents(order, "total")).isEqualTo(subtotal + SHIPPING_CENTS + expectedTax);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - (subtotal + SHIPPING_CENTS + expectedTax));
    }

    @Test
    @DisplayName("el impuesto que cae en medio céntimo redondea hacia arriba y no se pierde por el camino")
    void taxRoundsHalfCentUp() {
        // 15,0050 $ → 15,01 la unidad; 2 unidades = 3002; base imponible 3002 + 500 = 3502.
        // 3502 × 25% = 875,5 → 876 (HALF_UP). Truncar daría 875 y el pedido saldría un céntimo barato.
        productId = insertProduct("15.0050", "0");
        insertVat(COUNTRY, 2500);

        JsonNode order = body(checkout(orderOf(2), null).expectStatus().isCreated());

        assertThat(cents(order, "subtotal")).as("3.002 × 1,25 = 3.752,5").isEqualTo(3753);
        assertThat(savedTax(order)).as("no se trunca a 875").isEqualTo(876);
        assertThat(cents(order, "total")).isEqualTo(3002 + SHIPPING_CENTS + 876);
    }

    @Test
    @DisplayName("con impuesto configurado, la vista previa sigue coincidiendo al céntimo con el cobro")
    void withTaxThePreviewStillMatches() {
        productId = insertProduct("15.0050", "0");
        insertVat(COUNTRY, 2500);

        JsonNode previousOne = body(quote(2, null).expectStatus().isOk());
        JsonNode order = body(checkout(orderOf(2), null).expectStatus().isCreated());

        assertThat(previousOne.get("saleTax").get("mode").asText()).isEqualTo("INCLUDED");
        assertThat(previousOne.get("taxFormatted").asText()).as("la app publicada no pinta la línea").isEmpty();
        assertThat(textCents(previousOne.get("subtotalFormatted").asText())).isEqualTo(cents(order, "subtotal"));
        assertThat(textCents(previousOne.get("totalFormatted").asText())).isEqualTo(cents(order, "total"));
    }

    @Test
    @DisplayName("una tasa de impuesto a cero no añade nada al total")
    void aZeroRateAddsNothing() {
        insertVat(COUNTRY, 0);

        JsonNode order = body(checkout(orderOf(1), null).expectStatus().isCreated());

        assertThat(cents(order, "tax")).isZero();
        assertThat(cents(order, "total")).isEqualTo(UNIT_CENTS + SHIPPING_CENTS);
    }

    /* ==================================================================================
     *  E · Cupones y promociones: gana el MAYOR, nunca la suma
     * ================================================================================== */

    @Test
    @DisplayName("un cupón inexistente no descuenta, no rompe el pedido y se explica en la vista previa")
    void nonexistentCouponNeitherDiscountsNorBreaks() {
        JsonNode previousOne = body(quote(2, "NO-EXISTE-9999").expectStatus().isOk());
        assertThat(previousOne.get("couponError").asText()).isEqualTo("Ese código no existe.");
        assertThat(previousOne.get("discountCents").asInt()).isZero();

        JsonNode order = body(checkout(orderOf(2, "NO-EXISTE-9999"), null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón caducado no descuenta y el pedido se cobra íntegro")
    void expiredCouponDoesNotDiscount() {
        insertCoupon("CADUCADO", "20", null, Instant.now().minus(30, ChronoUnit.DAYS),
                Instant.now().minus(1, ChronoUnit.DAYS), true, null, 0, null);

        JsonNode previousOne = body(quote(2, "CADUCADO").expectStatus().isOk());
        assertThat(previousOne.get("couponError").asText()).isEqualTo("Ese cupón ha caducado.");

        JsonNode order = body(checkout(orderOf(2, "CADUCADO"), null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón que todavía no ha empezado no descuenta")
    void couponNotYetStartedDoesNotDiscount() {
        insertCoupon("FUTURO", "20", null, Instant.now().plus(1, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS), true, null, 0, null);

        assertThat(body(quote(2, "FUTURO").expectStatus().isOk()).get("couponError").asText())
                .isEqualTo("Ese cupón todavía no ha empezado.");
        assertThat(cents(body(checkout(orderOf(2, "FUTURO"), null).expectStatus().isCreated()), "total"))
                .isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón desactivado no descuenta aunque esté dentro de su vigencia")
    void disabledCouponDoesNotDiscount() {
        insertCoupon("APAGADO", "20", null, null, null, false, null, 0, null);

        assertThat(body(quote(2, "APAGADO").expectStatus().isOk()).get("couponError").asText())
                .isEqualTo("Ese cupón ya no está disponible.");
        assertThat(cents(body(checkout(orderOf(2, "APAGADO"), null).expectStatus().isCreated()), "total"))
                .isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón agotado (usos consumidos) no descuenta")
    void exhaustedCouponDoesNotDiscount() {
        insertCoupon("AGOTADO", "20", null, null, null, true, 3, 3, null);

        assertThat(body(quote(2, "AGOTADO").expectStatus().isOk()).get("couponError").asText())
                .isEqualTo("Ese cupón se ha agotado.");
        assertThat(cents(body(checkout(orderOf(2, "AGOTADO"), null).expectStatus().isCreated()), "total"))
                .isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("con un uso todavía libre el cupón sí descuenta: el borde de «agotado» es el uso número N")
    void couponWithOneUseLeftDoesDiscount() {
        addMarginSoThereIsRoomToDiscount();
        insertCoupon("CASI", "20", null, null, null, true, 3, 2, null);

        JsonNode order = body(checkout(orderOf(2, "CASI"), null).expectStatus().isCreated());

        // 20% de 2000 = 400.
        assertThat(cents(order, "discount")).isEqualTo(400);
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS - 400 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("el pedido mínimo del cupón es un «menor que»: con el importe EXACTO el cupón vale")
    void couponMinimumOrderIsMetAtTheExactValue() {
        addMarginSoThereIsRoomToDiscount();
        insertCoupon("MINIMO", "10", null, null, null, true, null, 0, 2000);

        // Subtotal exactamente 2000 = el mínimo → el cupón entra (la comprobación es subtotal < mínimo).
        JsonNode exact = body(checkout(orderOf(2, "MINIMO"), null).expectStatus().isCreated());
        assertThat(cents(exact, "discount")).isEqualTo(200);
        assertThat(cents(exact, "total")).isEqualTo(2000 - 200 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("por debajo del pedido mínimo el cupón no descuenta y el total queda intacto")
    void belowTheMinimumOrderTheCouponDoesNotDiscount() {
        insertCoupon("MINIMO", "10", null, null, null, true, null, 0, 2000);

        assertThat(body(quote(1, "MINIMO").expectStatus().isOk()).get("couponError").asText())
                .contains("pedido mínimo");
        JsonNode order = body(checkout(orderOf(1, "MINIMO"), null).expectStatus().isCreated());
        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total")).isEqualTo(UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("promoción automática y cupón a la vez: gana EL MAYOR y nunca se suman")
    void promotionAndCouponTogetherTheLargerWinsNeverTheSum() {
        // Tarifa 15,00 $, de la que la mitad es margen tras el ayudante. Una campaña de 20 PUNTOS de
        // margen descuenta 1,50 $ —lo mismo que un cupón del 10 %—, así que el subtotal queda en 13,50.
        productId = insertProduct(BASE_PRICE, "5.0000");
        addMarginSoThereIsRoomToDiscount();
        insertAutomaticDiscount("Rebaja de temporada", "20");
        insertCoupon("MEJOR30", "30", null, null, null, true, null, 0, null);

        JsonNode order = body(checkout(orderOf(1, "MEJOR30"), null).expectStatus().isCreated());

        // Tarifa 1500, rebaja automática ya aplicada en la línea (subtotal 1350, o sea 150 de rebaja).
        // El cupón vale 30% de 1500 = 450: gana, y solo se cobra la DIFERENCIA (450 − 150 = 300).
        assertThat(cents(order, "subtotal")).isEqualTo(1350);
        assertThat(cents(order, "discount")).isEqualTo(300);
        assertThat(cents(order, "total")).as("1350 − 300 + 500 de envío = 1550").isEqualTo(1550);
        assertThat(cents(order, "total"))
                .as("sumar los dos descuentos daría 1400: eso es exactamente lo que la regla prohíbe")
                .isNotEqualTo(1400);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - 1550);
    }

    @Test
    @DisplayName("un cupón que EMPATA con la rebaja automática no se aplica (el borde exacto del «mayor que»)")
    void couponTyingWithTheDiscountIsNotApplied() {
        productId = insertProduct(BASE_PRICE, "5.0000");
        addMarginSoThereIsRoomToDiscount();
        insertAutomaticDiscount("Rebaja de temporada", "20");
        insertCoupon("EMPATE10", "10", null, null, null, true, null, 0, null);

        JsonNode previousOne = body(quote(1, "EMPATE10").expectStatus().isOk());
        assertThat(previousOne.get("couponError").asText()).isEqualTo("Ya tienes un descuento mejor aplicado.");

        JsonNode order = body(checkout(orderOf(1, "EMPATE10"), null).expectStatus().isCreated());
        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total")).isEqualTo(1350 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un punto por encima del empate el cupón sí gana, y solo por la diferencia")
    void onePointAboveTheTieTheCouponWins() {
        productId = insertProduct(BASE_PRICE, "5.0000");
        addMarginSoThereIsRoomToDiscount();
        insertAutomaticDiscount("Rebaja de temporada", "20");
        insertCoupon("APENAS11", "11", null, null, null, true, null, 0, null);

        JsonNode order = body(checkout(orderOf(1, "APENAS11"), null).expectStatus().isCreated());

        // 11% de 1500 = 165 (se trunca), menos los 150 ya rebajados = 15 de diferencia.
        assertThat(cents(order, "discount")).isEqualTo(15);
        assertThat(cents(order, "total")).isEqualTo(1350 - 15 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón peor que la rebaja que ya tenía el producto no se aplica ni empeora el precio")
    void couponWorseThanTheDiscountIsNotApplied() {
        productId = insertProduct(BASE_PRICE, "5.0000");
        addMarginSoThereIsRoomToDiscount();
        insertAutomaticDiscount("Rebaja de temporada", "20");
        insertCoupon("PEOR5", "5", null, null, null, true, null, 0, null);

        JsonNode order = body(checkout(orderOf(1, "PEOR5"), null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total"))
                .as("el cliente conserva su rebaja del 10%: canjear un código nunca puede salirle caro")
                .isEqualTo(1350 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("el descuento no baja del precio base: una rebaja del 50% se recorta al suelo")
    void discountDoesNotGoBelowBasePrice() {
        // Tarifa 15,00 $, de la que la mitad es margen tras el ayudante: coste 5,00 + porte 2,50,
        // ambos por el factor 2. El SUELO es lo que se paga al proveedor —5,00 + 2,50 = 7,50 $—, no
        // la base con margen: desde el 27-sep-2026 el suelo protege el desembolso, que es lo que de
        // verdad no se puede perder.
        productId = insertProduct(BASE_PRICE, "5.0000");
        addMarginSoThereIsRoomToDiscount();
        insertAutomaticDiscount("Liquidación agresiva", "50");

        JsonNode order = body(checkout(orderOf(1), null).expectStatus().isCreated());

        // 50 puntos sobre un margen de 100 lo dejan en 50: (5,00 + 2,50) × 1,5 = 11,25 $. La campaña
        // muerde el MARGEN, y el suelo está más abajo: nunca llega al desembolso al proveedor.
        assertThat(cents(order, "subtotal")).isEqualTo(1125);
        assertThat(cents(order, "subtotal")).as("por mucho que se rebaje, nunca baja de lo que se paga al proveedor")
                .isGreaterThan(750);
        assertThat(cents(order, "total")).isEqualTo(1125 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón de importe fijo enorme no deja el subtotal en negativo: se topa al importe alcanzable")
    void fixedAmountCouponDoesNotMakeSubtotalNegative() {
        addMarginSoThereIsRoomToDiscount();
        insertCoupon("REGALO", null, 999_999, null, null, true, null, 0, null);

        JsonNode order = body(checkout(orderOf(2, "REGALO"), null).expectStatus().isCreated());

        // El tope es el MARGEN de la línea, no el subtotal: un cupón no puede llevarse lo que se paga
        // al proveedor. Son 5,00 $ de ganancia por unidad, 10,00 por las dos.
        assertThat(cents(order, "discount")).isEqualTo(1000);
        assertThat(cents(order, "total")).as("quedan los 10,00 del proveedor más el envío: el cupón no los puede tocar")
                .isEqualTo(2 * UNIT_CENTS - 1000 + SHIPPING_CENTS);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - (2 * UNIT_CENTS - 1000 + SHIPPING_CENTS));
    }

    @Test
    @DisplayName("un cupón de importe fijo descuenta ese importe exacto, ni más ni menos")
    void fixedAmountCouponDiscountsTheExactAmount() {
        addMarginSoThereIsRoomToDiscount();
        insertCoupon("MENOS7", null, 700, null, null, true, null, 0, null);

        JsonNode order = body(checkout(orderOf(2, "MENOS7"), null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).isEqualTo(700);
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS - 700 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un cupón en minúsculas es el mismo cupón: el código no distingue mayúsculas")
    void couponCodeIsCaseInsensitive() {
        addMarginSoThereIsRoomToDiscount();
        insertCoupon("VERANO25", "20", null, null, null, true, null, 0, null);

        JsonNode order = body(checkout(orderOf(2, "verano25"), null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).isEqualTo(400);
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS - 400 + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("un código de cupón vacío se trata como «sin cupón», no como cupón inválido")
    void emptyCouponIsTreatedAsNoCoupon() {
        String bodyWithEmptyCoupon = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","couponCode":"",
                 "items":[{"productId":"%s","quantity":2}]}
                """.formatted(addressId, productId);

        JsonNode order = body(checkout(bodyWithEmptyCoupon, null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).isZero();
        assertThat(cents(order, "total")).isEqualTo(2 * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("el impuesto se calcula DESPUÉS del descuento del cupón, no sobre el precio sin rebajar")
    void taxIsComputedOnTheDiscountedSubtotal() {
        addMarginSoThereIsRoomToDiscount();
        insertVat(COUNTRY, 2000);
        insertCoupon("MENOS10", null, 1000, null, null, true, null, 0, null);

        // El cupón de importe fijo se entiende con el IVA dentro: 10,00 $ para quien lo usa, 8,33 de base.
        // Base imponible 2000 − 833 + 500 = 1667; total 2400 − 1000 + 600 = 2000; el IVA es la diferencia, 333.
        JsonNode order = body(checkout(orderOf(2, "MENOS10"), null).expectStatus().isCreated());

        assertThat(cents(order, "discount")).as("descuenta los 10,00 que promete").isEqualTo(1000);
        assertThat(savedTax(order)).isEqualTo(333);
        assertThat(cents(order, "total")).isEqualTo(2000);
    }

    /* ==================================================================================
     *  F · Cantidades: cero, negativa, desbordante y los bordes del tope
     * ================================================================================== */

    @Test
    @DisplayName("cantidad 0 se rechaza con 400 y no crea pedido ni mueve el saldo")
    void zeroQuantityIsRejected() {
        checkout(orderOf(0), null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("cantidad negativa se rechaza con 400 y no descuenta importe alguno")
    void negativeQuantityIsRejected() {
        checkout(orderOf(-5), null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("cantidad desbordante (2147483647) se rechaza con 400 sin romper el importe")
    void overflowingQuantityIsRejected() {
        checkout(orderOf(Integer.MAX_VALUE), null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("una cantidad que ni siquiera cabe en un entero se rechaza con 400")
    void quantityOutOfIntegerRangeIsRejected() {
        String hugeBody = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","quantity":99999999999999}]}
                """.formatted(addressId, productId);

        checkout(hugeBody, null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("la cantidad máxima permitida (100.000) se acepta y multiplica sin desbordar el importe")
    void maximumQuantityIsAcceptedAndMultipliesCorrectly() {
        JsonNode order = body(checkout(orderOf(MAX_QUANTITY), null).expectStatus().isCreated());

        int expectedSubtotal = MAX_QUANTITY * UNIT_CENTS; // 100.000.000 céntimos = 1.000.000 $
        assertThat(cents(order, "subtotal")).isEqualTo(expectedSubtotal);
        assertThat(cents(order, "total"))
                .as("el producto cabe en un entero: si desbordara, saldría un importe pequeño y se cobraría de menos")
                .isEqualTo(expectedSubtotal + SHIPPING_CENTS);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - (long) (expectedSubtotal + SHIPPING_CENTS));
    }

    @Test
    @DisplayName("una unidad por encima del tope de línea se rechaza con 400")
    void oneUnitAboveTheCapIsRejected() {
        checkout(orderOf(MAX_QUANTITY + 1), null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("una línea sin el campo cantidad se rechaza con 400 (no se asume 1)")
    void lineWithoutQuantityIsRejected() {
        String withoutQuantity = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","items":[{"productId":"%s"}]}
                """.formatted(addressId, productId);

        checkout(withoutQuantity, null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("un carrito vacío se rechaza con 400")
    void emptyCartIsRejected() {
        String empty = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","items":[]}
                """.formatted(addressId);

        checkout(empty, null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("un carrito sin el campo items se rechaza con 400")
    void cartWithoutItemsFieldIsRejected() {
        String withoutItems = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET"}
                """.formatted(addressId);

        checkout(withoutItems, null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("una línea con productId nulo se rechaza con 400")
    void lineWithNullProductIsRejected() {
        String withoutProduct = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":null,"quantity":1}]}
                """.formatted(addressId);

        checkout(withoutProduct, null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("un producto inexistente devuelve 404 y no crea pedido")
    void nonexistentProductReturnsFourHundredAndFour() {
        String otherProduct = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","quantity":1}]}
                """.formatted(addressId, UUID.randomUUID());

        checkout(otherProduct, null).expectStatus().isNotFound();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("el tope de líneas por pedido es 100: exactamente 100 se aceptan y suman bien")
    void aHundredLinesAreAcceptedAndAddUpCorrectly() {
        checkout(multiLineOrder(MAX_LINES), null).expectStatus().isCreated();

        assertThat(totalChargedInDb()).isEqualTo(MAX_LINES * UNIT_CENTS + SHIPPING_CENTS);
    }

    @Test
    @DisplayName("101 líneas se rechazan con 400 y no crean pedido")
    void aHundredAndOneLinesAreRejected() {
        checkout(multiLineOrder(MAX_LINES + 1), null).expectStatus().isBadRequest();

        assertThat(ordersInDb()).isZero();
    }

    /* ==================================================================================
     *  G · Saldo del monedero
     * ================================================================================== */

    @Test
    @DisplayName("saldo insuficiente devuelve 422 y NO deja pedido creado ni cargo alguno")
    void insufficientBalanceReturns422AndCreatesNoOrder() {
        int total = 3 * UNIT_CENTS + SHIPPING_CENTS;
        setBalance(total - 1);

        checkout(orderOf(3), null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).as("un pedido que no se ha podido cobrar no puede quedar creado").isZero();
        assertThat(balanceInDb()).isEqualTo(total - 1L);
        assertThat(walletCharges()).isZero();
    }

    @Test
    @DisplayName("con el saldo EXACTAMENTE igual al total el pedido sí se cobra y el monedero queda a cero")
    void balanceExactlyEqualToTotalDoesCharge() {
        int total = 3 * UNIT_CENTS + SHIPPING_CENTS;
        setBalance(total);

        JsonNode order = body(checkout(orderOf(3), null).expectStatus().isCreated());

        assertThat(cents(order, "total")).isEqualTo(total);
        assertThat(balanceInDb()).as("el borde es «menor que», no «menor o igual»").isZero();
    }

    @Test
    @DisplayName("con el saldo a cero el checkout se rechaza con 422")
    void zeroBalanceIsRejected() {
        setBalance(0);

        checkout(orderOf(1), null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("un segundo pedido que ya no cabe en el saldo restante se rechaza y no deja el saldo negativo")
    void secondOrderThatDoesNotFitIsRejected() {
        int total = UNIT_CENTS + SHIPPING_CENTS;
        setBalance(total);

        checkout(orderOf(1), null).expectStatus().isCreated();
        checkout(orderOf(1), null).expectStatus().isEqualTo(422);

        assertThat(balanceInDb()).isZero();
        assertThat(ordersInDb()).as("el segundo pedido revierte entero").isEqualTo(1);
        assertThat(walletCharges()).isEqualTo(total);
    }

    @Test
    @DisplayName("sin monedero abierto el checkout no cobra nada: 404 y ningún pedido")
    void withoutWalletNothingIsCharged() {
        jdbcTemplate.update("DELETE FROM wallet WHERE user_id = ?", userId);

        checkout(orderOf(1), null).expectStatus().isNotFound();

        assertThat(ordersInDb()).isZero();
    }

    /* ==================================================================================
     *  H · Idempotencia
     * ================================================================================== */

    @Test
    @DisplayName("la misma clave de idempotencia dos veces deja UN solo pedido y UN solo cobro")
    void sameIdempotencyKeyOneOrderAndOneCharge() {
        int total = 3 * UNIT_CENTS + SHIPPING_CENTS;
        String key = "cert-idem-" + UUID.randomUUID();

        JsonNode first = body(checkout(orderOf(3), key).expectStatus().isCreated());
        JsonNode second = body(checkout(orderOf(3), key).expectStatus().isCreated());

        assertThat(second.get("id").asText()).isEqualTo(first.get("id").asText());
        assertThat(ordersInDb()).isEqualTo(1);
        assertThat(cents(second, "total")).isEqualTo(total);
        assertThat(walletCharges()).as("el reintento no puede cobrar dos veces").isEqualTo(total);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - total);
    }

    @Test
    @DisplayName("reenviar la misma clave cinco veces sigue dejando un solo pedido y un solo cobro")
    void resendingTheSameKeyFiveTimesDoesNotDuplicate() {
        int total = UNIT_CENTS + SHIPPING_CENTS;
        String key = "cert-idem-" + UUID.randomUUID();

        for (int i = 0; i < 5; i++) {
            checkout(orderOf(1), key).expectStatus().isCreated();
        }

        assertThat(ordersInDb()).isEqualTo(1);
        assertThat(walletCharges()).isEqualTo(total);
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE - total);
    }

    @Test
    @DisplayName("claves de idempotencia distintas son pedidos distintos y se cobran los dos (pagados con saldo no se sustituyen)")
    void differentKeysCreateTwoOrders() {
        int total = UNIT_CENTS + SHIPPING_CENTS;

        JsonNode first = body(checkout(orderOf(1), "clave-a").expectStatus().isCreated());
        JsonNode second = body(checkout(orderOf(1), "clave-b").expectStatus().isCreated());

        assertThat(second.get("id").asText()).isNotEqualTo(first.get("id").asText());
        assertThat(ordersInDb()).isEqualTo(2);
        assertThat(walletCharges()).isEqualTo(2L * total);
    }

    @Test
    @DisplayName("con tarjeta, un pedido nuevo CANCELA el anterior sin pagar (y su cobro en curso) y deja uno solo")
    void withCardTheNewOrderReplacesThePreviousUnpaidOne() {
        // PRO, 18-dic-2026: cuatro intentos de la misma cesta dejaron cuatro pedidos en customer_order.
        JsonNode first = body(checkout(cardOrder(1), "clave-a").expectStatus().isCreated());
        UUID firstId = UUID.fromString(first.get("id").asText());
        startCardPayment(firstId);

        JsonNode second = body(checkout(cardOrder(1), "clave-b").expectStatus().isCreated());

        assertThat(orderStatus(firstId)).isEqualTo("CANCELLED");
        assertThat(orderNotes(firstId)).contains("Sustituido por " + second.get("orderNumber").asText());
        assertThat(orderStatus(UUID.fromString(second.get("id").asText()))).isEqualTo("PENDING");
        assertThat(paymentStatuses(firstId)).as("el cobro en curso del sustituido se anula")
                .containsExactly("CANCELLED");
        assertThat(walletCharges()).as("ni el sustituido ni el nuevo tocan el monedero").isZero();
        assertThat(ordersInDb()).isEqualTo(2);
    }

    @Test
    @DisplayName("reenviar la MISMA clave con tarjeta reutiliza el pedido y no cancela nada")
    void withCardTheSameKeyReplacesNothing() {
        JsonNode first = body(checkout(cardOrder(1), "clave-a").expectStatus().isCreated());
        JsonNode again = body(checkout(cardOrder(1), "clave-a").expectStatus().isCreated());

        assertThat(again.get("id").asText()).isEqualTo(first.get("id").asText());
        assertThat(orderStatus(UUID.fromString(first.get("id").asText()))).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("un cobro tardío sobre el pedido sustituido se reembolsa solo: ni pagado, ni compra al proveedor")
    void aLateChargeOnTheReplacedOrderIsRefunded() {
        JsonNode first = body(checkout(cardOrder(1), "clave-a").expectStatus().isCreated());
        UUID firstId = UUID.fromString(first.get("id").asText());
        UUID payment = startCardPayment(firstId);
        checkout(cardOrder(1), "clave-b").expectStatus().isCreated();

        // Llega la confirmación del pago que ya se había anulado.
        client.post().uri(CHECKOUT.replace("/checkout", "") + "/" + firstId + "/payments/" + payment + "/confirm-mock")
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus().isOk();

        assertThat(orderStatus(firstId)).as("el pedido cerrado no vuelve a PAID").isEqualTo("CANCELLED");
        assertThat(paymentStatuses(firstId)).containsExactly("REFUNDED");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM supplier_purchase", Integer.class)).isZero();
    }

    @Test
    @DisplayName("«Mis pedidos» no enseña los intentos que nunca se cobraron (sí el pagado con saldo)")
    void myOrdersHidesNeverChargedOnes() {
        checkout(cardOrder(1), "clave-a").expectStatus().isCreated();
        checkout(cardOrder(1), "clave-b").expectStatus().isCreated(); // a queda CANCELLED, b PENDING
        JsonNode paid = body(checkout(orderOf(1), "clave-c").expectStatus().isCreated());

        JsonNode list = body(client.get().uri("/api/me/orders").header(HttpHeaders.AUTHORIZATION, bearer(token))
                .exchange().expectStatus().isOk());

        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("id").asText()).isEqualTo(paid.get("id").asText());
    }

    @Test
    @DisplayName("la caducidad cancela los sin pagar de más de 24 h y respeta los recientes y los pagados")
    void expiryCancelsOnlyOldUnpaidOrders() {
        // El pagado primero: un checkout nuevo del mismo comprador sustituiría al sin pagar anterior.
        UUID paid = UUID
                .fromString(body(checkout(orderOf(1), "clave-p").expectStatus().isCreated()).get("id").asText());
        UUID oldOne = UUID
                .fromString(body(checkout(cardOrder(1), "clave-a").expectStatus().isCreated()).get("id").asText());
        startCardPayment(oldOne);
        // Los demás usuarios no se sustituyen entre sí: el reciente es de OTRO comprador.
        UUID otherUser = UUID.randomUUID();
        String otherUserToken = jwt.userToken(otherUser, "otro@nx036.local", "USER");
        insertUser(otherUser, "otro@nx036.local");
        creditWallet(otherUser, AMPLE_BALANCE);
        UUID otherAddress = createAddress(COUNTRY, otherUserToken);
        String otherBody = "{\"shippingAddressId\":\"" + otherAddress
                + "\",\"paymentMethod\":\"CARD\",\"items\":[{\"productId\":\"" + productId + "\",\"quantity\":1}]}";
        UUID recent = UUID.fromString(
                body(checkoutAs(otherUserToken, otherBody, "clave-r").expectStatus().isCreated()).get("id").asText());
        age(oldOne);
        age(paid); // un PAID de hace 25 h NO caduca

        int cancelled = expiry.expireUnpaid();

        assertThat(cancelled).isEqualTo(1);
        assertThat(orderStatus(oldOne)).isEqualTo("CANCELLED");
        assertThat(orderNotes(oldOne)).contains("Caducado sin pago");
        assertThat(paymentStatuses(oldOne)).containsExactly("CANCELLED");
        assertThat(orderStatus(recent)).isEqualTo("PENDING");
        assertThat(orderStatus(paid)).isEqualTo("PAID");
        assertThat(expiry.expireUnpaid()).as("idempotente: la segunda pasada no encuentra nada").isZero();
    }

    @Test
    @DisplayName("la caducidad no toca un pedido con un pago USDT en curso")
    void expiryDoesNotTouchAnOrderWithUsdtPaymentInProgress() {
        UUID id = UUID
                .fromString(body(checkout(cardOrder(1), "clave-a").expectStatus().isCreated()).get("id").asText());
        jdbcTemplate.update("UPDATE customer_order SET status = 'AWAITING_PAYMENT' WHERE id = ?", id);
        jdbcTemplate.update(
                "INSERT INTO payment (id, user_id, wallet_id, order_id, purpose, method, status, amount_usd_cents,"
                        + " settlement_currency, created_at, updated_at) SELECT gen_random_uuid(), ?, w.id, ?,"
                        + " 'ORDER_PAYMENT', 'USDT', 'REQUIRES_ACTION', 100, 'USDT', now(), now() FROM wallet w WHERE w.user_id = ?",
                userId, id, userId);
        age(id);

        assertThat(expiry.expireUnpaid()).isZero();

        assertThat(orderStatus(id)).isEqualTo("AWAITING_PAYMENT");
    }

    @Test
    @DisplayName("sin clave de idempotencia cada llamada es un pedido nuevo y se cobra cada uno")
    void withoutKeyEveryCallIsAnOrder() {
        int total = UNIT_CENTS + SHIPPING_CENTS;

        checkout(orderOf(1), null).expectStatus().isCreated();
        checkout(orderOf(1), null).expectStatus().isCreated();

        assertThat(ordersInDb()).isEqualTo(2);
        assertThat(walletCharges()).isEqualTo(2L * total);
    }

    @Test
    @DisplayName("sin clave de idempotencia no hay reutilización: dos llamadas, dos pedidos")
    void withoutKeyThereIsNoReuse() {
        // El caso "clave EN BLANCO" no se puede ejercitar por HTTP: un valor de cabecera vacío o de solo
        // espacios lo rechaza el propio cliente antes de enviarlo (HTTP no admite espacios al principio ni
        // al final del valor), así que la petición ni sale. La comprobación de blank en el servidor queda
        // como defensa en profundidad, para llamadas que no vengan por la red. Lo que SÍ es alcanzable, y
        // es lo que de verdad usa un cliente, es no mandar la cabecera: aquí se comprueba que entonces
        // cada llamada crea su propio pedido.
        checkout(orderOf(1), null).expectStatus().isCreated();
        checkout(orderOf(1), null).expectStatus().isCreated();

        assertThat(ordersInDb()).isEqualTo(2);
    }

    @Test
    @DisplayName("la clave de idempotencia es de cada usuario: la de otro no le devuelve su pedido")
    void idempotencyKeyDoesNotCrossBetweenUsers() {
        String key = "clave-compartida";
        JsonNode mine = body(checkout(orderOf(1), key).expectStatus().isCreated());

        UUID otherId = UUID.randomUUID();
        String anotherToken = jwt.userToken(otherId, "otro@nx036.local", "USER");
        insertUser(otherId, "otro@nx036.local");
        creditWallet(otherId, AMPLE_BALANCE);
        UUID anotherAddress = createAddress(COUNTRY, anotherToken);

        String otherBody = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","quantity":1}]}
                """.formatted(anotherAddress, productId);
        JsonNode itsOwn = body(checkoutAs(anotherToken, otherBody, key).expectStatus().isCreated());

        assertThat(itsOwn.get("id").asText()).isNotEqualTo(mine.get("id").asText());
        assertThat(ordersInDb()).isEqualTo(2);
    }

    /* ==================================================================================
     *  I · Dirección y destino
     * ================================================================================== */

    @Test
    @DisplayName("un destino sin cobertura de transporte se rechaza con 422 antes de cobrar")
    void destinationWithoutCoverageIsRejected() {
        UUID franceAddress = createAddress(COUNTRY_WITHOUT_COVERAGE);
        String franceBody = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","quantity":1}]}
                """.formatted(franceAddress, productId);

        checkoutAs(token, franceBody, null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("sin dirección de envío el checkout se rechaza con 422")
    void withoutShippingAddressItIsRejected() {
        String withoutAddress = """
                {"paymentMethod":"WALLET","items":[{"productId":"%s","quantity":1}]}
                """.formatted(productId);

        checkout(withoutAddress, null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("una dirección inexistente devuelve 404")
    void nonexistentAddressReturnsFourHundredAndFour() {
        String anotherAddress = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","quantity":1}]}
                """.formatted(UUID.randomUUID(), productId);

        checkout(anotherAddress, null).expectStatus().isNotFound();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("la dirección de OTRO usuario devuelve 404, no 403: no se confirma que exista")
    void anotherUsersAddressReturnsFourHundredAndFour() {
        UUID otherId = UUID.randomUUID();
        String anotherToken = jwt.userToken(otherId, "ajeno@nx036.local", "USER");
        insertUser(otherId, "ajeno@nx036.local");
        UUID foreignAddress = createAddress(COUNTRY, anotherToken);

        String withForeignAddress = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","quantity":1}]}
                """.formatted(foreignAddress, productId);

        checkout(withForeignAddress, null).expectStatus().isNotFound();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    /* ==================================================================================
     *  J · Producto no vendible
     * ================================================================================== */

    @Test
    @DisplayName("un producto pausado no se puede comprar aunque siga en el carrito: 422")
    void pausedProductCannotBeBought() {
        jdbcTemplate.update("UPDATE product SET status = 'PAUSED' WHERE id = ?", productId);

        checkout(orderOf(1), null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("un producto archivado tampoco se puede comprar: 422")
    void archivedProductCannotBeBought() {
        jdbcTemplate.update("UPDATE product SET status = 'ARCHIVED' WHERE id = ?", productId);

        checkout(orderOf(1), null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("un producto sin precio no se puede cobrar: 422 y sin pedido")
    void productWithoutPriceCannotBeCharged() {
        jdbcTemplate.update("UPDATE product SET base_price = NULL WHERE id = ?", productId);

        checkout(orderOf(1), null).expectStatus().isEqualTo(422);

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("una variante inexistente devuelve 404 sin crear pedido")
    void nonexistentVariantReturnsFourHundredAndFour() {
        String withBrokenVariant = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","variantId":"%s","quantity":1}]}
                """.formatted(addressId, productId, UUID.randomUUID());

        checkout(withBrokenVariant, null).expectStatus().isNotFound();

        assertThat(ordersInDb()).isZero();
    }

    @Test
    @DisplayName("con variante, el precio que se cobra es el de LA VARIANTE, no el del producto")
    void variantPricePrevails() {
        UUID variantId = insertVariant(productId, "20.0000");

        String withVariant = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET",
                 "items":[{"productId":"%s","variantId":"%s","quantity":2}]}
                """.formatted(addressId, productId, variantId);

        JsonNode order = body(checkoutAs(token, withVariant, null).expectStatus().isCreated());

        assertThat(cents(order, "subtotal")).isEqualTo(2 * 2000);
        assertThat(cents(order, "total")).isEqualTo(2 * 2000 + SHIPPING_CENTS);
    }

    /* ==================================================================================
     *  K · Autorización
     * ================================================================================== */

    @Test
    @DisplayName("el checkout sin token devuelve 401 y no toca nada")
    void checkoutWithoutTokenReturns401() {
        client.post().uri(CHECKOUT).contentType(MediaType.APPLICATION_JSON).bodyValue(orderOf(1)).exchange()
                .expectStatus().isUnauthorized();

        assertThat(ordersInDb()).isZero();
        assertThat(balanceInDb()).isEqualTo(AMPLE_BALANCE);
    }

    @Test
    @DisplayName("el pedido de otro usuario no se puede leer: 404, sin filtrar que existe")
    void anotherUsersOrderIsNotVisible() {
        JsonNode mine = body(checkout(orderOf(1), null).expectStatus().isCreated());

        UUID otherId = UUID.randomUUID();
        String anotherToken = jwt.userToken(otherId, "curioso@nx036.local", "USER");
        insertUser(otherId, "curioso@nx036.local");

        client.get().uri(MY_ORDERS + "/" + mine.get("id").asText())
                .header(HttpHeaders.AUTHORIZATION, bearer(anotherToken)).exchange().expectStatus().isNotFound();
    }

    @Test
    @DisplayName("el detalle del propio pedido devuelve los mismos importes que la respuesta del checkout")
    void orderDetailReturnsTheSameAmounts() {
        JsonNode created = body(checkout(orderOf(3), null).expectStatus().isCreated());

        JsonNode detail = body(client.get().uri(MY_ORDERS + "/" + created.get("id").asText())
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus().isOk());

        assertThat(cents(detail, "subtotal")).isEqualTo(cents(created, "subtotal"));
        assertThat(cents(detail, "shipping")).isEqualTo(cents(created, "shipping"));
        assertThat(cents(detail, "tax")).isEqualTo(cents(created, "tax"));
        assertThat(cents(detail, "discount")).isEqualTo(cents(created, "discount"));
        assertThat(cents(detail, "total")).isEqualTo(cents(created, "total"));
    }

    /* ==================================================================================
     *  L · La cesta se vacía al quedar el pedido PAGADO (y solo entonces)
     * ================================================================================== */

    /**
     * Con saldo el cobro es inmediato: el pedido nace PAGADO y lo comprado desaparece de la cesta sin que
     * el cliente tenga que limpiarla por su cuenta (si lo hiciera él, un cierre de pestaña entre el cobro
     * y la limpieza dejaría la compra repetida en la cesta de todos sus dispositivos).
     */
    @Test
    @DisplayName("pagando con saldo, la cesta del servidor queda vacía tras el pedido")
    void payingWithBalanceTheCartEndsUpEmpty() {
        putInTheCart(productId, 3);
        assertThat(linesInTheCart()).hasSize(1);

        JsonNode order = body(checkout(orderOf(3), null).expectStatus().isCreated());

        assertThat(order.get("status").asText()).isEqualTo("PAID");
        assertThat(linesInTheCart()).as("lo comprado ya no está en la cesta").isEmpty();
        assertThat(cartLinesInDb()).isZero();
    }

    /**
     * El caso que obliga a esperar al PAGADO: con tarjeta el pedido nace PENDIENTE y el dinero se cobra
     * fuera —puede no llegar nunca—. Vaciar aquí dejaría a la persona sin pedido y sin cesta.
     */
    @Test
    @DisplayName("con pago externo el pedido nace PENDIENTE y la cesta sigue intacta")
    void withExternalPaymentTheCartStaysIntact() {
        putInTheCart(productId, 2);

        String withCard = """
                {"shippingAddressId":"%s","paymentMethod":"CARD",
                 "items":[{"productId":"%s","quantity":2}]}
                """.formatted(addressId, productId);
        JsonNode order = body(checkout(withCard, null).expectStatus().isCreated());

        assertThat(order.get("status").asText()).isEqualTo("PENDING");
        assertThat(linesInTheCart()).as("el dinero aún no ha llegado: la cesta no se toca").hasSize(1);
        assertThat(balanceInDb()).as("con tarjeta el monedero no se toca").isEqualTo(AMPLE_BALANCE);
    }

    /** Quien tramita solo una parte de su cesta conserva el resto: se quita lo comprado, nada más. */
    @Test
    @DisplayName("comprando una sola línea, la otra sobrevive en la cesta")
    void buyingOneLineTheOtherSurvives() {
        UUID otherProduct = insertProduct(BASE_PRICE, "0");
        putInTheCart(productId, 1);
        putInTheCart(otherProduct, 1);
        assertThat(linesInTheCart()).hasSize(2);

        body(checkout(orderOf(1), null).expectStatus().isCreated());

        List<Map<String, Object>> cart = linesInTheCart();
        assertThat(cart).hasSize(1);
        assertThat(cart.get(0)).containsEntry("productId", otherProduct.toString());
    }

    /* ==================================================================================
     *  Utilidades de la prueba
     * ================================================================================== */

    /** Sube una línea a la cesta del servidor tal como lo haría la web o la app. */
    private void putInTheCart(UUID product, int quantity) {
        String line = """
                {"productId":"%s","variantId":null,"sku":"SKU-1","slug":"producto","title":"Producto",
                 "image":"https://cdn.local/p.jpg","variantLabel":null,"unitPriceSource":10.00,
                 "sourceCurrency":"USD","quantity":%d,"moq":1,"unitPriceDisplay":10.00,
                 "displayCurrency":"USD","displaySymbol":"$"}
                """.formatted(product, quantity);
        client.put().uri(CART).header(HttpHeaders.AUTHORIZATION, bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(line).exchange().expectStatus().isOk();
    }

    private List<Map<String, Object>> linesInTheCart() {
        return client.get().uri(CART).header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus().isOk()
                .expectBody(CART_LINES).returnResult().getResponseBody();
    }

    private int cartLinesInDb() {
        Integer total = jdbcTemplate.queryForObject("SELECT count(*) FROM cart_item WHERE user_id = ?", Integer.class,
                userId);
        return total == null ? 0 : total;
    }

    /** Checkout del usuario de la prueba. {@code idem} nulo = sin cabecera de idempotencia. */
    /* ==================================================================================
     *  H · Pedido mínimo por producto (lote mixto)
     * ================================================================================== */

    /**
     * El mínimo se cumple sumando variantes distintas, como el lote mixto de 1688.
     *
     * <p>Dos colores de una unidad cada uno cubren un mínimo de dos: al proveedor solo le importa el
     * total. Exigirlo por variante obligaría a comprar el doble de lo necesario.
     */
    @Test
    @DisplayName("el pedido mínimo se cumple mezclando variantes distintas del mismo producto")
    void minimumIsMetByMixingVariants() {
        UUID batch = insertProductWithMoq("10.00", 2);
        UUID red = insertVariant(batch, "10.00");
        UUID blue = insertVariant(batch, "10.00");
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\","
                + "\"items\":[{\"productId\":\"" + batch + "\",\"variantId\":\"" + red + "\",\"quantity\":1},"
                + "{\"productId\":\"" + batch + "\",\"variantId\":\"" + blue + "\",\"quantity\":1}]}";

        checkout(body, null).expectStatus().isCreated();
    }

    /** Por debajo del mínimo el pedido se rechaza, y antes de mover dinero. */
    @Test
    @DisplayName("por debajo del pedido mínimo el checkout se rechaza sin cobrar")
    void belowTheMinimumIsRejected() {
        UUID batch = insertProductWithMoq("10.00", 3);
        long balanceBefore = balanceInDb();
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\","
                + "\"items\":[{\"productId\":\"" + batch + "\",\"quantity\":2}]}";

        checkout(body, null).expectStatus().is4xxClientError();

        assertThat(balanceInDb()).as("no se cobra un pedido que no llega al mínimo").isEqualTo(balanceBefore);
    }

    /** Justo en el mínimo: el borde exacto se acepta. */
    @Test
    @DisplayName("justo en el pedido mínimo el checkout pasa")
    void exactlyAtTheMinimumIsAccepted() {
        UUID batch = insertProductWithMoq("10.00", 3);
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\","
                + "\"items\":[{\"productId\":\"" + batch + "\",\"quantity\":3}]}";

        checkout(body, null).expectStatus().isCreated();
    }

    /**
     * El mínimo es de cada producto, no del pedido.
     *
     * <p>Dos productos con una unidad cada uno suman dos, pero ninguno llega a su propio mínimo:
     * contar el total del pedido dejaría pasar compras que el proveedor rechaza.
     */
    @Test
    @DisplayName("el mínimo no se comparte entre productos distintos")
    void minimumIsNotSharedBetweenProducts() {
        UUID one = insertProductWithMoq("10.00", 2);
        UUID other = insertProductWithMoq("10.00", 2);
        String body = "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\","
                + "\"items\":[{\"productId\":\"" + one + "\",\"quantity\":1}," + "{\"productId\":\"" + other
                + "\",\"quantity\":1}]}";

        checkout(body, null).expectStatus().is4xxClientError();
    }

    private WebTestClient.ResponseSpec checkout(String body, String idem) {
        return checkoutAs(token, body, idem);
    }

    private WebTestClient.ResponseSpec checkoutAs(String tokenOfWhom, String body, String idem) {
        WebTestClient.RequestBodySpec request = client.post().uri(CHECKOUT)
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenOfWhom)).contentType(MediaType.APPLICATION_JSON);
        // El checkout EXIGE la clave: identifica el intento de compra, no la petición. Sin ella el servidor
        // responde 400 en vez de crear un segundo pedido. Nueva por llamada salvo que la prueba pase la
        // suya, que es como se ejercita el reenvío del mismo intento.
        request = request.header(IDEMPOTENCY_HEADER, idem != null ? idem : UUID.randomUUID().toString());
        return request.bodyValue(body).exchange();
    }

    /** Vista previa del checkout (el resumen que ve el comprador antes de pagar). */
    private WebTestClient.ResponseSpec quote(int quantity, String coupon) {
        String body = """
                {"country":"%s","region":null,"couponCode":%s,
                 "items":[{"productId":"%s","quantity":%d}]}
                """.formatted(COUNTRY, coupon == null ? "null" : "\"" + coupon + "\"", productId, quantity);
        return client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private String orderOf(int quantity) {
        return orderOf(quantity, null);
    }

    private String orderOf(int quantity, String coupon) {
        String couponJson = coupon == null ? "" : ",\"couponCode\":\"" + coupon + "\"";
        return "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\"" + couponJson
                + ",\"items\":[{\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}]}";
    }

    /** Pedido con {@code lines} líneas de una unidad cada una, para tantear el tope de líneas. */
    private String multiLineOrder(int lines) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            if (i > 0) {
                items.append(',');
            }
            items.append("{\"productId\":\"").append(productId).append("\",\"quantity\":1}");
        }
        return "{\"shippingAddressId\":\"" + addressId + "\",\"paymentMethod\":\"WALLET\",\"items\":[" + items + "]}";
    }

    private JsonNode body(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + text, e);
        }
    }

    /** Importe de un campo monetario del pedido (viene en unidades, p. ej. 35.0000), en céntimos. */
    private static int cents(JsonNode node, String field) {
        JsonNode value = node.get(field);
        assertThat(value).as("falta el campo monetario «%s» en la respuesta: %s", field, node).isNotNull();
        return value.decimalValue().movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /**
     * Céntimos de un importe YA formateado por el backend ("$35.00"). Sin fila en {@code currency_rate} el
     * formateador cae al locale en-US, así que el separador de miles es la coma y el decimal el punto.
     */
    private static int textCents(String formatted) {
        String cleaned = formatted.replace(",", "").replaceAll("[^0-9.\\-]", "");
        return new BigDecimal(cleaned).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /* ---------- Siembra del escenario ---------- */

    private void insertUser(UUID id, String email) {
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", id, email);
    }

    /**
     * El saldo se siembra en la tabla: la recarga real exige pasarela de pago y aquí lo que se prueba es
     * el cobro del pedido, no el alta de fondos.
     */
    private void creditWallet(UUID id, long cents) {
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", id, cents);
    }

    private void setBalance(long cents) {
        jdbcTemplate.update("UPDATE wallet SET balance_usd_cents = ?, updated_at = now() WHERE user_id = ?", cents,
                userId);
    }

    /** Cobertura del transportista. Con {@code per_kg_cents = 0} el porte es plano y no depende del peso. */
    private void insertZone(String country, int baseCents) {
        jdbcTemplate.update(
                "INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone,"
                        + " base_cents, per_kg_cents, eta_min_days, eta_max_days, enabled)"
                        + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, 'EU', ?, 0, 5, 10, true)",
                country, country, baseCents);
    }

    /**
     * Producto tarifado en USD para que la conversión de divisa sea la identidad y el número esperado se
     * pueda escribir a mano. {@code shippingCny} es el porte propio del producto (en su moneda, aquí USD):
     * el margen NO se le aplica, así que sirve para separar la BASE —que es el suelo de las rebajas— del
     * precio de tarifa.
     */
    private UUID insertProduct(String basePrice, String shippingCny) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq,"
                        + " base_price, currency, shipping_cny, iva_cny, weight_grams, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'TEST', 'Producto de prueba', 'ACTIVE', 1, ?::numeric,"
                        + " 'USD', ?::numeric, 0, 500, now(), now())",
                id, "producto-" + suffix, "ext-" + suffix, basePrice, shippingCny);
        return id;
    }

    /**
     * Da margen al producto del montaje SIN mover su precio de venta.
     *
     * <p>Lo necesitan las pruebas de cupones y campañas, y solo ellas. Desde el 27-sep-2026 <b>ni un
     * cupón ni una rebaja pueden descontar más que el margen de ganancia</b> —{@code
     * OrderUseCaseImpl.cuponTopadoAlMargen}, misma regla que ya cumplían las campañas—, así que sobre
     * el producto sin margen de esta clase no descuentan NADA y las pruebas afirmaban rebajas
     * imposibles. No era que el cupón estuviera roto: era que no había de dónde rebajar.
     *
     * <p>El apaño conserva la TARIFA intacta: se parten por la mitad el coste y el porte propio y se
     * añade un 100 % de margen, que los multiplica por dos. El precio de venta sale igual que antes
     * —{@code UNIDAD_CENTS}, o 1500 en las pruebas que además dan porte—, así que las 54 referencias
     * a las constantes siguen valiendo. Lo que cambia es que ahora la mitad de ese precio es margen,
     * y un cupón tiene de dónde morder.
     *
     * <p>Hay que llamarlo DESPUÉS de sembrar el producto, no antes: varias pruebas sustituyen el del
     * montaje por uno propio, y la regla de margen caería sobre un coste sin partir — la tarifa se
     * duplicaría y no cuadraría nada.
     *
     * <p>Las otras pruebas de la clase NO lo llaman: su premisa de «sin margen, números desnudos»
     * sigue en pie y es lo que las hace legibles.
     */
    private void addMarginSoThereIsRoomToDiscount() {
        jdbcTemplate.update("UPDATE product SET base_price = base_price / 2, "
                + "shipping_cny = COALESCE(shipping_cny, 0) / 2 WHERE id = ?", productId);
        jdbcTemplate.update("INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, "
                + "position, channel, description) VALUES (gen_random_uuid(), 'GLOBAL', NULL, 'PERCENTAGE', "
                + "100, TRUE, 100, 'STOREFRONT', 'margen para las pruebas de cupones')");
        marginService.invalidateCache();
    }

    /** Como {@link #insertProduct}, pero con pedido mínimo: el producto se vende por lotes. */
    private UUID insertProductWithMoq(String basePrice, int moq) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq,"
                        + " base_price, currency, shipping_cny, iva_cny, weight_grams, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'TEST', 'Producto por lotes', 'ACTIVE', ?, ?::numeric,"
                        + " 'USD', 0, 0, 500, now(), now())",
                id, "lote-" + suffix, "extlote-" + suffix, moq, basePrice);
        return id;
    }

    private UUID insertVariant(UUID product, String price) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, external_id, sku, title, price,"
                        + " stock, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, 'Variante', ?::numeric, 100, true, now(), now())",
                id, product, "var-" + suffix, "SKU-" + suffix, price);
        return id;
    }

    /** El IVA que el pedido guarda, aunque al comprador no se le enseñe como línea. */
    private int savedTax(JsonNode order) {
        return jdbcTemplate.queryForObject("SELECT tax_cents FROM customer_order WHERE id = ?::uuid", Integer.class,
                order.get("id").asText());
    }

    private void insertVat(String country, int rateBps) {
        jdbcTemplate.update(
                "INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active,"
                        + " created_at, updated_at) VALUES (gen_random_uuid(), ?, 'IVA', ?, true, now(), now())",
                country, rateBps);
    }

    /** Rebaja AUTOMÁTICA (sin código): la que se anuncia en el escaparate y compite contra el cupón. */
    private void insertAutomaticDiscount(String name, String percentage) {
        jdbcTemplate.update("INSERT INTO promotion (id, name, code, kind, scope, audience, percent_off, active,"
                + " priority, used_count, created_at)"
                + " VALUES (gen_random_uuid(), ?, NULL, 'SEASONAL', 'ALL', 'BOTH', ?::numeric, true, 0, 0," + " now())",
                name, percentage);
    }

    /**
     * Cupón (con código): solo descuenta si el cliente lo teclea. Uno de {@code porcentaje} o
     * {@code importeCents} debe venir a nulo — la base lo exige con una restricción.
     *
     * <p>Los parámetros van como texto con un cast explícito ({@code ?::numeric}) porque el driver de
     * PostgreSQL no puede deducir el tipo de un parámetro nulo y aborta la sentencia.
     */
    private void insertCoupon(String codeText, String percentage, Integer amountCents, Instant from, Instant until,
            boolean active, Integer maxUses, int usesMade, Integer minimumOrderCents) {
        jdbcTemplate.update(
                "INSERT INTO promotion (id, name, code, kind, scope, audience, percent_off,"
                        + " amount_off_cents, starts_at, ends_at, active, priority, max_uses, used_count,"
                        + " min_order_cents, created_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, 'COUPON', 'ALL', 'BOTH', ?::numeric, ?::integer,"
                        + " ?::timestamptz, ?::timestamptz, ?, 0, ?::integer, ?, ?::integer, now())",
                "Cupón " + codeText, codeText, percentage, asText(amountCents), asText(from), asText(until), active,
                asText(maxUses), usesMade, asText(minimumOrderCents));
    }

    /** Valor como texto para los parámetros con cast, o {@code null} si no hay valor. */
    private static String asText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private UUID createAddress(String country) {
        return createAddress(country, token);
    }

    private UUID createAddress(String country, String tokenOfWhom) {
        String body = """
                {"fullName":"Comprador de prueba","phone":"+34600000000","line1":"Gran Via 1",
                 "city":"Madrid","postalCode":"28013","country":"%s","isDefault":true}
                """.formatted(country);
        JsonNode created = body(client.post().uri(ADDRESSES).header(HttpHeaders.AUTHORIZATION, bearer(tokenOfWhom))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(created.get("id").asText());
    }

    /* ---------- Lecturas directas de la base, para contrastar lo que dice la API ---------- */

    private int ordersInDb() {
        Integer total = jdbcTemplate.queryForObject("SELECT count(*) FROM customer_order", Integer.class);
        return total == null ? 0 : total;
    }

    private int totalChargedInDb() {
        Integer total = jdbcTemplate.queryForObject("SELECT total_cents FROM customer_order", Integer.class);
        return total == null ? 0 : total;
    }

    private long balanceInDb() {
        Long balance = jdbcTemplate.queryForObject("SELECT balance_usd_cents FROM wallet WHERE user_id = ?", Long.class,
                userId);
        return balance == null ? 0L : balance;
    }

    /** Suma de lo DEBITADO al monedero por pagos de pedido (el apunte va en negativo; aquí en positivo). */
    private long walletCharges() {
        Long charged = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(-t.amount_usd_cents), 0) FROM wallet_transaction t"
                        + " JOIN wallet w ON w.id = t.wallet_id" + " WHERE w.user_id = ? AND t.kind = 'PAYMENT'",
                Long.class, userId);
        return charged == null ? 0L : charged;
    }

    /* ---------- Pedidos sin pagar ---------- */

    @Autowired
    private OrderExpiryService expiry;

    private String cardOrder(int quantity) {
        return orderOf(quantity).replace("\"paymentMethod\":\"WALLET\"", "\"paymentMethod\":\"CARD\"");
    }

    /** Arranca el cobro con tarjeta del pedido (queda REQUIRES_ACTION, a la espera de la pasarela). */
    private UUID startCardPayment(UUID order) {
        client.post().uri("/api/me/orders/" + order + "/payment-intent")
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .header(IDEMPOTENCY_HEADER, UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"method\":\"CARD\"}").exchange().expectStatus().is2xxSuccessful();
        return jdbcTemplate.queryForObject("SELECT id FROM payment WHERE order_id = ?", UUID.class, order);
    }

    private String orderStatus(UUID id) {
        return jdbcTemplate.queryForObject("SELECT status FROM customer_order WHERE id = ?", String.class, id);
    }

    private String orderNotes(UUID id) {
        return jdbcTemplate.queryForObject("SELECT notes FROM customer_order WHERE id = ?", String.class, id);
    }

    private List<String> paymentStatuses(UUID order) {
        return jdbcTemplate.queryForList("SELECT status FROM payment WHERE order_id = ? ORDER BY created_at",
                String.class, order);
    }

    /** Lo hace parecer de hace 25 horas: pasado el plazo de caducidad de 24 h. */
    private void age(UUID order) {
        jdbcTemplate.update("UPDATE customer_order SET created_at = now() - interval '25 hours' WHERE id = ?", order);
    }
}
