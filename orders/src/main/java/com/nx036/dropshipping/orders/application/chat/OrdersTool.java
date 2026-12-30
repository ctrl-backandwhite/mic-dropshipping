package com.nx036.dropshipping.orders.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nx036.dropshipping.messaging.application.chat.ChatContext;
import com.nx036.dropshipping.messaging.application.chat.ChatTool;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatToolSpec;
import com.nx036.dropshipping.orders.application.service.OrderWaybills;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.model.Order;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/**
 * Los pedidos de quien pregunta: estado, envío y seguimiento.
 *
 * <p>
 * <b>El usuario sale del contexto de seguridad, nunca de los argumentos.</b> El
 * modelo no recibe ninguna forma de pedir «el pedido NX-1234» a secas: se le
 * dan los pedidos de la sesión y punto. Si el identificador viniera en los
 * argumentos, bastaría con que alguien escribiera el número de otra persona
 * —o con que el modelo se lo inventara— para leer un pedido ajeno.
 */
@Component
@RequiredArgsConstructor
public class OrdersTool implements ChatTool {

    /** Los últimos pedidos: más allá, la conversación deja de ser útil y el contexto se dispara. */
    private static final int MAX_ORDERS = 5;

    private final OrderUseCase orders;
    private final ObjectMapper mapper;
    private final OrderWaybills waybills;

    @Override
    public ChatToolSpec spec() {
        return new ChatToolSpec("consultar_mis_pedidos",
                "Devuelve los últimos pedidos de la persona con la que hablas: número, estado, fechas, "
                        + "transportista y número de seguimiento. No admite argumentos: siempre son los "
                        + "pedidos de quien pregunta.",
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");
    }

    /** Sin sesión no existe: al modelo ni se le ofrece, así que no puede intentarlo. */
    @Override
    public boolean allowedFor(ChatContext context) {
        return !context.anonymous();
    }

    @Override
    public String execute(JsonNode arguments, ChatContext context) {
        List<Order> mine = orders.listMyOrders(context.userId());
        ObjectNode output = mapper.createObjectNode();
        ArrayNode items = output.putArray("pedidos");
        mine.stream().sorted(Comparator.comparing(Order::getPlacedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(MAX_ORDERS).forEach(order -> items.add(summarize(order)));
        return output.toString();
    }

    private ObjectNode summarize(Order order) {
        ObjectNode node = mapper.createObjectNode();
        node.put("numero", order.getOrderNumber());
        node.put("estado", order.getStatus() != null ? order.getStatus().name() : null);
        node.put("fecha", order.getPlacedAt() != null ? order.getPlacedAt().toString() : null);
        node.put("enviado", order.getShippedAt() != null ? order.getShippedAt().toString() : null);
        node.put("entregado", order.getDeliveredAt() != null ? order.getDeliveredAt().toString() : null);
        node.put("transportista", order.getShippingCarrier());
        node.put("seguimiento", waybills.forBuyer(order));
        node.put("estado_del_envio", order.getTrackingStatus());
        // El importe que pagó esa persona sí es suyo y puede preguntarlo. Va en la moneda del
        // pedido y ya sumado: aquí no se calcula nada, solo se lee lo que quedó registrado.
        node.put("total", order.getTotalCents() / 100.0);
        node.put("moneda", order.getCurrency());
        return node;
    }
}
