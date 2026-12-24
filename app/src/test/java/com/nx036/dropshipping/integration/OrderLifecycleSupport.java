package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Escenario compartido por las pruebas del CICLO DE VIDA DEL PEDIDO: siembra un catálogo mínimo y
 * determinista, crea compradores con saldo y ofrece atajos HTTP para las transiciones del pedido.
 *
 * <p><b>Por qué un escenario sembrado a mano y no los datos reales.</b> Todo lo que entra en el importe
 * del pedido —precio, margen, porte, impuesto y despacho de aduana— se fija aquí a valores cerrados para
 * que el total se pueda calcular A MANO y comprobarse al céntimo. Un 200 con el número equivocado es un
 * fallo, y sin números controlados no hay forma de distinguirlo de un acierto.
 *
 * <p><b>Por qué el producto se tarifa en USD y no en CNY.</b> {@code CurrencyRateService} cachea la tabla
 * de divisas al arrancar el contexto y solo la refresca cada cinco minutos, así que una fila insertada
 * por SQL en mitad de la prueba NO se vería y la conversión CNY→USD reventaría. Con la divisa de origen
 * en USD la conversión es la identidad y no toca la caché. Ojo: la columna {@code cost_cny_cents} del
 * pedido sigue llamándose CNY y guarda ese mismo importe — es la base de la comisión del operador.
 *
 * <p>Por el mismo motivo NO se siembra ninguna regla de margen: {@code MarginService} también cachea, y
 * sin regla aplicable el precio de venta es el coste, que es el único valor estable entre pruebas.
 */
abstract class OrderLifecycleSupport extends BaseIntegration {

    @Autowired
    private MarginService marginService;

    @Autowired
    private CurrencyRateService currencies;

    /**
     * Vacía la caché de reglas de margen ANTES de cada prueba.
     *
     * <p>El javadoc de arriba dice que no se siembra ninguna regla «porque MarginService también cachea»,
     * pero no bastaba con no sembrarla: la caché se calienta al ARRANCAR el contexto, antes de que
     * BaseIntegration vacíe las tablas, así que la regla GLOBAL/STOREFRONT que trae Liquibase sobrevivía
     * dentro de la caché al TRUNCATE y seguía aplicando su margen a cada línea. El resultado eran importes
     * marcados donde la prueba esperaba el coste — y lo que fallaba era justo lo que compara importes
     * absolutos. CheckoutFlowIT ya caía en esta trampa y la resuelve igual.
     */
    @BeforeEach
    void clearMarginCache() {
        marginService.invalidateCache();
        refreshCurrencies();
    }

    /**
     * Repone las divisas que necesita cualquier pedido, sin depender de qué prueba corrió antes.
     *
     * <p>{@code cleanAllTables()} vacía también {@code currency_rate}, así que cada prueba tiene que
     * sembrar las suyas. Sin esto, el derecho fijo de la Unión —tres euros por partida— no encuentra la
     * tasa del euro y crear el pedido devuelve un 500. Funcionaba de casualidad cuando una prueba de
     * aduanas había corrido antes en la misma JVM y había dejado la tasa en la caché de cinco minutos:
     * una prueba que depende del orden de ejecución falla el día que ese orden cambia, y lo hace con un
     * error que no señala a la causa.
     *
     * <p>Se insertan por SQL y no con {@code overrideRate}, que exige que la fila ya exista y falla
     * justo después del vaciado. Paridad 1:1 a propósito: las pruebas de esta jerarquía comparan
     * importes absolutos y miden cuánto se devuelve, no cuánto vale una divisa; la conversión con tasas
     * reales está certificada aparte, en {@code CustomsDutyIT}.
     */
    private void refreshCurrencies() {
        jdbcTemplate.update("""
                INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active, last_synced_at)
                VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1, true, now()),
                       (gen_random_uuid(), 'EUR', 'Euro', '€', 'es-ES', 1, true, now())
                ON CONFLICT (code) DO UPDATE SET rate_vs_usd = EXCLUDED.rate_vs_usd, active = true""");
        currencies.invalidateCache();
    }

    /** Cuerpo JSON genérico de las respuestas que hay que leer campo a campo. */
    protected static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<Map<String, Object>>() {
    };

    /** Destino de todos los pedidos de la prueba: es el único país con cobertura sembrada. */
    protected static final String COUNTRY = "ES";

    /** Porte plano: la zona se siembra con base 5,00 $ y 0 por kg, así el peso no altera el total. */
    protected static final int SHIPPING_CENTS = 500;

