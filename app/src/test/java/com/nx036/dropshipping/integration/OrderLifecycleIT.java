package com.nx036.dropshipping.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MÁQUINA DE ESTADOS del pedido, recorrida por HTTP de punta a punta contra el contexto completo y un
 * Postgres real. Cubre la matriz entera: para cada estado, la transición que debe prosperar y TODAS las
 * que deben rechazarse, más los estados terminales, la cancelación del cliente, la separación de poderes
 * entre ADMIN y OPERATOR y la robustez ante entradas basura.
 *
 * <p>Existe porque el ciclo del pedido no tenía ninguna prueba de integración: se comprobaba a trozos con
 * dobles, y ahí no se ve ni el orden de los estados, ni quién puede ejecutar cada paso, ni qué pasa al
 * repetir una operación. Lo que toca dinero vive en {@code OrderMoneyLifecycleIT}; aquí solo el estado.
 *
 * <p><b>Nota sobre estados forzados.</b> Algunas casillas de la matriz no se alcanzan por endpoint
 * ({@code AWAITING_PAYMENT} no lo produce ningún flujo actual, y llegar a REFUNDED antes de probar
 * "reembolsar lo reembolsado" cuesta un pedido entero). En esos casos el estado se escribe directamente
 * en la base y se documenta: es preferible a dejar la casilla sin probar.
 */
@Tag("orders")
@Tag("fulfillment")
class OrderLifecycleIT extends OrderLifecycleSupport {

    private static final String ADMIN = "ADMIN";
    private static final String OPERATOR = "OPERATOR";
    private static final String USER = "USER";

    /* ==================== Recorrido válido ==================== */

    @Test
    @DisplayName("el recorrido completo PAID → FORWARDED → SHIPPED → DELIVERED avanza y sella cada marca de tiempo")
    void fullOrderJourney() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        String admin = jwt.userToken(ADMIN);

        UUID orderId = paidOrder(compradorId, productId, 1);
        assertThat(statusOf(orderId)).as("pagar con saldo deja el pedido PAGADO").isEqualTo("PAID");

        assertThat(adminTransition(orderId, "forward", admin)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("FORWARDED");

        assertThat(adminTransition(orderId, "ship", admin)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("SHIPPED");

        assertThat(adminTransition(orderId, "deliver", admin)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("DELIVERED");

        // Las marcas de tiempo son lo que ve el cliente en su seguimiento: si no se sellan, el pedido
        // aparece entregado sin fecha de entrega.
        Map<String, Object> fila = jdbcTemplate.queryForMap("SELECT placed_at, forwarded_at, shipped_at,"
                + " delivered_at, cancelled_at FROM customer_order WHERE id = ?", orderId);
        assertThat(fila.get("placed_at")).as("fecha del pedido").isNotNull();
        assertThat(fila.get("forwarded_at")).as("fecha de reenvío al proveedor").isNotNull();
        assertThat(fila.get("shipped_at")).as("fecha de salida").isNotNull();
        assertThat(fila.get("delivered_at")).as("fecha de entrega").isNotNull();
        assertThat(fila.get("cancelled_at")).as("un pedido entregado no puede tener fecha de cancelación").isNull();
    }

    @Test
    @DisplayName("un pago externo deja el pedido PENDING y desde ahí sí se puede reenviar al proveedor")
    void pendingPaymentOrderIsForwarded() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();

        UUID orderId = unpaidOrder(compradorId, productId, 1);
        assertThat(statusOf(orderId)).as("con tarjeta el pedido queda pendiente de pago").isEqualTo("PENDING");
        assertThat(balanceOf(compradorId)).as("un pago externo NO toca el monedero").isEqualTo(INITIAL_BALANCE_CENTS);

        assertThat(adminTransition(orderId, "forward", jwt.userToken(ADMIN))).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("FORWARDED");
    }

    @Test
    @DisplayName("AWAITING_PAYMENT también admite el reenvío al proveedor (estado forzado: no lo crea ningún endpoint)")
    void awaitingPaymentIsForwarded() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = unpaidOrder(compradorId, productId, 1);
        // Ningún flujo actual escribe AWAITING_PAYMENT, pero forwardOrder lo acepta explícitamente: si
        // alguien lo reintroduce (pasarela con confirmación diferida) esta casilla ya está cubierta.
        forceStatus(orderId, "AWAITING_PAYMENT");

        assertThat(adminTransition(orderId, "forward", jwt.userToken(ADMIN))).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("FORWARDED");
    }

    /* ==================== Transiciones inválidas ==================== */

