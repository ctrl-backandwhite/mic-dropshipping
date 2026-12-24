package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Certificación del DINERO del monedero por HTTP, contra un Postgres real (Testcontainers).
 *
 * <p>Por qué existe: el 14-ago-2026 ocho checkouts simultáneos con saldo para uno dejaron cuatro
 * pedidos pagados cobrando un solo débito. Sobrevivió a cuatro pentests porque todas las pruebas del
 * monedero eran secuenciales y con dobles: nadie comprobaba nunca el LIBRO MAYOR ni los BORDES. Aquí
 * cada importe se comprueba EXACTO, al céntimo y calculado a mano; un 200 con el número equivocado es
 * un fallo, no un aprobado.
 *
 * <p>Regla de la casa en esta clase: todo lo que tiene endpoint se ataca por HTTP. Los dos únicos
 * movimientos sin endpoint propio ({@code charge} y {@code refund}, que solo se alcanzan desde el
 * checkout y desde el reembolso de un pedido) se atacan sobre el MÉTODO REAL del caso de uso, nunca
 * sobre un SQL escrito para la ocasión: si alguien vuelve a mover el saldo con un
 * leer-comprobar-escribir, estas pruebas se caen. El flujo completo de compra (catálogo, checkout,
 * reembolso) se certifica en {@code AffiliateFlowIT}, que sí lo necesita entero.
 */
@Tag("orders")
class WalletFlowIT extends BaseIntegration {

    /* ---------------------------- Rutas reales del API ---------------------------- */

    private static final String ME_WALLET = "/api/me/wallet";
    private static final String ME_WALLET_TX = "/api/me/wallet/transactions?page=0&size=100";
    private static final String ME_RECHARGE = "/api/me/wallet/recharge";
    private static final String ME_CONFIRM_MOCK = "/api/me/wallet/confirm-mock?paymentId=%s";
    private static final String ME_CONFIRM_REAL = "/api/me/wallet/recharge/%s/confirm";
    private static final String ADMIN_TOPUP = "/api/admin/wallets/%s/topup";
    private static final String ADMIN_ADJUST = "/api/admin/wallets/%s/adjust";
    private static final String ADMIN_DETAIL = "/api/admin/wallets/%s";

    /** Cuerpos JSON genéricos: la respuesta cambia de forma según el caso (resultado o error). */
    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    private static final int UNPROCESSABLE = 422;
    private static final String AMOUNT_FIELD = "amountCents";
    private static final String AMOUNT_USD_FIELD = "amountUsdCents";
    private static final String PAYMENT_ID_FIELD = "paymentId";
    private static final String BALANCE_AFTER_FIELD = "balanceAfter";
    private static final String DESCRIPTION_FIELD = "description";
    private static final String CLAVE_IDEM = "idempotencyKey";
    private static final String CARD_METHOD = "CARD";
    private static final String DISPLAY_CURRENCY = "currencyDisplay";
    private static final String DISPLAY_AMOUNT = "amountDisplay";

    @Autowired
    private WalletUseCase walletUseCase;

    @Autowired
    private CurrencyRateService currencyRateService;

    private UUID customerId;
    private String customerToken;
    private UUID intruderId;
    private String intruderToken;
    private String adminToken;

    /**
     * Tres actores en cada prueba: el dueño del monedero, un segundo cliente (para cruzar la
     * autorización) y un administrador. Se crean a mano en la tabla {@code users} porque lo que se
     * certifica aquí es el dinero, no el alta de la cuenta.
     */
    @BeforeEach
    void prepareActors() {
        customerId = createUser("cliente-" + UUID.randomUUID() + "@example.com", "USER");
        customerToken = jwt.userToken(customerId, "cliente@example.com", "USER");
        intruderId = createUser("intruso-" + UUID.randomUUID() + "@example.com", "USER");
        intruderToken = jwt.userToken(intruderId, "intruso@example.com", "USER");
        adminToken = jwt.userToken(createUser("admin-" + UUID.randomUUID() + "@example.com", "ADMIN"),
                "admin@example.com", "ADMIN");
    }

    /* ============================== Libro mayor ============================== */

