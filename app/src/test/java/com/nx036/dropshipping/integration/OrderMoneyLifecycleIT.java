package com.nx036.dropshipping.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El DINERO del ciclo de vida del pedido: cobro, reembolso, cancelación, comisión del afiliado y
 * comisión del operador, comprobados SIEMPRE con el importe exacto calculado a mano, al céntimo.
 *
 * <p>La regla de esta clase es que un 200 no prueba nada. Un reembolso que responde 200 y abona un
 * céntimo de menos —o el doble— sigue siendo un fallo, y es exactamente la clase de fallo que se cuela
 * cuando solo se comprueba el código de estado. Por eso cada caso contrasta el saldo del monedero, el
 * libro de movimientos y el importe registrado, no la respuesta HTTP.
 *
 * <p>Los importes de referencia salen de {@link OrderLifecycleSupport#expectedTotalCents(int)}: producto
 * (25,00 $/ud) + porte plano (5,00 $) + IVA del 21% sobre la suma. Una unidad = 36,30 $; dos = 66,55 $.
 */
@Tag("orders")
@Tag("partners")
class OrderMoneyLifecycleIT extends OrderLifecycleSupport {

    private static final String ADMIN = "ADMIN";
    private static final String OPERATOR = "OPERATOR";

    /** La clave del abono es UNA por pedido, lo cancele quien lo cancele: así no hay dos abonos posibles. */
    private static final String RETURN_KEY = "order-refund-";

    /* ==================== Cobro ==================== */

    @Test
    @DisplayName("pagar con saldo descuenta EXACTAMENTE el total del pedido (2 uds = 66,55 $) y cuadra el libro")
    void theChargeDeductsTheExactAmount() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        int expected = expectedTotalCents(2); // 5000 producto + 500 porte + 1155 IVA = 6655

        Map<String, Object> created = checkout(compradorId, productId, 2, "WALLET", null);
        UUID orderId = UUID.fromString(String.valueOf(created.get("id")));

        assertThat(expected).as("el importe de referencia se calcula a mano, no se lee del sistema").isEqualTo(6655);
        assertThat(totalOf(orderId)).as("total guardado en el pedido").isEqualTo(expected);
        assertThat(new BigDecimal(String.valueOf(created.get("total"))))
                .as("total devuelto por la API, en unidades de divisa").isEqualByComparingTo(new BigDecimal("66.55"));
        assertThat(balanceOf(compradorId)).as("saldo tras el cobro").isEqualTo(INITIAL_BALANCE_CENTS - expected);
        assertThat(sumTransactions(compradorId)).as("el libro tiene que cuadrar con el saldo movido")
                .isEqualTo(-(long) expected);
    }

    /* ==================== Reembolso del admin ==================== */

    @Test
    @DisplayName("el reembolso del admin devuelve EXACTAMENTE lo pagado: el saldo vuelve al importe de partida")
    void refundReturnsWhatWasPaidToTheCent() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        int expected = expectedTotalCents(2);
        UUID orderId = paidOrder(compradorId, productId, 2);
        long balanceAfterCharge = balanceOf(compradorId);

        assertThat(adminTransition(orderId, "refund", jwt.userToken(ADMIN))).isEqualTo(200);

        assertThat(statusOf(orderId)).isEqualTo("REFUNDED");
        assertThat(balanceOf(compradorId) - balanceAfterCharge).as("el abono tiene que ser el total, ni un céntimo más")
                .isEqualTo(expected);
        assertThat(balanceOf(compradorId)).as("y por tanto el saldo vuelve exactamente al de partida")
                .isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(sumTransactions(compradorId)).as("cobro y abono se anulan en el libro").isZero();
        assertThat(creditsWith(orderId, RETURN_KEY)).as("un único apunte de reembolso").isEqualTo(1);
    }

    @Test
    @DisplayName("el reembolso NO acepta importe: un importe inyectado en el cuerpo se ignora y se devuelve el pedido entero")
    void anAmountInjectedInTheBodyIsIgnored() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        int expected = expectedTotalCents(2);
        UUID orderId = paidOrder(compradorId, productId, 2);
        long balanceAfterCharge = balanceOf(compradorId);

        // El endpoint no declara cuerpo: reembolsa el pedido COMPLETO. Se le cuela un importe distinto por
        // todos los nombres plausibles para asegurarse de que ninguno se abre paso hasta el abono — ni uno
        // ridículo (que dejaría al cliente sin su dinero) ni uno enorme (que vaciaría la caja).
        Map<String, Object> maliciousBody = new LinkedHashMap<>();
        maliciousBody.put("amountCents", 1);
        maliciousBody.put("amount", 999_999);
        maliciousBody.put("totalCents", 999_999);
        maliciousBody.put("refundAmountCents", 999_999);

        assertThat(adminTransitionWithBody(orderId, "refund", jwt.userToken(ADMIN), maliciousBody)).isEqualTo(200);

        assertThat(balanceOf(compradorId) - balanceAfterCharge)
                .as("el abono es el total real del pedido, no el importe inyectado").isEqualTo(expected);
        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
    }

    @Test
    @DisplayName("el reembolso es idempotente: repetirlo sobre un pedido ya REFUNDED no duplica el abono")
    void aRepeatedRefundDoesNotDuplicateTheCredit() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 2);
        String admin = jwt.userToken(ADMIN);

        assertThat(adminTransition(orderId, "refund", admin)).isEqualTo(200);
        long balanceAfterFirst = balanceOf(compradorId);

        // Tres reintentos más: un doble clic, un reintento de red y una repetición manual.
        assertThat(adminTransition(orderId, "refund", admin)).isEqualTo(200);
        assertThat(adminTransition(orderId, "refund", admin)).isEqualTo(200);
        assertThat(adminTransition(orderId, "refund", admin)).isEqualTo(200);

        assertThat(balanceOf(compradorId)).as("el saldo no se mueve en los reintentos").isEqualTo(balanceAfterFirst)
                .isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).as("un solo apunte de reembolso en el libro").isEqualTo(1);
        assertThat(sumTransactions(compradorId)).as("el libro sigue cuadrado").isZero();
    }

    @Test
    @DisplayName("un pedido cancelado no se puede reembolsar: 422 y ni un céntimo se mueve")
    void aCancelledOneIsNotRefunded() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 2);
        String admin = jwt.userToken(ADMIN);

        assertThat(adminTransition(orderId, "cancel", admin)).isEqualTo(200);
        long balanceAfterCancel = balanceOf(compradorId);

        assertThat(adminTransition(orderId, "refund", admin)).as("reembolsar lo ya cancelado sería pagar dos veces")
                .isEqualTo(422);

        assertThat(balanceOf(compradorId)).isEqualTo(balanceAfterCancel).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).as("solo el de la cancelación").isEqualTo(1);
    }

    @Test
    @DisplayName("cancelar un pedido YA reembolsado no vuelve a abonar nada")
    void cancellingARefundedOneDoesNotCreditAgain() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 2);
        String admin = jwt.userToken(ADMIN);

        assertThat(adminTransition(orderId, "refund", admin)).isEqualTo(200);
        assertThat(adminTransition(orderId, "cancel", admin)).isEqualTo(200);

        assertThat(statusOf(orderId)).as("lo reembolsado se queda reembolsado").isEqualTo("REFUNDED");
        assertThat(balanceOf(compradorId)).as("el cliente ya cobró su reembolso: no cobra dos veces")
                .isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).as("un solo abono, el del reembolso").isEqualTo(1);
    }

    /* ==================== Cancelaciones ==================== */

    @Test
    @DisplayName("la cancelación del admin sobre un pedido PAGADO devuelve el total exacto")
    void adminCancellationReturnsTheTotal() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        int expected = expectedTotalCents(1); // 2500 + 500 + 630 = 3630
        UUID orderId = paidOrder(compradorId, productId, 1);
        long balanceAfterCharge = balanceOf(compradorId);

        assertThat(expected).isEqualTo(3630);
        assertThat(adminTransition(orderId, "cancel", jwt.userToken(ADMIN))).isEqualTo(200);

        assertThat(balanceOf(compradorId) - balanceAfterCharge).isEqualTo(expected);
        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).isEqualTo(1);
    }

    @Test
    @DisplayName("cancelar un pedido que tiene una fila de pago responde 200, no 500")
    void cancellingAnOrderWithPaymentRowRespondsFine() {
        // Visto en el navegador el 19-nov-2026: el pedido se cancelaba y se reembolsaba, pero la respuesta
        // era un 500 y la pantalla decía «error inesperado». El detalle calcula si hay factura leyendo el
        // pago, y esa lectura —fuera de transacción— reventaba al tocar el usuario del pago (LAZY). Las
        // demás pruebas pagan con saldo en el checkout, que NO crea fila en `payment`, y por eso no lo veían.
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 1);
        jdbcTemplate.update(
                "INSERT INTO payment (id, user_id, order_id, method, status, amount_usd_cents, settlement_currency,"
                        + " provider, purpose) VALUES (?, ?, ?, 'CARD', 'SUCCEEDED', ?, 'USD', 'wallet', 'ORDER_PAYMENT')",
                UUID.randomUUID(), compradorId, orderId, totalOf(orderId));

        assertThat(cancelAsCustomer(compradorId, orderId)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("la cancelación del cliente al monedero devuelve el total exacto y solo una vez")
    void customerCancellationReturnsTheTotal() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        int expected = expectedTotalCents(2);
        UUID orderId = paidOrder(compradorId, productId, 2);

        assertThat(cancelAsCustomer(compradorId, orderId)).isEqualTo(200);

        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).isEqualTo(1);
        assertThat(sumTransactions(compradorId)).isZero();

        // Reintentar la cancelación ya no procede (el pedido está CANCELLED) y no puede abonar de nuevo.
        assertThat(cancelAsCustomer(compradorId, orderId)).isEqualTo(422);
        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).isEqualTo(1);
        assertThat(totalOf(orderId)).as("el total del pedido no se toca al cancelar").isEqualTo(expected);
    }

    @Test
    @DisplayName("cancelar un pedido NO pagado no abona nada al monedero")
    void cancellingAnUnpaidOrderCreditsNothing() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = unpaidOrder(compradorId, productId, 2);

        assertThat(adminTransition(orderId, "cancel", jwt.userToken(ADMIN))).isEqualTo(200);

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
        assertThat(balanceOf(compradorId)).as("nunca se cobró, así que no hay nada que devolver")
                .isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(sumTransactions(compradorId)).as("ni un solo movimiento en el libro").isZero();
    }

    @Test
    @DisplayName("reembolsar un pedido NO pagado se rechaza: 422 y ni un céntimo al monedero")
    void refundingAnUnpaidOrderCreditsNothing() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = unpaidOrder(compradorId, productId, 2);

        // Hasta el 22-dic-2026 respondía 200 y abonaba el total: dinero creado de la nada.
        assertThat(adminTransition(orderId, "refund", jwt.userToken(ADMIN))).isEqualTo(422);

        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(sumTransactions(compradorId)).isZero();
        assertThat(statusOf(orderId)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("un operador no avanza un pedido sin cobrar, y cancelar uno que avanzó sin pagarse no abona nada")
    void anUnchargedOrderIsNeitherAdvancedByOperatorNorReturnsBalance() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        String operator = tokenOf(createUser(OPERATOR), OPERATOR);
        UUID orderId = unpaidOrder(compradorId, productId, 2);

        assertThat(adminTransition(orderId, "forward", operator)).isEqualTo(422);
        assertThat(statusOf(orderId)).isEqualTo("PENDING");

        forceStatus(orderId, "SHIPPED");
        assertThat(adminTransition(orderId, "cancel", jwt.userToken(ADMIN))).isEqualTo(200);
        assertThat(balanceOf(compradorId)).as("nunca se cobró").isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(sumTransactions(compradorId)).isZero();
    }

    @Test
    @DisplayName("la variante de OTRO producto no se vende: ni se crea el pedido ni se cobra")
    void aVariantOfAnotherProductIsNotSold() {
        UUID one = seedPurchaseScenario();
        UUID other = createActiveProduct();
        UUID compradorId = createBuyerWithBalance();

        assertThat(checkoutCode(compradorId, one, mainVariant(other), 1, "WALLET")).isBetween(400, 499);

        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM customer_order WHERE user_id = ?", Integer.class,
                compradorId)).isZero();
    }

    @Test
    @DisplayName("el comprador cancela mientras el administrador reembolsa: el dinero vuelve UNA vez")
    void cancellingAndRefundingAtOnceCreditsOnce() throws Exception {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 2);
        String admin = jwt.userToken(ADMIN);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Callable<Integer>> attempts = List.of(() -> cancelAsCustomer(compradorId, orderId),
                () -> adminTransition(orderId, "refund", admin));
        for (Future<Integer> r : pool.invokeAll(attempts)) {
            assertThat(r.get()).isLessThan(500);
        }
        pool.shutdown();

        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
        assertThat(creditsWith(orderId, RETURN_KEY)).isEqualTo(1);
    }

    @Test
    @DisplayName("dos cancelaciones simultáneas del mismo pedido abonan el dinero UNA sola vez")
    void twoSimultaneousCancellationsCreditOnce() throws Exception {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 2);
        String admin = jwt.userToken(ADMIN);

        // Dos peticiones a la vez es el escenario real del doble clic y del reintento del navegador. El
        // abono se sella con la misma clave de idempotencia, así que solo puede prosperar uno.
        List<Callable<Integer>> attempts = new ArrayList<>();
        attempts.add(() -> adminTransition(orderId, "cancel", admin));
        attempts.add(() -> adminTransition(orderId, "cancel", admin));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Integer>> results = pool.invokeAll(attempts);
        for (Future<Integer> r : results) {
            assertThat(r.get()).as("ninguna de las dos puede reventar con un 500").isLessThan(500);
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
        assertThat(creditsWith(orderId, RETURN_KEY)).as("un único abono pase lo que pase").isEqualTo(1);
        assertThat(balanceOf(compradorId)).as("el saldo vuelve al de partida, no al doble")
                .isEqualTo(INITIAL_BALANCE_CENTS);
    }

    /* ==================== Comisión del afiliado ==================== */

    @Test
    @DisplayName("con referido: el comprador paga 60,50 $ (10% menos), el afiliado gana 4,50 $ y el reembolso anula la comisión")
    void refundVoidsTheAffiliateCommission() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        Map<String, UUID> affiliate = seedReferringAffiliate(compradorId);
        UUID affiliateId = affiliate.get("affiliateId");

        // Cálculo a mano con descuento de referido:
        //   producto 5000 − 10% (500) = 4500 · porte 500 · IVA 21% de (4500+500) = 1050 → total 6050
        //   comisión del afiliado = 10% de la base cobrada por producto (4500) = 450
        int totalWithDiscount = 6050;
        long expectedCommission = 450L;

        UUID orderId = paidOrder(compradorId, productId, 2);

        assertThat(totalOf(orderId)).as("el descuento de referido tiene que estar dentro del total cobrado")
                .isEqualTo(totalWithDiscount);
        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS - totalWithDiscount);
        assertThat(affiliateCommissionAmount(orderId)).as("comisión generada").isEqualTo(expectedCommission);
        assertThat(affiliateCommissionStatus(orderId)).isEqualTo("PENDING");
        assertThat(affiliateEarnings(affiliateId)).isEqualTo(expectedCommission);

        assertThat(adminTransition(orderId, "refund", jwt.userToken(ADMIN))).isEqualTo(200);

        assertThat(affiliateCommissionStatus(orderId)).as("la venta se deshizo: la comisión se anula")
                .isEqualTo("REJECTED");
        assertThat(affiliateConversionStatus(orderId)).isEqualTo("CANCELLED");
        assertThat(affiliateEarnings(affiliateId)).as("y se le descuenta al afiliado, al céntimo").isZero();
        assertThat(balanceOf(compradorId)).as("al cliente se le devuelve lo que pagó de verdad")
                .isEqualTo(INITIAL_BALANCE_CENTS);
    }

    @Test
    @DisplayName("cancelar el pedido también anula la comisión del afiliado y le descuenta las ganancias")
    void cancellationVoidsTheAffiliateCommission() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        Map<String, UUID> affiliate = seedReferringAffiliate(compradorId);
        UUID affiliateId = affiliate.get("affiliateId");
        UUID orderId = paidOrder(compradorId, productId, 2);
        assertThat(affiliateEarnings(affiliateId)).isEqualTo(450L);

        assertThat(cancelAsCustomer(compradorId, orderId)).isEqualTo(200);

        assertThat(affiliateCommissionStatus(orderId)).isEqualTo("REJECTED");
        assertThat(affiliateConversionStatus(orderId)).isEqualTo("CANCELLED");
        assertThat(affiliateEarnings(affiliateId)).isZero();
        assertThat(balanceOf(compradorId)).isEqualTo(INITIAL_BALANCE_CENTS);
    }

    /* ==================== Comisión del operador ==================== */

    @Test
    @DisplayName("la comisión del operador NO existe antes de entregar y aparece justo al entregar, con el importe exacto")
    void operatorCommissionIsEarnedOnDelivery() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID operatorId = createUser(OPERATOR);
        String operator = tokenOf(operatorId, OPERATOR);
        UUID orderId = paidOrder(compradorId, productId, 2);

        // Cálculo a mano (ver OperatorCommissionService):
        //   coste congelado por unidad 2500 · 2 uds = 5000
        //   base sin IVA chino (13%): 5000 / 1,13 = 4424,7788
        //   comisión de una orden PROPIA (PLATFORM) = 10% → 442,4779 → 442 céntimos
        long expectedCommission = 442L;

        assertThat(operatorCommissions(operatorId)).as("recién pagado: nada ganado").isZero();
        assertThat(adminTransition(orderId, "forward", operator)).isEqualTo(200);
        assertThat(operatorCommissions(operatorId)).as("reenviar al proveedor no paga comisión").isZero();
        assertThat(adminTransition(orderId, "ship", operator)).isEqualTo(200);
        assertThat(operatorCommissions(operatorId)).as("marcar en camino tampoco").isZero();

        assertThat(adminTransition(orderId, "deliver", operator)).isEqualTo(200);

        assertThat(operatorCommissions(operatorId)).as("solo al ENTREGAR se registra la operación").isEqualTo(1);
        Map<String, Object> action = jdbcTemplate.queryForMap("SELECT commission_cny_cents, item_count,"
                + " action, order_source, commission_pct, operator_email FROM operator_order_action"
                + " WHERE order_id = ?", orderId);
        assertThat(((Number) action.get("commission_cny_cents")).longValue())
                .as("el código aplica el 10 por ciento de la base SIN IVA a las órdenes propias")
                .isEqualTo(expectedCommission);
        assertThat(((Number) action.get("item_count")).intValue()).as("unidades procesadas").isEqualTo(2);
        assertThat(action.get("action")).isEqualTo("DELIVERED");
        assertThat(action.get("order_source")).as("pedido del escaparate propio").isEqualTo("PLATFORM");
        assertThat(new BigDecimal(String.valueOf(action.get("commission_pct"))))
                .isEqualByComparingTo(new BigDecimal("10"));
        assertThat(action.get("operator_email")).as("la comisión queda a nombre de QUIEN entregó")
                .isEqualTo(emailOf(operatorId));

        Map<String, Object> earnings = operatorEarnings(operator);
        assertThat(((Number) earnings.get("totalCommissionCnyCents")).longValue())
                .as("lo que el operador ve en su panel, al céntimo").isEqualTo(expectedCommission);
        assertThat(((Number) earnings.get("operations")).longValue()).isEqualTo(1L);
        assertThat(earnings.get("currency")).isEqualTo("CNY");
    }

    @Test
    @DisplayName("entregar dos veces no duplica la comisión del operador")
    void deliveringTwiceDoesNotDuplicateTheCommission() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID operatorId = createUser(OPERATOR);
        String operator = tokenOf(operatorId, OPERATOR);
        UUID orderId = paidOrder(compradorId, productId, 2);
        advanceTo(orderId, "DELIVERED", operator);

        assertThat(adminTransition(orderId, "deliver", operator))
                .as("el segundo intento se rechaza por la máquina de estados").isEqualTo(422);

        assertThat(operatorCommissions(operatorId)).isEqualTo(1);
        assertThat(((Number) operatorEarnings(operator).get("totalCommissionCnyCents")).longValue()).isEqualTo(442L);
    }

    @Test
    @DisplayName("la comisión es de quien entrega: otro operador no se lleva nada del pedido ajeno")
    void commissionBelongsToWhoeverDelivers() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID deliveryId = createUser(OPERATOR);
        UUID onlookerId = createUser(OPERATOR);
        String delivery = tokenOf(deliveryId, OPERATOR);
        String onlooker = tokenOf(onlookerId, OPERATOR);
        UUID orderId = paidOrder(compradorId, productId, 2);

        advanceTo(orderId, "DELIVERED", delivery);

        assertThat(((Number) operatorEarnings(delivery).get("totalCommissionCnyCents")).longValue()).isEqualTo(442L);
        assertThat(((Number) operatorEarnings(onlooker).get("totalCommissionCnyCents")).longValue())
                .as("el operador que no entregó no gana nada").isZero();
        assertThat(operatorCommissions(onlookerId)).isZero();
    }

    @Test
    @DisplayName("un pedido cancelado o reembolsado nunca llega a generar comisión de operador")
    void noDeliveryNoOperatorCommission() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID operatorId = createUser(OPERATOR);
        String operator = tokenOf(operatorId, OPERATOR);
        UUID orderId = paidOrder(compradorId, productId, 2);

        advanceTo(orderId, "SHIPPED", operator);
        assertThat(adminTransition(orderId, "refund", jwt.userToken(ADMIN))).isEqualTo(200);

        assertThat(operatorCommissions(operatorId)).as("sin entrega no hay comisión").isZero();
        assertThat(adminTransition(orderId, "deliver", operator)).as("y ya no se puede entregar un pedido reembolsado")
                .isEqualTo(422);
        assertThat(operatorCommissions(operatorId)).isZero();
    }

    /* ==================== Inventario ==================== */

    @Test
    @DisplayName("el stock NO se mueve al comprar ni al cancelar/reembolsar: en dropshipping el inventario es del proveedor")
    void stockNeverMoves() {
        UUID productId = seedPurchaseScenario();
        UUID variantId = mainVariant(productId);
        UUID compradorId = createBuyerWithBalance();
        int initialStock = stockOf(variantId);
        assertThat(initialStock).isEqualTo(40);

        UUID orderId = paidOrderWithVariant(compradorId, productId, variantId, 2);
        assertThat(stockOf(variantId)).as("la venta no descuenta unidades").isEqualTo(initialStock);

        assertThat(adminTransition(orderId, "refund", jwt.userToken(ADMIN))).isEqualTo(200);

        // El "devolver el stock" del reembolso pasa por StockService.restoreForOrder, que es un no-op
        // DELIBERADO: la plataforma no mantiene inventario propio, el proveedor abastece bajo demanda y el
        // número de stock es informativo. La invariante correcta, por tanto, es que NO cambie nunca; si
        // algún día vuelve a descontarse, esta prueba lo caza tanto en la venta como en la devolución.
        assertThat(stockOf(variantId)).as("y la devolución tampoco lo repone, porque nunca se descontó")
                .isEqualTo(initialStock);

        UUID secondOrder = paidOrderWithVariant(compradorId, productId, variantId, 3);
        assertThat(cancelAsCustomer(compradorId, secondOrder)).isEqualTo(200);
        assertThat(stockOf(variantId)).as("mismo resultado por la vía de la cancelación del cliente")
                .isEqualTo(initialStock);
    }

    /* ==================== Utilidades del bloque ==================== */

    /** Nº de operaciones registradas (y por tanto comisiones) del operador dado. */
    private int operatorCommissions(UUID operatorId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM operator_order_action" + " WHERE operator_subject = ?", Integer.class,
                operatorId.toString());
        return n == null ? 0 : n;
    }
}