    @ParameterizedTest(name = "marcar en camino desde {0} se rechaza")
    @ValueSource(strings = {"PENDING", "AWAITING_PAYMENT", "PAID", "SHIPPED", "DELIVERED", "CANCELLED", "REFUNDED"})
    @DisplayName("«en camino» SOLO se admite desde FORWARDED: cualquier otro estado se rechaza con 422")
    void shipOnlyFromForwarded(String sourceStatus) {
        UUID orderId = orderInStatus(sourceStatus);

        assertThat(adminTransition(orderId, "ship", jwt.userToken(ADMIN)))
                .as("marcar en camino un pedido en %s", sourceStatus).isEqualTo(422);
        assertThat(statusOf(orderId)).as("el estado no puede haberse movido").isEqualTo(sourceStatus);
    }

    @ParameterizedTest(name = "entregar desde {0} se rechaza")
    @ValueSource(strings = {"PENDING", "AWAITING_PAYMENT", "PAID", "FORWARDED", "DELIVERED", "CANCELLED", "REFUNDED"})
    @DisplayName("«entregado» SOLO se admite desde SHIPPED: cualquier otro estado se rechaza con 422")
    void deliverOnlyFromInTransit(String sourceStatus) {
        UUID orderId = orderInStatus(sourceStatus);

        assertThat(adminTransition(orderId, "deliver", jwt.userToken(ADMIN)))
                .as("entregar un pedido en %s", sourceStatus).isEqualTo(422);
        assertThat(statusOf(orderId)).as("el estado no puede haberse movido").isEqualTo(sourceStatus);
    }

    @ParameterizedTest(name = "reenviar al proveedor desde {0} se rechaza con 422")
    @ValueSource(strings = {"SHIPPED", "DELIVERED", "CANCELLED", "REFUNDED"})
    @DisplayName("reenviar al proveedor un pedido que ya avanzó (o cancelado/reembolsado) se rechaza")
    void forwardingFromAnAdvancedStatusIsRejected(String sourceStatus) {
        UUID orderId = orderInStatus(sourceStatus);

        // Antes respondía 200 sin hacer nada, así que quien pulsaba el botón recibía lo que parecía una
        // confirmación de una operación que no había ocurrido — y sobre un pedido CANCELADO o REEMBOLSADO
        // eso es justo lo contrario de lo que debe contestar. Ahora rechaza, igual que ship/deliver/refund,
        // que siempre lanzaron 422 en estados imposibles; no había motivo para que este fuera la excepción.
        assertThat(adminTransition(orderId, "forward", jwt.userToken(ADMIN))).as("reenviar desde %s", sourceStatus)
                .isEqualTo(422);
        assertThat(statusOf(orderId)).as("el estado no puede haberse movido").isEqualTo(sourceStatus);
    }

    @Test
    @DisplayName("reenviar al proveedor un pedido YA enviado es idempotente: responde 200 y no lo mueve")
    void forwardingAnAlreadyShippedOrderIsIdempotent() {
        UUID orderId = orderInStatus("FORWARDED");

        // FORWARDED es el único estado avanzado que NO se rechaza: repetir la operación que ya se hizo es
        // idempotente a propósito, porque el panel puede repetir el clic o llegar dos peticiones a la vez.
        assertThat(adminTransition(orderId, "forward", jwt.userToken(ADMIN))).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("FORWARDED");
    }

    /* ==================== Estados terminales ==================== */