    /**
     * El invariante que nadie estaba comprobando: el libro mayor tiene que CUADRAR. Para cada apunte,
     * {@code balance_after_cents} es el saldo real tras aplicarlo, y la suma de todos los apuntes es el
     * saldo final. Si un movimiento vuelve a pisar el saldo escrito por otro, el descuadre aparece aquí
     * aunque el saldo final parezca razonable.
     */
    @Test
    @DisplayName("el libro mayor cuadra: cada saldo posterior es el real y la suma de apuntes es el saldo final")
    void theLedgerMatchesTheRealBalance() {
        seedBalance(customerId, 0L);

        // 10.000 + 1 − 2.500 + 5.000 = 12.501 céntimos. Importes distintos a propósito: así ninguna suma
        // parcial coincide con otra y un apunte colocado en el sitio equivocado no puede pasar inadvertido.
        adminCredit(customerId, 10_000L, "alta manual", "libro-1");
        adminAdjustment(customerId, 1L, "propina", "libro-2");
        adminAdjustment(customerId, -2_500L, "penalización", "libro-3");
        topUpAndConfirm(customerToken, 5_000L);

        long finalBalance = balanceOverHttp(customerToken);
        assertThat(finalBalance).as("saldo final calculado a mano: 10000 + 1 − 2500 + 5000").isEqualTo(12_501L);

        List<Map<String, Object>> entries = movementsOldestFirst(customerToken);
        assertThat(entries).as("cuatro movimientos, uno por operación").hasSize(4);

        long accumulated = 0L;
        for (Map<String, Object> ledgerEntry : entries) {
            accumulated += number(ledgerEntry, AMOUNT_USD_FIELD);
            assertThat(number(ledgerEntry, "balanceAfterCents"))
                    .as("el saldo posterior del apunte %s tiene que ser el saldo real tras aplicarlo",
                            ledgerEntry.get("id"))
                    .isEqualTo(accumulated);
        }
        assertThat(accumulated).as("la suma de los apuntes es el saldo final").isEqualTo(finalBalance);
        assertThat(balanceInDb(customerId)).as("y el saldo de la base coincide con el que devuelve el API")
                .isEqualTo(finalBalance);
    }

    /* ============================== Bordes del saldo ============================== */

    /**
     * El borde EXACTO de la comprobación "saldo suficiente": dejar el monedero a cero está permitido.
     * Es el valor que más veces se programa mal (un {@code <} donde va un {@code <=}) y el que más caro
     * sale, porque o bloquea un cobro legítimo o autoriza uno que no cabe.
     */
    @Test
    @DisplayName("un cobro que deja el saldo exactamente a cero se permite")
    void chargeThatLeavesTheBalanceExactlyAtZero() {
        seedBalance(customerId, 7_325L);

        Map<String, Object> result = adminAdjustment(customerId, -7_325L, "cobro al límite", "cero-1");

        assertThat(number(result, BALANCE_AFTER_FIELD)).as("el apunte deja constancia del saldo cero").isZero();
        assertThat(balanceOverHttp(customerToken)).as("saldo exactamente a cero").isZero();
        assertThat(balanceInDb(customerId)).isZero();
    }

    /**
     * Un céntimo más de lo que hay: se rechaza y —lo importante— el saldo NO se mueve. Un rechazo que
     * deja el saldo tocado es un descuadre silencioso, que es exactamente lo que se busca aquí.
     */
    @Test
    @DisplayName("un cobro de un céntimo más que el saldo se rechaza y el saldo no cambia")
    void chargingOneCentMoreThanTheBalanceIsRejected() {
        seedBalance(customerId, 7_325L);

        request(HttpMethod.POST, String.format(ADMIN_ADJUST, customerId), adminToken,
                Map.of(AMOUNT_FIELD, -7_326L, DESCRIPTION_FIELD, "un céntimo de más", CLAVE_IDEM, "borde-1"), null)
                .expectStatus().isEqualTo(UNPROCESSABLE);

        assertThat(balanceOverHttp(customerToken)).as("el saldo no se mueve tras un rechazo").isEqualTo(7_325L);
        assertThat(entryCount(customerId)).as("un rechazo no deja apunte en el libro mayor").isZero();
    }

    /**
     * El mismo borde sobre el cargo del CHECKOUT ({@code WalletUseCase.charge}), que es por donde se
     * escapó el dinero. No tiene endpoint propio —solo se llega desde el checkout—, así que se ataca el
     * método real del caso de uso contra el Postgres real. Un SQL escrito aquí solo demostraría que
     * PostgreSQL sabe restar, que nunca estuvo en duda.
     */
    @Test
    @DisplayName("el cargo del checkout admite el importe exacto del saldo y rechaza un céntimo más")
    void theCheckoutChargeRespectsTheExactBoundary() {
        seedBalance(customerId, 4_999L);

        walletUseCase.charge(customerId, 4_999L, UUID.randomUUID(), "cargo-exacto", "pedido al límite");
        assertThat(balanceInDb(customerId)).as("el cargo por el saldo entero deja el monedero a cero").isZero();

        assertThatThrownBy(
                () -> walletUseCase.charge(customerId, 1L, UUID.randomUUID(), "cargo-sobrante", "un céntimo"))
                .isInstanceOf(BusinessException.class);
        assertThat(balanceInDb(customerId)).as("y el rechazo no deja el saldo en negativo").isZero();
    }

