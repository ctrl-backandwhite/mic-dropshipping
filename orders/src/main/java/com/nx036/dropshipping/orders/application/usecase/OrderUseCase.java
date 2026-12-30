package com.nx036.dropshipping.orders.application.usecase;

import com.nx036.dropshipping.common.application.BaseUseCase;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.CreateOrderRequest;
import com.nx036.dropshipping.orders.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.orders.domain.model.Order;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Use-case port for customer orders; operates on the {@link Order} domain model.
 * Covers partner (B2B), admin and authenticated-customer (B2C) flows. Logic moved
 * out of the legacy {@code OrderService}; admin/me read rows are enriched in the
 * use case (customerEmail/shopName/supplierName) and carried on the model.
 */
public interface OrderUseCase extends BaseUseCase<Order, Order, UUID> {

    /* ============ Core ============ */

    /** Creates an order, computing totals and snapshotting line items. */
    Order createOrder(UUID partnerAppId, UUID userId, CreateOrderRequest req);

    /** Pedido que llega firmado de una tienda conectada. Repetir la misma referencia devuelve el mismo pedido. */
    Order createShopOrder(UUID shopConnectionId, UUID userId, CreateOrderRequest req);

    /**
     * DROP-690: admin manual order creation. Resolves the buyer by email (optional; must exist when
     * provided) and reuses the core {@link #createOrder} flow. Used by the admin "create order" and
     * "import orders" actions.
     */
    Order createManualOrder(String customerEmail, CreateOrderRequest req);

    /** Single order by id (throws when missing). */
    Order getOrder(UUID id);

    /** Orders placed through the given partner application. */
    List<Order> listForPartner(UUID partnerAppId);

    /* ============ Partner (JWT) ============ */

    /** Creates an order for the partner resolved from the JWT. */
    Order createOrderForPartner(Jwt jwt, CreateOrderRequest req);

    /** Lists the orders of the partner resolved from the JWT. */
    List<Order> listForPartner(Jwt jwt);

    /** Single order for a partner. */
    Order getPartnerOrder(Jwt jwt, UUID id);

    /* ============ Admin ============ */

    /** A page of enriched admin orders (most-recent-first) + the grand total for the filter. */
    record OrderPage(List<Order> items, int page, int size, long total) {
    }

    /**
     * Filtro de fecha del listado de pedidos, con la MISMA semántica que el filtro del panel: {@code from}
     * y {@code to} acotan un intervalo (ambos inclusive, día entero), y {@code year}/{@code month}/
     * {@code day} filtran cada componente de forma independiente —así «día 15» trae el 15 de cualquier mes,
     * sin exigir año ni mes—. Todas las condiciones presentes se combinan como «y». La fecha de referencia
     * es {@code placedAt} y, en su defecto, {@code createdAt}, interpretada en UTC (igual en el índice y en
     * el fallback). Un filtro sin ningún campo no acota nada.
     */
    record AdminOrderDateFilter(LocalDate from, LocalDate to, Integer year, Integer month, Integer day) {
        public static final AdminOrderDateFilter EMPTY = new AdminOrderDateFilter(null, null, null, null, null);

        public boolean isEmpty() {
            return from == null && to == null && year == null && month == null && day == null;
        }
    }

    /**
     * Paginated admin order listing, most-recent-first. Primary source is the OpenSearch {@code orders}
     * index (paginate/sort/filter); the page's orders are then loaded + enriched from the DB. Falls back
     * to a DB listing when the index is unavailable. {@code dates} filtra por fecha en el servidor (ver
     * {@link AdminOrderDateFilter}); {@code null} equivale a {@link AdminOrderDateFilter#EMPTY}.
     */
    OrderPage pageAdminOrders(String status, String q, AdminOrderDateFilter dates, int page, int size);

    /**
     * Igual que el anterior, pero además solo con los pedidos que cumplan {@code filtro}.
     *
     * <p>El filtro es una propiedad CALCULADA —p. ej. «el canal ya no admitiría su mercancía»—, que el
     * índice de OpenSearch no conoce, así que aquí NO se sirve del índice: se filtra la lista de la base de
     * datos y la página y el total salen de ese resultado. Más lento que el listado normal, y por eso solo
     * se usa cuando el panel pide el filtro.
     */
    OrderPage pageAdminOrders(String status, String q, AdminOrderDateFilter dates, Predicate<Order> filter, int page,
            int size);