    @Test
    @DisplayName("cancelar un pedido ya cancelado es idempotente: 200 y sigue CANCELLED")
    void cancelAlreadyCancelled() {
        UUID orderId = orderInStatus("PAID");
        String admin = jwt.userToken(ADMIN);

        assertThat(adminTransition(orderId, "cancel", admin)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");

        assertThat(adminTransition(orderId, "cancel", admin)).as("segunda cancelación").isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("reembolsar un pedido ya reembolsado es idempotente: 200 y sigue REFUNDED")
    void refundAlreadyRefunded() {
        UUID orderId = orderInStatus("PAID");
        String admin = jwt.userToken(ADMIN);

        assertThat(adminTransition(orderId, "refund", admin)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("REFUNDED");

        assertThat(adminTransition(orderId, "refund", admin)).as("segundo reembolso").isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("REFUNDED");
    }

    @Test
    @DisplayName("no se puede reembolsar un pedido cancelado: 422 y el estado no cambia")
    void refundingACancelledOneIsRejected() {
        UUID orderId = orderInStatus("CANCELLED");

        assertThat(adminTransition(orderId, "refund", jwt.userToken(ADMIN))).isEqualTo(422);
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("cancelar un pedido reembolsado no lo toca: 200 y sigue REFUNDED")
    void cancelARefundedOne() {
        UUID orderId = orderInStatus("REFUNDED");

        // Pasarlo a CANCELLED borraba de su ficha que el dinero ya se había devuelto.
        assertThat(adminTransition(orderId, "cancel", jwt.userToken(ADMIN))).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("REFUNDED");
    }

    @Test
    @DisplayName("entregar un pedido ya entregado se rechaza con 422")
    void deliverAlreadyDelivered() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        String admin = jwt.userToken(ADMIN);
        UUID orderId = paidOrder(compradorId, productId, 1);
        advanceTo(orderId, "DELIVERED", admin);

        assertThat(adminTransition(orderId, "deliver", admin)).isEqualTo(422);
        assertThat(statusOf(orderId)).isEqualTo("DELIVERED");
    }

    /* ==================== Cancelación por el cliente ==================== */

    @Test
    @DisplayName("el cliente puede cancelar su pedido mientras está PAID (aún sin reenviar al proveedor)")
    void customerCancelsWhilePaid() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 1);

        assertThat(cancelAsCustomer(compradorId, orderId)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    @ParameterizedTest(name = "el cliente NO puede cancelar en {0}")
    @ValueSource(strings = {"PENDING", "AWAITING_PAYMENT", "FORWARDED", "SHIPPED", "DELIVERED", "CANCELLED",
            "REFUNDED"})
    @DisplayName("en cuanto el pedido sale de PAID la cancelación del cliente se rechaza con 422")
    void customerCannotCancelOutsidePaid(String sourceStatus) {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 1);
        forceStatus(orderId, sourceStatus);

        assertThat(cancelAsCustomer(compradorId, orderId)).as("cancelar como cliente en %s", sourceStatus)
                .isEqualTo(422);
        assertThat(statusOf(orderId)).isEqualTo(sourceStatus);
    }

    @Test
    @DisplayName("el pedido de OTRO cliente responde 404 al cancelarlo y al consultarlo (nunca se filtra que existe)")
    void anotherUsersOrderIsNeitherSeenNorCancelled() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID intruderId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 1);

        assertThat(cancelAsCustomer(intruderId, orderId))
                .as("un 403 confirmaría que el pedido existe; tiene que ser 404").isEqualTo(404);

        client.get().uri("/api/me/orders/" + orderId).header("Authorization", bearer(tokenOf(intruderId, USER)))
                .exchange().expectStatus().isNotFound();

        assertThat(statusOf(orderId)).as("el pedido de la víctima queda intacto").isEqualTo("PAID");
    }

    /* ==================== Separación de poderes ==================== */

    @Test
    @DisplayName("el OPERATOR puede procesar el pedido: reenviar, marcar en camino y entregar")
    void operatorCanProcess() {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID operatorId = createUser(OPERATOR);
        String operator = tokenOf(operatorId, OPERATOR);
        UUID orderId = paidOrder(compradorId, productId, 1);

        assertThat(adminTransition(orderId, "forward", operator)).isEqualTo(200);
        assertThat(adminTransition(orderId, "ship", operator)).isEqualTo(200);
        assertThat(adminTransition(orderId, "deliver", operator)).isEqualTo(200);
        assertThat(statusOf(orderId)).isEqualTo("DELIVERED");
    }

    @ParameterizedTest(name = "OPERATOR → POST {0} = 403")
    @CsvSource({"cancel, cancelar el pedido", "refund, reembolsar el pedido"})
    @DisplayName("el OPERATOR NO puede cancelar ni reembolsar: son operaciones con impacto financiero, solo de ADMIN")
    void operatorDoesNotTouchMoney(String action, String description) {
        UUID orderId = orderInStatus("PAID");
        UUID operatorId = createUser(OPERATOR);

        assertThat(adminTransition(orderId, action, tokenOf(operatorId, OPERATOR)))
                .as("%s siendo OPERATOR", description).isEqualTo(403);
        assertThat(statusOf(orderId)).as("el pedido no puede haberse movido").isEqualTo("PAID");
        assertThat(balanceOf(orderBuyer(orderId))).as("y el monedero tampoco")
                .isEqualTo(INITIAL_BALANCE_CENTS - expectedTotalCents(1));
    }

    @Test
    @DisplayName("el OPERATOR tampoco puede reembolsar ni cancelar EN LOTE (el gate por URL dejaba pasar el masivo)")
    void operatorCannotRunFinancialBatches() {
        UUID orderId = orderInStatus("PAID");
        UUID operatorId = createUser(OPERATOR);
        String operator = tokenOf(operatorId, OPERATOR);
        List<String> ids = List.of(orderId.toString());

        assertThat(postBatch("/api/admin/orders/bulk-refund", operator, ids)).isEqualTo(403);
        assertThat(postBatch("/api/admin/orders/bulk-cancel", operator, ids)).isEqualTo(403);
        assertThat(statusOf(orderId)).isEqualTo("PAID");
    }