    /**
     * Saldo cero: cualquier cobro, por pequeño que sea, se rechaza. Es el caso que un sistema de pago ve
     * todos los días y el que peor se prueba, porque "no hay dinero" parece obvio hasta que no lo es.
     */
    @Test
    @DisplayName("con el saldo a cero se rechaza hasta un cobro de un céntimo")
    void withZeroBalanceAnyChargeIsRejected() {
        seedBalance(customerId, 0L);

        assertThatThrownBy(() -> walletUseCase.charge(customerId, 1L, UUID.randomUUID(), "sin-fondo", "un céntimo"))
                .isInstanceOf(BusinessException.class);
        assertThat(balanceInDb(customerId)).isZero();
        assertThat(entryCount(customerId)).as("sin cobro no hay apunte").isZero();
    }

    /**
     * Importe cero y negativo en el cargo: se rechazan antes de tocar el saldo. Un cargo negativo, si
     * colara, sería un ABONO disfrazado de cobro (dinero gratis por la puerta de atrás).
     */
    @Test
    @DisplayName("un cargo de importe cero o negativo se rechaza sin tocar el saldo")
    void chargeOfZeroOrNegativeAmountIsRejected() {
        seedBalance(customerId, 1_000L);

        assertThatThrownBy(() -> walletUseCase.charge(customerId, 0L, UUID.randomUUID(), "cargo-cero", "cero"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(
                () -> walletUseCase.charge(customerId, -500L, UUID.randomUUID(), "cargo-negativo", "negativo"))
                .isInstanceOf(BusinessException.class);

        assertThat(balanceInDb(customerId)).as("ni el cero ni el negativo mueven el saldo").isEqualTo(1_000L);
        assertThat(entryCount(customerId)).isZero();
    }

    /** Cobrar a quien no tiene monedero es un 404, no un monedero creado al vuelo con saldo negativo. */
    @Test
    @DisplayName("cobrar sobre un monedero que no existe es un no encontrado")
    void chargingAMissingWalletIsNotFound() {
        assertThatThrownBy(
                () -> walletUseCase.charge(customerId, 100L, UUID.randomUUID(), "sin-wallet", "sin monedero"))
                .isInstanceOf(NotFoundException.class);
    }

    /**
     * El saldo RETENIDO no es gastable: el borde se mide sobre el disponible (saldo − retenido) y no
     * sobre el saldo bruto. Si el cargo mirase el bruto, un pedido podría comerse dinero ya comprometido
     * en otro.
     */
    @Test
    @DisplayName("el cobro se mide contra el disponible: lo retenido no se puede gastar")
    void theChargeIsMeasuredAgainstTheAvailableBalance() {
        seedBalance(customerId, 10_000L);
        jdbcTemplate.update("UPDATE wallet SET hold_usd_cents = 4000 WHERE user_id = ?", customerId);

        Map<String, Object> wallet = json(HttpMethod.GET, ME_WALLET, customerToken, null, 200);
        assertThat(number(wallet, "availableUsdCents")).as("disponible = 10000 − 4000").isEqualTo(6_000L);

        assertThatThrownBy(() -> walletUseCase.charge(customerId, 6_001L, UUID.randomUUID(), "sobre-hold", "de más"))
                .isInstanceOf(BusinessException.class);
        assertThat(balanceInDb(customerId)).as("el rechazo no toca el saldo").isEqualTo(10_000L);

        walletUseCase.charge(customerId, 6_000L, UUID.randomUUID(), "justo-hold", "el disponible entero");
        assertThat(balanceInDb(customerId)).as("cobrado el disponible exacto queda solo lo retenido").isEqualTo(4_000L);
    }

    /* ============================== Concurrencia ============================== */

    /**
     * El patrón que destapó el doble gasto, ahora por HTTP y sobre el ajuste del administrador: dos
     * retiradas SIMULTÁNEAS por el saldo completo. Solo puede prosperar una, el saldo tiene que quedar
     * exactamente a cero y el libro mayor con UN solo apunte. Con claves de idempotencia DISTINTAS, para
     * que lo único que pueda frenar a la segunda sea la condición atómica del saldo y no la idempotencia.
     */
    @Test
    @DisplayName("dos retiradas simultáneas por el saldo completo: solo prospera una y el saldo queda a cero")
    void twoSimultaneousFullBalanceWithdrawalsOnlyOneSucceeds() throws Exception {
        seedBalance(customerId, 5_000L);

        List<Callable<Integer>> attempts = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final String key = "retirada-simultanea-" + i;
            attempts.add(() -> request(HttpMethod.POST, String.format(ADMIN_ADJUST, customerId), adminToken,
                    Map.of(AMOUNT_FIELD, -5_000L, DESCRIPTION_FIELD, "retirada total", CLAVE_IDEM, key), null)
                    .expectBody().returnResult().getStatus().value());
        }

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> results = pool.invokeAll(attempts);
        int succeeded = 0;
        for (Future<Integer> result : results) {
            if (result.get() == 200) {
                succeeded++;
            }
        }
        pool.shutdown();

        assertThat(succeeded).as("con 5000 de saldo y dos retiradas de 5000 solo cabe una").isEqualTo(1);
        assertThat(balanceInDb(customerId)).as("ni saldo negativo ni dinero fantasma").isZero();
        assertThat(entryCount(customerId)).as("un solo apunte en el libro mayor").isEqualTo(1L);
    }

    /* ============================== Recargas ============================== */

    /**
     * Protección viva: una recarga REAL (con sesión de la pasarela, {@code cs_test_…}) NO se puede
     * acreditar con la confirmación simulada. Sin ella, cualquiera inicia una recarga y se la "confirma"
     * gratis: dinero libre en producción. La referencia de la pasarela se fuerza en la base porque en un
     * entorno de test la pasarela está apagada y todo nace ya como simulado.
     */
    @Test
    @DisplayName("una recarga real no se puede acreditar con la confirmación simulada")
    void aRealTopUpIsNotCreditedByTheSimulatedConfirmation() {
        UUID payoutId = paymentId(startTopUp(customerToken, 10_000L));
        jdbcTemplate.update("UPDATE payment SET provider_ref = ? WHERE id = ?", "cs_test_sesion_real", payoutId);

        long antes = balanceOverHttp(customerToken);
        Map<String, Object> error = json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, payoutId), customerToken, null,
                UNPROCESSABLE);