    /** IVA del destino en puntos básicos (21% de España). */
    protected static final int IVA_BPS = 2100;

    /** Precio de proveedor del producto sembrado, en céntimos (25,00). Sin regla de margen, es el PVP. */
    protected static final int UNIT_PRICE_CENTS = 2500;

    /** Saldo de partida del comprador: holgado para varios pedidos seguidos. */
    protected static final long INITIAL_BALANCE_CENTS = 50_000L;

    protected static final String CHECKOUT = "/api/me/orders/checkout";
    protected static final String ADMIN_ORDERS = "/api/admin/orders/";

    /**
     * Total del pedido calculado A MANO, en céntimos: producto + porte + IVA sobre (producto + porte).
     *
     * <p>Los importes están elegidos para que el 21% caiga exacto y no haya que discutir el redondeo:
     * 1 unidad → 2500 + 500 = 3000, IVA 630, total 3630. 2 unidades → 5000 + 500 = 5500, IVA 1155,
     * total 6655. Si el backend devuelve otra cifra, o el reembolso abona otra, es un fallo de dinero.
     */
    protected static int expectedTotalCents(int quantity) {
        int subtotal = UNIT_PRICE_CENTS * quantity;
        int taxableBase = subtotal + SHIPPING_CENTS;
        int iva = taxableBase * IVA_BPS / 10_000;
        return subtotal + SHIPPING_CENTS + iva;
    }

    /* ==================== Siembra del escenario ==================== */

    /**
     * Deja el entorno listo para comprar: cobertura de transporte del destino, IVA del destino y un
     * producto activo con una variante comprable. Devuelve el id del producto.
     */
    protected UUID seedPurchaseScenario() {
        enableShipping(COUNTRY, SHIPPING_CENTS);
        setVat(COUNTRY, IVA_BPS);
        return createActiveProduct();
    }

    /** Cobertura del transportista para el destino: sin fila, el checkout rechaza el país. */
    protected void enableShipping(String country, int baseCents) {
        jdbcTemplate.update(
                "INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone,"
                        + " base_cents, per_kg_cents, eta_min_days, eta_max_days, enabled, created_at)"
                        + " VALUES (?, 'YUNEXPRESS', ?, ?, 'EU', ?, 0, 8, 18, true, now())",
                UUID.randomUUID(), country, "Pais de prueba", baseCents);
    }

    /** Tasa nacional del destino. Se lee sin caché, así que basta con insertarla. */
    protected void setVat(String country, int bps) {
        jdbcTemplate.update(
                "INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active,"
                        + " created_at, updated_at) VALUES (?, ?, 'IVA', ?, true, now(), now())",
                UUID.randomUUID(), country, bps);
    }

    /** Producto ACTIVO con proveedor (para la cola de compras), traducción y una variante comprable. */
    protected UUID createActiveProduct() {
        UUID supplierId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO supplier (id, external_id, source, name, created_at, updated_at)"
                        + " VALUES (?, ?, '1688', 'Proveedor de prueba', now(), now())",
                supplierId, "sup-" + supplierId);