    @Test
    @DisplayName("el OPERATOR no puede crear ni importar pedidos, ni asomarse a los monederos")
    void operatorCannotCreateOrdersOrSeeWallets() {
        UUID operatorId = createUser(OPERATOR);
        String operator = tokenOf(operatorId, OPERATOR);

        assertThat(postEmpty("/api/admin/orders", operator)).as("crear pedido manual").isEqualTo(403);
        assertThat(postEmpty("/api/admin/orders/import", operator)).as("importar pedidos").isEqualTo(403);
        assertThat(postEmpty("/api/admin/orders/demo", operator)).as("crear pedido de demo").isEqualTo(403);

        client.get().uri("/api/admin/wallets").header("Authorization", bearer(operator)).exchange().expectStatus()
                .isForbidden();
    }

    @Test
    @DisplayName("un cliente normal no puede ejecutar NINGUNA transición del panel de administración")
    void customerCannotOperateThePanel() {
        UUID orderId = orderInStatus("PAID");
        UUID otherId = createBuyerWithBalance();
        String client = tokenOf(otherId, USER);

        for (String action : List.of("forward", "ship", "deliver", "cancel", "refund")) {
            assertThat(adminTransition(orderId, action, client)).as("cliente → %s", action).isEqualTo(403);
        }
        assertThat(statusOf(orderId)).isEqualTo("PAID");
    }

    @Test
    @DisplayName("sin token, las transiciones del panel responden 401 y no 403")
    void anonymousCannotOperateThePanel() {
        UUID orderId = orderInStatus("PAID");

        for (String action : List.of("forward", "ship", "deliver", "cancel", "refund")) {
            client.post().uri(ADMIN_ORDERS + orderId + "/" + action).exchange().expectStatus().isUnauthorized();
        }
        assertThat(statusOf(orderId)).isEqualTo("PAID");
    }

    /* ==================== Robustez de las entradas ==================== */

    @ParameterizedTest(name = "{0} sobre un pedido inexistente responde 404")
    @ValueSource(strings = {"forward", "ship", "deliver", "cancel", "refund"})
    @DisplayName("un pedido que no existe se responde 404, nunca un 500")
    void missingOrderReturns404(String action) {
        assertThat(adminTransition(UUID.randomUUID(), action, jwt.userToken(ADMIN))).isEqualTo(404);
    }

    @ParameterizedTest(name = "{0} con un identificador mal formado responde 400")
    @ValueSource(strings = {"forward", "ship", "deliver", "cancel", "refund"})
    @DisplayName("un identificador que no es UUID se responde 400, nunca un 500")
    void invalidIdentifierReturns400(String action) {
        int codeText = client.post().uri("/api/admin/orders/no-soy-un-uuid/" + action)
                .header("Authorization", bearer(jwt.userToken(ADMIN))).exchange().returnResult(Void.class).getStatus()
                .value();
        assertThat(codeText).isEqualTo(400);
    }

    @Test
    @DisplayName("el detalle de un pedido inexistente responde 404 tanto al admin como al cliente")
    void missingDetailReturns404() {
        UUID compradorId = createBuyerWithBalance();

        client.get().uri(ADMIN_ORDERS + UUID.randomUUID()).header("Authorization", bearer(jwt.userToken(ADMIN)))
                .exchange().expectStatus().isNotFound();
        client.get().uri("/api/me/orders/" + UUID.randomUUID())
                .header("Authorization", bearer(tokenOf(compradorId, USER))).exchange().expectStatus().isNotFound();
    }

    /* ==================== Utilidades del bloque ==================== */

    /**
     * Pedido real (comprado y pagado con saldo) colocado en el estado pedido.
     *
     * <p>Hasta FORWARDED/SHIPPED/DELIVERED se llega por los endpoints reales, que es donde vive la
     * lógica; PENDING, AWAITING_PAYMENT, CANCELLED y REFUNDED se escriben en la base porque llegar a
     * ellos por HTTP implicaría ejecutar justo la operación que la prueba quiere examinar después.
     */
    private UUID orderInStatus(String status) {
        UUID productId = seedPurchaseScenario();
        UUID compradorId = createBuyerWithBalance();
        UUID orderId = paidOrder(compradorId, productId, 1);
        if ("PAID".equals(status)) {
            return orderId;
        }
        if (List.of("FORWARDED", "SHIPPED", "DELIVERED").contains(status)) {
            advanceTo(orderId, status, jwt.userToken(ADMIN));
            return orderId;
        }
        forceStatus(orderId, status);
        return orderId;
    }

    private UUID orderBuyer(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT user_id FROM customer_order WHERE id = ?", UUID.class, orderId);
    }

    private int postBatch(String uri, String token, List<String> ids) {
        return client.post().uri(uri).header("Authorization", bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(ids).exchange().returnResult(Void.class).getStatus().value();
    }

    private int postEmpty(String uri, String token) {
        return client.post().uri(uri).header("Authorization", bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of()).exchange().returnResult(Void.class).getStatus().value();
    }
}
