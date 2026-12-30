package com.nx036.dropshipping.orders.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.messaging.application.chat.ChatContext;
import com.nx036.dropshipping.orders.application.service.OrderWaybills;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrdersToolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private OrderUseCase orders;
    private OrdersTool tool;

    private final UUID whoAsks = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = Mockito.mock(OrderUseCase.class);
        tool = new OrdersTool(orders, mapper, new OrderWaybills(Mockito.mock(OrderShipmentRepository.class)));
    }

    private Order placeOrder(String number, Instant date, OrderStatus status) {
        Order o = new Order();
        o.setOrderNumber(number);
        o.setPlacedAt(date);
        o.setStatus(status);
        o.setTotalCents(2990);
        o.setCurrency("EUR");
        o.setTrackingNumber("YT" + number);
        o.setShippingCarrier("YunExpress");
        return o;
    }

    @Test
    @DisplayName("Sin sesión la herramienta ni siquiera se ofrece al modelo")
    void anonymousDoesNotHaveIt() {
        assertFalse(tool.allowedFor(new ChatContext(null, "es")));
        assertTrue(tool.allowedFor(new ChatContext(whoAsks, "es")));
    }

    @Test
    @DisplayName("Consulta SIEMPRE por el usuario de la sesión, nunca por lo que diga el modelo")
    void queriesByTheSessionUser() throws Exception {
        Mockito.when(orders.listMyOrders(Mockito.any())).thenReturn(List.of());
        // El modelo intenta colar el pedido de otra persona en los argumentos.
        JsonNode maliciousArguments = mapper
                .readTree("{\"userId\":\"00000000-0000-0000-0000-000000000666\",\"numero\":\"NX-DE-OTRO\"}");

        tool.execute(maliciousArguments, new ChatContext(whoAsks, "es"));

        ArgumentCaptor<UUID> captured = ArgumentCaptor.forClass(UUID.class);
        Mockito.verify(orders).listMyOrders(captured.capture());
        assertEquals(whoAsks, captured.getValue());
    }

    @Test
    @DisplayName("Devuelve los cinco últimos, del más reciente al más antiguo")
    void returnsTheLastFive() throws Exception {
        Instant now = Instant.parse("2026-08-26T10:00:00Z");
        Mockito.when(orders.listMyOrders(whoAsks))
                .thenReturn(List.of(placeOrder("NX-1", now.minusSeconds(600), OrderStatus.DELIVERED),
                        placeOrder("NX-2", now.minusSeconds(300), OrderStatus.SHIPPED),
                        placeOrder("NX-3", now.minusSeconds(100), OrderStatus.PAID),
                        placeOrder("NX-4", now.minusSeconds(90), OrderStatus.PAID),
                        placeOrder("NX-5", now.minusSeconds(80), OrderStatus.PAID),
                        placeOrder("NX-6", now.minusSeconds(70), OrderStatus.PAID)));

        JsonNode output = mapper.readTree(tool.execute(mapper.createObjectNode(), new ChatContext(whoAsks, "es")));

        assertEquals(5, output.get("pedidos").size());
        assertEquals("NX-6", output.get("pedidos").get(0).get("numero").asText());
        assertEquals("NX-2", output.get("pedidos").get(4).get("numero").asText());
    }

    @Test
    @DisplayName("El resumen lleva seguimiento e importe pagado, que son datos de esa persona")
    void summaryWithTracking() throws Exception {
        Mockito.when(orders.listMyOrders(whoAsks))
                .thenReturn(List.of(placeOrder("NX-9", Instant.parse("2026-08-20T09:00:00Z"), OrderStatus.SHIPPED)));

        JsonNode output = mapper.readTree(tool.execute(mapper.createObjectNode(), new ChatContext(whoAsks, "es")));
        JsonNode one = output.get("pedidos").get(0);

        assertEquals("YTNX-9", one.get("seguimiento").asText());
        assertEquals("YunExpress", one.get("transportista").asText());
        assertEquals("SHIPPED", one.get("estado").asText());
        assertEquals(29.90, one.get("total").asDouble(), 0.001);
        assertEquals("EUR", one.get("moneda").asText());
    }

    @Test
    @DisplayName("Sin pedidos devuelve una lista vacía, no un error")
    void noOrders() throws Exception {
        Mockito.when(orders.listMyOrders(whoAsks)).thenReturn(List.of());

        JsonNode output = mapper.readTree(tool.execute(mapper.createObjectNode(), new ChatContext(whoAsks, "es")));

        assertTrue(output.get("pedidos").isEmpty());
    }
}