        assertThat(String.valueOf(error.get("code"))).isEqualTo("PAYMENT_REQUIRES_REAL_CONFIRMATION");
        assertThat(balanceOverHttp(customerToken)).as("el saldo no se mueve").isEqualTo(antes);
        assertThat(balanceInDb(customerId)).isZero();
    }

    /**
     * Reenviar la MISMA confirmación no abona dos veces. El abono lleva clave de idempotencia
     * ({@code deposit-<pagoId>}), así que el segundo intento devuelve el mismo estado y deja el saldo
     * intacto. Se prueban las dos vías de confirmación, porque las dos acreditan.
     */
    @Test
    @DisplayName("reenviar la misma confirmación de recarga no abona dos veces")
    void resendingTheConfirmationDoesNotCreditTwice() {
        UUID payoutId = paymentId(startTopUp(customerToken, 3_300L));

        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, payoutId), customerToken, null, 200);
        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, payoutId), customerToken, null, 200);
        json(HttpMethod.POST, String.format(ME_CONFIRM_REAL, payoutId), customerToken, null, 200);

        assertThat(balanceOverHttp(customerToken)).as("abonado UNA vez: 3.300 céntimos").isEqualTo(3_300L);
        assertThat(entryCount(customerId)).as("un solo apunte de abono").isEqualTo(1L);
    }

    /** La misma clave de idempotencia en el INICIO de la recarga devuelve el mismo pago, no dos. */
    @Test
    @DisplayName("iniciar dos veces la recarga con la misma clave de idempotencia devuelve el mismo pago")
    void theSameIdempotencyKeyDoesNotStartTwoTopUps() {
        Map<String, Object> body = Map.of("method", CARD_METHOD, DISPLAY_CURRENCY, "USD", DISPLAY_AMOUNT,
                new BigDecimal("40.00"));

        Map<String, Object> first = json(HttpMethod.POST, ME_RECHARGE, customerToken, body, 200, "recarga-unica");
        Map<String, Object> second = json(HttpMethod.POST, ME_RECHARGE, customerToken, body, 200, "recarga-unica");

        assertThat(first.get(PAYMENT_ID_FIELD)).as("el reintento devuelve EL MISMO pago")
                .isEqualTo(second.get(PAYMENT_ID_FIELD));
        assertThat(
                jdbcTemplate.queryForObject("SELECT count(*) FROM payment WHERE user_id = ?", Long.class, customerId))
                .as("un solo pago en la base").isEqualTo(1L);

        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, paymentId(first)), customerToken, null, 200);
        assertThat(balanceOverHttp(customerToken)).as("40,00 USD = 4.000 céntimos, una sola vez").isEqualTo(4_000L);
    }

    /**
     * Redondeo y divisas: el importe canónico en USD lo calcula el backend a partir de lo que el cliente
     * teclea en SU divisa, y la liquidación sigue la regla EUR→EUR, USD→USD, resto→USD. Se eligen a
     * propósito importes que NO convierten exacto, que es donde se pierden o se ganan céntimos. El
     * importe liquidado se lee de la columna del pago, que es lo que se le cobra de verdad al cliente.
     */
    @Test
    @DisplayName("la recarga en divisa acredita el USD exacto y liquida en la moneda que toca, sin perder céntimos")
    void aForeignCurrencyTopUpNeitherLosesNorGainsCents() {
        // Tasas fijadas por el propio servicio (persiste y refresca su caché): 1 USD = 0,90 € y 17,00 MXN.
        currencyRateService.applyBulkSync(Map.of("EUR", new BigDecimal("0.90"), "MXN", new BigDecimal("17.00")));

        // 10,00 € / 0,90 = 11,1111 USD → 1.111 céntimos (HALF_UP). Se cobran 10,00 € EXACTOS en EUR.
        Map<String, Object> enEuros = json(HttpMethod.POST, ME_RECHARGE, customerToken,
                Map.of("method", CARD_METHOD, DISPLAY_CURRENCY, "EUR", DISPLAY_AMOUNT, new BigDecimal("10.00")), 200);
        assertThat(number(enEuros, AMOUNT_USD_FIELD)).isEqualTo(1_111L);
        assertThat(String.valueOf(enEuros.get("chargeCurrency"))).as("Stripe en EUR liquida en EUR").isEqualTo("EUR");
        assertThat(settledAmount(paymentId(enEuros))).as("se cobran los 10,00 € tecleados, ni un céntimo más")
                .isEqualByComparingTo("10.00");

        // 100,00 MXN / 17,00 = 5,8824 USD → 588 céntimos. Se muestra en MXN pero se liquida en USD.
        Map<String, Object> inPesos = json(HttpMethod.POST, ME_RECHARGE, customerToken,
                Map.of("method", CARD_METHOD, DISPLAY_CURRENCY, "MXN", DISPLAY_AMOUNT, new BigDecimal("100.00")), 200);
        assertThat(number(inPesos, AMOUNT_USD_FIELD)).isEqualTo(588L);
        assertThat(String.valueOf(inPesos.get("chargeCurrency"))).as("cualquier otra divisa liquida en USD")
                .isEqualTo("USD");
        assertThat(settledAmount(paymentId(inPesos))).isEqualByComparingTo("5.88");

        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, paymentId(enEuros)), customerToken, null, 200);
        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, paymentId(inPesos)), customerToken, null, 200);
        assertThat(balanceOverHttp(customerToken)).as("1111 + 588, sin arrastrar redondeos").isEqualTo(1_699L);
    }

    /** Por debajo del mínimo de 1,00 USD la recarga se rechaza: no se abre un pago que no se puede cobrar. */
    @Test
    @DisplayName("una recarga por debajo del mínimo de un dólar se rechaza")
    void topUpBelowMinimumIsRejected() {
        request(HttpMethod.POST, ME_RECHARGE, customerToken,
                Map.of("method", CARD_METHOD, DISPLAY_CURRENCY, "USD", DISPLAY_AMOUNT, new BigDecimal("0.99")), null)
                .expectStatus().isEqualTo(UNPROCESSABLE);

        assertThat(balanceInDb(customerId)).isZero();
    }

    /** Y por encima del tope defensivo tampoco: el importe se valida antes de llegar a la pasarela. */
    @Test
    @DisplayName("una recarga por encima del tope se rechaza")
    void topUpAboveCapIsRejected() {
        request(HttpMethod.POST, ME_RECHARGE, customerToken,
                Map.of("method", CARD_METHOD, DISPLAY_CURRENCY, "USD", DISPLAY_AMOUNT, new BigDecimal("2000000")), null)
                .expectStatus().isBadRequest();

        assertThat(balanceInDb(customerId)).isZero();
    }

    /* ============================== Ajustes de administración ============================== */

    /**
     * El ajuste manual (positivo y negativo) queda REGISTRADO y ETIQUETADO: apunte de tipo
     * {@code ADJUSTMENT} y descripción con el prefijo {@code [Adjustment]} y el motivo que escribe quien
     * lo hace. Un movimiento de dinero sin rastro de quién y por qué no es auditable.
     */
    @Test
    @DisplayName("el ajuste manual del admin, positivo y negativo, queda registrado y etiquetado")
    void theManualAdjustmentIsRecordedAndLabelled() {
        seedBalance(customerId, 2_000L);

        Map<String, Object> aFavor = adminAdjustment(customerId, 1_234L, "compensación por incidencia", "aj-1");
        Map<String, Object> enContra = adminAdjustment(customerId, -234L, "cargo por devolución", "aj-2");

        assertThat(number(aFavor, BALANCE_AFTER_FIELD)).as("2000 + 1234").isEqualTo(3_234L);
        assertThat(number(enContra, BALANCE_AFTER_FIELD)).as("3234 − 234").isEqualTo(3_000L);
        assertThat(balanceOverHttp(customerToken)).isEqualTo(3_000L);

        List<Map<String, Object>> entries = movementsOldestFirst(customerToken);
        assertThat(entries).hasSize(2);
        assertThat(entries).allSatisfy(ledgerEntry -> {
            assertThat(String.valueOf(ledgerEntry.get("kind"))).isEqualTo("ADJUSTMENT");
            assertThat(String.valueOf(ledgerEntry.get(DESCRIPTION_FIELD))).startsWith("[Adjustment] ");
        });
        assertThat(String.valueOf(entries.get(0).get(DESCRIPTION_FIELD))).contains("compensación por incidencia");
        assertThat(String.valueOf(entries.get(1).get(DESCRIPTION_FIELD))).contains("cargo por devolución");
    }

    /** Un ajuste de importe cero no es un ajuste: se rechaza en vez de dejar un apunte vacío en el libro. */
    @Test
    @DisplayName("un ajuste manual de importe cero se rechaza")
    void zeroAmountAdjustmentIsRejected() {
        seedBalance(customerId, 1_000L);

        request(HttpMethod.POST, String.format(ADMIN_ADJUST, customerId), adminToken,
                Map.of(AMOUNT_FIELD, 0L, DESCRIPTION_FIELD, "nada", CLAVE_IDEM, "aj-cero"), null).expectStatus()
                .isEqualTo(UNPROCESSABLE);

        assertThat(balanceInDb(customerId)).isEqualTo(1_000L);
        assertThat(entryCount(customerId)).isZero();
    }

    /** Sin motivo escrito no hay ajuste: el libro mayor no admite movimientos anónimos. */
    @Test
    @DisplayName("un ajuste manual sin descripción se rechaza")
    void adjustmentWithoutDescriptionIsRejected() {
        seedBalance(customerId, 1_000L);

        Map<String, Object> body = new HashMap<>();
        body.put(AMOUNT_FIELD, 500L);
        body.put(DESCRIPTION_FIELD, "   ");
        request(HttpMethod.POST, String.format(ADMIN_ADJUST, customerId), adminToken, body, null).expectStatus()
                .isBadRequest();

        assertThat(balanceInDb(customerId)).isEqualTo(1_000L);
        assertThat(entryCount(customerId)).isZero();
    }

    /** El alta manual es un ABONO: un importe no positivo lo corta la validación del contrato. */
    @Test
    @DisplayName("un alta manual de importe cero o negativo se rechaza")
    void manualDepositOfNonPositiveAmountIsRejected() {
        request(HttpMethod.POST, String.format(ADMIN_TOPUP, customerId), adminToken,
                Map.of(AMOUNT_FIELD, 0L, DESCRIPTION_FIELD, "cero"), null).expectStatus().isBadRequest();
        request(HttpMethod.POST, String.format(ADMIN_TOPUP, customerId), adminToken,
                Map.of(AMOUNT_FIELD, -100L, DESCRIPTION_FIELD, "negativo"), null).expectStatus().isBadRequest();

        assertThat(balanceInDb(customerId)).isZero();
    }

    /** Reenviar el MISMO alta manual (misma clave) no abona dos veces: es el webhook duplicado de siempre. */
    @Test
    @DisplayName("repetir el alta manual con la misma clave de idempotencia no abona dos veces")
    void repeatedManualDepositWithSameKeyDoesNotCreditTwice() {
        seedBalance(customerId, 0L);

        Map<String, Object> first = adminCredit(customerId, 6_000L, "regalo", "abono-unico");
        Map<String, Object> second = adminCredit(customerId, 6_000L, "regalo", "abono-unico");

        assertThat(second.get("transactionId")).as("el reintento devuelve EL MISMO apunte")
                .isEqualTo(first.get("transactionId"));
        assertThat(balanceOverHttp(customerToken)).as("abonado una sola vez").isEqualTo(6_000L);
        assertThat(entryCount(customerId)).isEqualTo(1L);
    }

    /** La vista de administración devuelve el saldo en dólares con dos decimales, sin perder el céntimo. */
    @Test
    @DisplayName("el detalle de admin muestra el saldo exacto en dólares")
    void theAdminDetailShowsTheExactBalance() {
        seedBalance(customerId, 12_345L);
        jdbcTemplate.update("UPDATE wallet SET hold_usd_cents = 45 WHERE user_id = ?", customerId);

        Map<String, Object> detail = json(HttpMethod.GET, String.format(ADMIN_DETAIL, customerId), adminToken, null,
                200);

        assertThat(decimal(detail, "balanceUsd")).isEqualByComparingTo("123.45");
        assertThat(decimal(detail, "holdUsd")).isEqualByComparingTo("0.45");
        assertThat(decimal(detail, "availableUsd")).as("123,45 − 0,45").isEqualByComparingTo("123.00");
    }

    /* ============================== Devoluciones ============================== */

    /**
     * Ida y vuelta EXACTA: lo devuelto es exactamente lo cobrado y el monedero vuelve al saldo de
     * partida. Se ataca el método real del caso de uso porque el reembolso solo se alcanza desde el
     * pedido; lo que se certifica aquí es el importe, no el flujo del pedido.
     */
    @Test
    @DisplayName("el reembolso devuelve exactamente lo cobrado y deja el saldo como estaba")
    void theRefundReturnsExactlyWhatWasCharged() {
        seedBalance(customerId, 9_000L);
        UUID orderId = UUID.randomUUID();

        walletUseCase.charge(customerId, 3_456L, orderId, "cargo-" + orderId, "pedido de prueba");
        assertThat(balanceInDb(customerId)).isEqualTo(5_544L);

        walletUseCase.refund(customerId, 3_456L, orderId, "reembolso-" + orderId, "devolución");
        assertThat(balanceInDb(customerId)).as("9000 − 3456 + 3456").isEqualTo(9_000L);

        List<Map<String, Object>> entries = movementsOldestFirst(customerToken);
        assertThat(entries).hasSize(2);
        assertThat(number(entries.get(0), AMOUNT_USD_FIELD)).as("el cobro va con signo negativo").isEqualTo(-3_456L);
        assertThat(number(entries.get(1), AMOUNT_USD_FIELD)).as("y la devolución con signo positivo").isEqualTo(3_456L);
        assertThat(number(entries.get(1), "balanceAfterCents")).isEqualTo(9_000L);
    }

    /** Reenviar el MISMO reembolso (misma clave) no devuelve el dinero dos veces. */
    @Test
    @DisplayName("repetir el mismo reembolso con la misma clave no devuelve el dinero dos veces")
    void repeatedRefundDoesNotReturnTwice() {
        seedBalance(customerId, 9_000L);
        UUID orderId = UUID.randomUUID();
        walletUseCase.charge(customerId, 3_456L, orderId, "cargo-" + orderId, "pedido de prueba");

        walletUseCase.refund(customerId, 3_456L, orderId, "reembolso-unico", "devolución");
        walletUseCase.refund(customerId, 3_456L, orderId, "reembolso-unico", "devolución repetida");

        assertThat(balanceInDb(customerId)).as("devuelto una sola vez").isEqualTo(9_000L);
        assertThat(entryCount(customerId)).as("un cobro y una devolución, nada más").isEqualTo(2L);
    }

    /* ============================== Autorización cruzada ============================== */

    /**
     * La wallet de otro no se toca: ni se lee, ni se recarga, ni se confirma su pago. El pago ajeno se
     * responde como inexistente (404) y no como prohibido, porque un 403 confirmaría que ese pago existe.
     */
    @Test
    @DisplayName("un usuario no puede operar la wallet de otro")
    void aUserCannotOperateAnotherUsersWallet() {
        seedBalance(customerId, 5_000L);
        seedBalance(intruderId, 100L);

        // Las palancas de dinero del panel son exclusivas del administrador.
        request(HttpMethod.POST, String.format(ADMIN_TOPUP, customerId), intruderToken,
                Map.of(AMOUNT_FIELD, 100_000L, DESCRIPTION_FIELD, "me regalo saldo"), null).expectStatus()
                .isForbidden();
        request(HttpMethod.POST, String.format(ADMIN_ADJUST, customerId), intruderToken,
                Map.of(AMOUNT_FIELD, -5_000L, DESCRIPTION_FIELD, "te vacío"), null).expectStatus().isForbidden();
        request(HttpMethod.GET, String.format(ADMIN_DETAIL, customerId), intruderToken, null, null).expectStatus()
                .isForbidden();

        // Cada uno ve SU saldo, nunca el del otro.
        assertThat(balanceOverHttp(customerToken)).isEqualTo(5_000L);
        assertThat(balanceOverHttp(intruderToken)).isEqualTo(100L);

        // Y el pago de otro no se confirma, ni por la vía simulada ni por la normal.
        UUID foreignPayment = paymentId(startTopUp(customerToken, 20_000L));
        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, foreignPayment), intruderToken, null, 404);
        json(HttpMethod.POST, String.format(ME_CONFIRM_REAL, foreignPayment), intruderToken, null, 404);

        assertThat(balanceInDb(customerId)).as("el dueño del pago no recibe el abono que otro intentó confirmar")
                .isEqualTo(5_000L);
        assertThat(balanceInDb(intruderId)).as("y el intruso tampoco").isEqualTo(100L);
    }

    /** Sin token no hay monedero: el saldo no es información pública. */
    @Test
    @DisplayName("sin autenticar no se puede consultar ninguna wallet")
    void unauthenticatedCannotQueryTheWallet() {
        client.get().uri(ME_WALLET).exchange().expectStatus().isUnauthorized();
        client.get().uri(ME_WALLET_TX).exchange().expectStatus().isUnauthorized();
        client.get().uri(String.format(ADMIN_DETAIL, customerId)).exchange().expectStatus().isUnauthorized();
    }

    /**
     * Consultar el extracto no puede CREAR el monedero. Cuando lo hacía, el buscador del panel enseñaba
     * monederos fantasma que no existían en la base.
     */
    @Test
    @DisplayName("el extracto de quien no tiene wallet va vacío y no la crea")
    void theStatementOfAUserWithoutWalletDoesNotCreateIt() {
        Map<String, Object> currentPage = json(HttpMethod.GET, ME_WALLET_TX, customerToken, null, 200);

        assertThat((List<?>) currentPage.get("items")).isEmpty();
        assertThat(number(currentPage, "totalElements")).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM wallet WHERE user_id = ?", Long.class, customerId))
                .as("consultar el extracto no abre monedero").isZero();
    }

    /* ============================== Utilidades ============================== */

    /** Usuario mínimo en la tabla real: lo que se certifica es el dinero, no el alta de la cuenta. */
    private UUID createUser(String email, String role) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at)"
                + " VALUES (?, ?, ?, true, now(), now())", id, email, role);
        return id;
    }

    /**
     * Saldo de partida escrito directamente. Es un ALTA-O-ACTUALIZACIÓN a propósito: varios movimientos
     * (la recarga, el alta manual) abren el monedero por su cuenta, y sembrar después no puede duplicar
     * la fila ni reventar por la clave única.
     */
    private void seedBalance(UUID userId, long centimos) {
        int updated = jdbcTemplate.update(
                "UPDATE wallet SET balance_usd_cents = ?, updated_at = now()" + " WHERE user_id = ?", centimos, userId);
        if (updated == 0) {
            jdbcTemplate.update(
                    "INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents, currency_default,"
                            + " status, created_at, updated_at) VALUES (?, ?, ?, 0, 'USD', 'ACTIVE', now(), now())",
                    UUID.randomUUID(), userId, centimos);
        }
    }

    private long balanceInDb(UUID userId) {
        Long balance = jdbcTemplate.queryForObject(
                "SELECT coalesce(max(balance_usd_cents), 0) FROM wallet" + " WHERE user_id = ?", Long.class, userId);
        return balance == null ? 0L : balance;
    }

    private long entryCount(UUID userId) {
        Long total = jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transaction t"
                + " JOIN wallet w ON w.id = t.wallet_id WHERE w.user_id = ?", Long.class, userId);
        return total == null ? 0L : total;
    }

    /** Importe REALMENTE cobrado al cliente, tal y como queda escrito en el pago. */
    private BigDecimal settledAmount(UUID payoutId) {
        return jdbcTemplate.queryForObject("SELECT settlement_amount FROM payment WHERE id = ?", BigDecimal.class,
                payoutId);
    }

    private long balanceOverHttp(String token) {
        return number(json(HttpMethod.GET, ME_WALLET, token, null, 200), "balanceUsdCents");
    }

    /**
     * Movimientos del extracto de ANTIGUO a RECIENTE. El API los devuelve al revés (la consulta ordena
     * por fecha descendente), así que basta con darle la vuelta a la página: reordenar por la fecha
     * serializada añadiría una dependencia del formato de fecha que no aporta nada.
     */
    private List<Map<String, Object>> movementsOldestFirst(String token) {
        Map<String, Object> currentPage = json(HttpMethod.GET, ME_WALLET_TX, token, null, 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) currentPage.get("items");
        List<Map<String, Object>> sorted = new ArrayList<>(items);
        Collections.reverse(sorted);
        return sorted;
    }

    private Map<String, Object> adminCredit(UUID userId, long centimos, String reason, String key) {
        return json(HttpMethod.POST, String.format(ADMIN_TOPUP, userId), adminToken,
                Map.of(AMOUNT_FIELD, centimos, DESCRIPTION_FIELD, reason, CLAVE_IDEM, key), 200);
    }

    private Map<String, Object> adminAdjustment(UUID userId, long centimos, String reason, String key) {
        return json(HttpMethod.POST, String.format(ADMIN_ADJUST, userId), adminToken,
                Map.of(AMOUNT_FIELD, centimos, DESCRIPTION_FIELD, reason, CLAVE_IDEM, key), 200);
    }

    /** Inicia una recarga en USD por el importe canónico indicado (en céntimos). */
    private Map<String, Object> startTopUp(String token, long centimosUsd) {
        return json(HttpMethod.POST, ME_RECHARGE, token, Map.of("method", CARD_METHOD, DISPLAY_CURRENCY, "USD",
                DISPLAY_AMOUNT, BigDecimal.valueOf(centimosUsd).movePointLeft(2)), 200);
    }

    /** Recarga + confirmación simulada: la única vía de acreditar saldo con la pasarela apagada. */
    private void topUpAndConfirm(String token, long centimosUsd) {
        UUID payoutId = paymentId(startTopUp(token, centimosUsd));
        json(HttpMethod.POST, String.format(ME_CONFIRM_MOCK, payoutId), token, null, 200);
    }

    private UUID paymentId(Map<String, Object> topUp) {
        return UUID.fromString(String.valueOf(topUp.get(PAYMENT_ID_FIELD)));
    }

    private long number(Map<String, Object> body, String campo) {
        Object valor = body.get(campo);
        assertThat(valor).as("el campo %s tiene que venir en la respuesta", campo).isNotNull();
        return ((Number) valor).longValue();
    }

    private BigDecimal decimal(Map<String, Object> body, String campo) {
        return new BigDecimal(String.valueOf(body.get(campo)));
    }

    private Map<String, Object> json(HttpMethod method, String uri, String token, Object body, int expectedStatus) {
        return json(method, uri, token, body, expectedStatus, null);
    }

    private Map<String, Object> json(HttpMethod method, String uri, String token, Object body, int expectedStatus,
            String idempotencyKey) {
        return request(method, uri, token, body, idempotencyKey).expectStatus().isEqualTo(expectedStatus)
                .expectBody(JSON).returnResult().getResponseBody();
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