    /** Admin order detail (enriched, with items + shipping address), localised to {@code lang}. */
    Order getAdminOrderDetail(UUID id, String lang);

    /** El pedido con sus líneas tal como se guardaron, sin juntar las del mismo producto; títulos en {@code lang}. */
    Order getStoredOrder(UUID id, String lang);

    /** Move a payable order to FORWARDED and publish {@code order.forwarded}. */
    Order forwardOrder(UUID id);

    /** Mark order SHIPPED and publish {@code order.shipped}. */
    Order shipOrder(UUID id);

    /** Mark order DELIVERED and publish {@code order.delivered}. */
    Order deliverOrder(UUID id);

    /** Mark order CANCELLED and publish {@code order.cancelled}. */
    Order cancelOrder(UUID id);

    /**
     * Cancela una compra al proveedor y, con ella, el PEDIDO entero: reembolso, correo y las demás compras
     * sin comprar, como {@link #cancelOrder}. La compra se queda con el motivo del admin. Un pedido ya
     * cancelado o reembolsado no se toca ni se reembolsa otra vez.
     */
    Order cancelOrderFromPurchase(UUID purchaseId, String reason);

    /**
     * Cierra en silencio un pedido que NUNCA se cobró (sustituido por otro más reciente del mismo comprador,
     * o caducado sin pago): lo pasa a CANCELLED con {@code motivo} en las notas, retira lo que aún no se ha
     * comprado, libera el cupón, anula los cobros en curso y rechaza la comisión de afiliado. No manda correo
     * ni aviso al comprador: no es una cancelación suya, es limpieza de un intento abandonado.
     *
     * <p>No hace nada —y devuelve {@code false}— si el pedido ya no está sin pagar (PENDING / AWAITING_PAYMENT),
     * si tiene un pago cobrado o si tiene un pago en cripto en curso (el comprador puede estar enviando el
     * depósito). Es idempotente.
     *
     * @return cierto si el pedido se canceló
     */
    boolean cancelWithoutCharge(UUID orderId, String reason);

    /** Administrative refund: mark REFUNDED, credit the buyer wallet and publish {@code order.refunded}. */
    Order refundOrder(UUID id);

    /** Quick demo order creator — disabled outside dev/staging. */
    Order createDemoOrder();

    /* ============ Me (B2C) ============ */

    /** Authenticated user's own orders, newest first. */
    List<Order> listMyOrders(UUID userId);

    /**
     * TODOS los pedidos del usuario, también los intentos que nunca se cobraron, del más reciente al más antiguo.
     * Es para la exportación de datos personales: lo que se le entrega es todo lo que guardamos de él, no lo que
     * enseña «Mis pedidos».
     */
    List<Order> listAllMyOrders(UUID userId);

    /**
     * Una página de los pedidos del usuario, filtrada en el servidor, más los años en que tiene pedidos
     * (para el desplegable del filtro, que no puede salir de una sola página).
     */
    record MyOrderPage(List<Order> items, int page, int size, long total, List<Integer> years) {
    }

    /**
     * «Mis pedidos» paginado. Mismos filtros que el panel (estado, texto y fechas), pero las fechas se leen
     * en la zona horaria de quien mira: «los del día 3» es el día 3 en SU reloj. {@code zone} nulo = UTC.
     */
    MyOrderPage pageMyOrders(UUID userId, String status, String q, AdminOrderDateFilter dates, ZoneId zone, int page,
            int size);

    /** Checkout the authenticated user's cart, optionally charging the wallet, and publish the outbox event. */
    Order checkout(UUID userId, MeCheckoutDtoIn req, String idem);

    /** Order detail for the authenticated user (ownership-checked); resolves the request language. */
    Order getMyOrderDetail(UUID userId, UUID id, String lang);

    /**
     * Customer self-cancellation from their orders panel. Only allowed while the order is {@code PAID}
     * (paid but not yet forwarded to the supplier): refunds the money and marks the order CANCELLED.
     * The money always goes back to the original method: card/PayPal via the provider (with its own
     * processing time), or the wallet when the order was paid with it.
     */
    Order cancelMyOrder(UUID userId, UUID orderId);
}