        UUID productId = UUID.randomUUID();
        // La divisa es USD a propósito (ver javadoc de la clase): la conversión es la identidad y el
        // precio de venta queda clavado en PRECIO_UNITARIO_CENTS sin depender de cachés.
        // Lleva partida arancelaria y peso porque el pedido no se despacha sin los datos con los que se
        // declara en aduana: un producto sin ellos ya no pasa de «pagado», que es justo lo que este
        // recorrido no viene a comprobar.
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, supplier_id, title_zh, moq,"
                + " base_price, currency, status, weight_grams, hs_code, created_at, updated_at)"
                + " VALUES (?, ?, ?, '1688', ?, '测试商品', 1, ?, 'USD', 'ACTIVE', 500, '6109100000', now(), now())",
                productId, "producto-ciclo-" + productId, "ext-" + productId, supplierId,
                BigDecimal.valueOf(UNIT_PRICE_CENTS, 2));

        jdbcTemplate.update(
                "INSERT INTO product_translation (id, product_id, language, title, created_at,"
                        + " updated_at) VALUES (?, ?, 'es', 'Producto de prueba', now(), now())",
                UUID.randomUUID(), productId);

        // El nombre en inglés es el EName de la declaración: sin él la guía no se puede emitir.
        jdbcTemplate.update(
                "INSERT INTO product_translation (id, product_id, language, title, created_at,"
                        + " updated_at) VALUES (?, ?, 'en', 'Test product', now(), now())",
                UUID.randomUUID(), productId);

        // Misma tarifa que la base: el precio del pedido es idéntico se compre con variante o sin ella,
        // y el stock inicial sirve para comprobar la política de inventario del dropshipping.
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, sku, title, price, stock, active,"
                        + " created_at, updated_at) VALUES (?, ?, ?, 'Talla U', ?, 40, true, now(), now())",
                UUID.randomUUID(), productId, "SKU-" + productId, BigDecimal.valueOf(UNIT_PRICE_CENTS, 2));
        return productId;
    }

    /** Alta mínima de usuario. El rol de la fila importa poco: la autorización va por el rol del JWT. */
    protected UUID createUser(String role) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, ?, true, 'es', now(), now())", id, emailOf(id), role);
        return id;
    }

    protected String emailOf(UUID userId) {
        return "ciclo-" + userId + "@nx036.local";
    }

    /**
     * Acredita saldo escribiendo la fila del monedero: la recarga real exige pasarela de pago y aquí lo
     * que se prueba es el pedido, no el cobro de la recarga.
     */
    protected void giveBalance(UUID userId, long cents) {
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (?, ?, ?, 0, 'USD', 'ACTIVE', now(), now())", UUID.randomUUID(), userId, cents);
    }

    /** Comprador listo para pagar: usuario con saldo. Devuelve su id. */
    protected UUID createBuyerWithBalance() {
        UUID userId = createUser("USER");
        giveBalance(userId, INITIAL_BALANCE_CENTS);
        return userId;
    }

    protected String tokenOf(UUID userId, String role) {
        return jwt.userToken(userId, emailOf(userId), role);
    }

    /* ==================== Lecturas de la base ==================== */

    protected long balanceOf(UUID userId) {
        Long balance = jdbcTemplate.queryForObject("SELECT balance_usd_cents FROM wallet WHERE user_id = ?", Long.class,
                userId);
        return balance == null ? 0L : balance;
    }

    protected String statusOf(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM customer_order WHERE id = ?", String.class, orderId);
    }

    protected int totalOf(UUID orderId) {
        Integer total = jdbcTemplate.queryForObject("SELECT total_cents FROM customer_order WHERE id = ?",
                Integer.class, orderId);
        return total == null ? 0 : total;
    }

    /** Fuerza el estado del pedido en la base para poder atacar transiciones que ningún endpoint produce. */
    protected void forceStatus(UUID orderId, String status) {
        jdbcTemplate.update("UPDATE customer_order SET status = ? WHERE id = ?", status, orderId);
    }

    /** Nº de abonos al monedero por el concepto dado (el prefijo de la clave de idempotencia). */
    protected int creditsWith(UUID orderId, String keyPrefix) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM wallet_transaction" + " WHERE idempotency_key = ?", Integer.class,
                keyPrefix + orderId);
        return n == null ? 0 : n;
    }

    /** Suma de TODOS los movimientos del monedero de un usuario (para cuadrar el libro con el saldo). */
    protected long sumTransactions(UUID userId) {
        Long sum = jdbcTemplate.queryForObject(
                "SELECT coalesce(sum(t.amount_usd_cents), 0)"
                        + " FROM wallet_transaction t JOIN wallet w ON w.id = t.wallet_id WHERE w.user_id = ?",
                Long.class, userId);
        return sum == null ? 0L : sum;
    }

    /* ==================== Llamadas HTTP ==================== */

    /**
     * Checkout del comprador. {@code metodo} = WALLET cobra en el acto y deja el pedido PAID; cualquier
     * otro (CARD/PAYPAL) lo deja PENDING a la espera del pago externo.
     */
    protected Map<String, Object> checkout(UUID userId, UUID productId, int quantity, String method, String idemKey) {
        return checkout(userId, productId, null, quantity, method, idemKey);
    }

    /**
     * Checkout indicando además la VARIANTE comprada. La variante sembrada tiene el mismo precio que la
     * base, así que el importe no cambia; lo que cambia es que la línea queda ligada a un SKU concreto,
     * que es la única forma de observar si el inventario se mueve.
     */
    protected Map<String, Object> checkout(UUID userId, UUID productId, UUID variantId, int quantity, String method,
            String idemKey) {
        return requestCheckout(userId, productId, variantId, quantity, method, idemKey).expectStatus().isCreated()
                .expectBody(MAP).returnResult().getResponseBody();
    }

    /** El código con el que contesta el checkout, para los que se tienen que rechazar. */
    protected int checkoutCode(UUID userId, UUID productId, UUID variantId, int quantity, String method) {
        return requestCheckout(userId, productId, variantId, quantity, method, null).returnResult(Void.class)
                .getStatus().value();
    }

    private WebTestClient.ResponseSpec requestCheckout(UUID userId, UUID productId, UUID variantId, int quantity,
            String method, String idemKey) {
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("fullName", "Cliente Ciclo");
        address.put("phone", "+34600000001");
        address.put("email", emailOf(userId));
        address.put("line1", "Calle Prueba 1");
        address.put("city", "Madrid");
        address.put("state", "M");
        address.put("postalCode", "28001");
        address.put("country", COUNTRY);

        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productId", productId.toString());
        if (variantId != null) {
            line.put("variantId", variantId.toString());
        }
        line.put("quantity", quantity);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shippingAddressInline", address);
        body.put("items", List.of(line));
        body.put("paymentMethod", method);

        return client.post().uri(CHECKOUT).header("Authorization", bearer(tokenOf(userId, "USER")))
                .contentType(MediaType.APPLICATION_JSON).headers(h -> {
                    // Los endpoints de dinero EXIGEN la clave: identifica el INTENTO. Sin ella el
                    // servidor responde 400 en vez de abrir un segundo cobro. Clave nueva por
                    // llamada —cada petición es un intento distinto—; quien quiere un REENVÍO del
                    // mismo intento pasa la suya y se respeta.
                    {
                        h.set("Idempotency-Key", idemKey != null ? idemKey : UUID.randomUUID().toString());
                    }
                }).bodyValue(body).exchange();
    }

    /** Pedido PAGADO con saldo, listo para recorrer el ciclo. Devuelve su id. */
    protected UUID paidOrder(UUID userId, UUID productId, int quantity) {
        Map<String, Object> created = checkout(userId, productId, quantity, "WALLET", null);
        return UUID.fromString(String.valueOf(created.get("id")));
    }

    /** Pedido PAGADO comprando una VARIANTE concreta (para observar el inventario). Devuelve su id. */
    protected UUID paidOrderWithVariant(UUID userId, UUID productId, UUID variantId, int quantity) {
        Map<String, Object> created = checkout(userId, productId, variantId, quantity, "WALLET", null);
        return UUID.fromString(String.valueOf(created.get("id")));
    }

    /** Variante sembrada del producto (solo hay una). */
    protected UUID mainVariant(UUID productId) {
        return jdbcTemplate.queryForObject("SELECT id FROM product_variant WHERE product_id = ?", UUID.class,
                productId);
    }

    /** Stock declarado de una variante (informativo en dropshipping: no debería moverse nunca). */
    protected int stockOf(UUID variantId) {
        Integer stock = jdbcTemplate.queryForObject("SELECT stock FROM product_variant WHERE id = ?", Integer.class,
                variantId);
        return stock == null ? 0 : stock;
    }

    /** Pedido creado pero SIN pagar (pago externo pendiente). Devuelve su id. */
    protected UUID unpaidOrder(UUID userId, UUID productId, int quantity) {
        Map<String, Object> created = checkout(userId, productId, quantity, "CARD", null);
        return UUID.fromString(String.valueOf(created.get("id")));
    }

    /** Transición del panel de administración. Devuelve el código HTTP tal cual para poder afirmarlo. */
    protected int adminTransition(UUID orderId, String action, String token) {
        return client.post().uri(ADMIN_ORDERS + orderId + "/" + action).header("Authorization", bearer(token))
                .exchange().returnResult(Void.class).getStatus().value();
    }

    /** Igual que {@link #adminTransition} pero enviando un cuerpo (para probar que se ignora). */
    protected int adminTransitionWithBody(UUID orderId, String action, String token, Map<String, Object> body) {
        return client.post().uri(ADMIN_ORDERS + orderId + "/" + action).header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().returnResult(Void.class).getStatus()
                .value();
    }

    /** Cancelación por el propio cliente; el dinero vuelve por donde vino. */
    protected int cancelAsCustomer(UUID userId, UUID orderId) {
        return client.post().uri("/api/me/orders/" + orderId + "/cancel")
                .header("Authorization", bearer(tokenOf(userId, "USER"))).exchange().returnResult(Void.class)
                .getStatus().value();
    }

    /** Lleva el pedido hasta el estado pedido usando SOLO los endpoints reales, en orden. */
    protected void advanceTo(UUID orderId, String status, String token) {
        List<String> steps = new ArrayList<>();
        if ("FORWARDED".equals(status) || "SHIPPED".equals(status) || "DELIVERED".equals(status)) {
            steps.add("forward");
        }
        if ("SHIPPED".equals(status) || "DELIVERED".equals(status)) {
            steps.add("ship");
        }
        if ("DELIVERED".equals(status)) {
            steps.add("deliver");
        }
        for (String step : steps) {
            int codeText = adminTransition(orderId, step, token);
            if (codeText != 200) {
                throw new IllegalStateException(
                        "No se pudo avanzar a " + status + " (" + step + " → " + codeText + ")");
            }
        }
    }

    /** Resumen de ganancias del operador autenticado, tal y como lo ve él por HTTP. */
    protected Map<String, Object> operatorEarnings(String token) {
        return client.get().uri("/api/admin/operator/earnings").header("Authorization", bearer(token)).exchange()
                .expectStatus().isOk().expectBody(MAP).returnResult().getResponseBody();
    }

    /* ==================== Siembra del programa de afiliados ==================== */

    /**
     * Deja al comprador ATRIBUIDO a un afiliado activo: es la condición para que el pedido genere
     * comisión (y para que el comprador se lleve su descuento de referido del 10%).
     *
     * @return los identificadores del afiliado y de su comisión futura, por claves {@code affiliateId} y
     *         {@code affiliateUserId}
     */
    protected Map<String, UUID> seedReferringAffiliate(UUID compradorId) {
        UUID affiliateUserId = createUser("USER");
        UUID affiliateId = UUID.randomUUID();
        String codeText = "ref-" + affiliateId.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO affiliate (id, user_id, code, earnings_usd_cents, payout_usd_cents,"
                        + " referrals_count, active, status, payout_method, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 0, 0, 0, true, 'ACTIVE', 'WALLET', now(), now())",
                affiliateId, affiliateUserId, codeText);

        UUID codeId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO affiliate_referral_code (id, affiliate_id, code, label, active,"
                        + " clicks, created_at, updated_at) VALUES (?, ?, ?, 'Primary', true, 1, now(), now())",
                codeId, affiliateId, codeText);

        // Atribución viva: el clic apunta ya al comprador y no caduca durante la prueba.
        jdbcTemplate.update(
                "INSERT INTO affiliate_attribution (id, referral_code_id, affiliate_id,"
                        + " visitor_token, referred_user_id, clicked_at, expires_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, now(), now())",
                UUID.randomUUID(), codeId, affiliateId, "visitante-" + compradorId, compradorId,
                Timestamp.from(Instant.now()), Timestamp.from(Instant.now().plusSeconds(30L * 24 * 3600)));

        Map<String, UUID> ids = new HashMap<>();
        ids.put("affiliateId", affiliateId);
        ids.put("affiliateUserId", affiliateUserId);
        return ids;
    }

    /** Estado de la comisión del afiliado por un pedido (o null si no se generó ninguna). */
    protected String affiliateCommissionStatus(UUID orderId) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT c.status FROM affiliate_commission c"
                        + " JOIN affiliate_conversion v ON v.id = c.conversion_id WHERE v.order_id = ?",
                String.class, orderId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Importe (céntimos) de la comisión del afiliado por un pedido, o -1 si no existe. */
    protected long affiliateCommissionAmount(UUID orderId) {
        List<Long> rows = jdbcTemplate.queryForList(
                "SELECT c.amount_cents FROM affiliate_commission c"
                        + " JOIN affiliate_conversion v ON v.id = c.conversion_id WHERE v.order_id = ?",
                Long.class, orderId);
        return rows.isEmpty() ? -1L : rows.get(0);
    }

    /** Estado de la conversión del afiliado por un pedido, o null si no se generó. */
    protected String affiliateConversionStatus(UUID orderId) {
        List<String> rows = jdbcTemplate.queryForList("SELECT status FROM affiliate_conversion WHERE order_id = ?",
                String.class, orderId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Ganancias acumuladas del afiliado (se descuentan al anular la comisión). */
    protected long affiliateEarnings(UUID affiliateId) {
        Long v = jdbcTemplate.queryForObject("SELECT earnings_usd_cents FROM affiliate WHERE id = ?", Long.class,
                affiliateId);
        return v == null ? 0L : v;
    }
}
