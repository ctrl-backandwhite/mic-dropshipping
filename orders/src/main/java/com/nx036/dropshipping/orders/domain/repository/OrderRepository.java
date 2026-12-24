package com.nx036.dropshipping.orders.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain repository port for {@link Order}. Implemented by an infrastructure
 * adapter bridging to Spring Data JPA. Distinct from the legacy Spring Data
 * interface with the same simple name in
 * {@code infrastructure.persistence.repository} (kept for out-of-cluster consumers).
 */
public interface OrderRepository extends BaseRepository<Order, Order, UUID> {

    /** Looks up an order by its unique human-facing order number. */
    Optional<Order> findByOrderNumber(String orderNumber);

    /** Looks up an order by its carrier tracking number (used by inbound Cainiao webhooks). */
    Optional<Order> findByTrackingNumber(String trackingNumber);

    /** Orders placed through the given partner application. */
    List<Order> findByPartnerAppId(UUID partnerAppId);

    /**
     * Los pedidos de un usuario. «Mis pedidos» hacía {@code findAll()} de la tienda entera y filtraba por
     * usuario en memoria: cada visita leía toda la tabla.
     */
    List<Order> findByUserId(UUID userId);

    /** Single order by id as an {@link Optional} (ownership checks in the use case). */
    Optional<Order> findById(UUID id);

    /**
     * El pedido con su fila BLOQUEADA hasta el fin de la transacción. Lo usan quien lo cobra y quien lo cancela
     * sin cobro: sin cerrojo, un cobro con saldo y una cancelación simultáneos dejaban el pedido CANCELLED con
     * el dinero ya debitado. Orden de cerrojos en todo el código: primero los pagos, después el pedido.
     */
    Optional<Order> findByIdForUpdate(UUID id);

    /**
     * Página de la bandeja de incidencias de envío (envío abandonado y aún sin guía), el más reciente
     * primero. Se pagina EN SERVIDOR: no se carga la tabla entera de pedidos para filtrarla en memoria.
     */
    Page<Order> findFailedFulfillments(Pageable pageable);

    /**
     * Ids de los pedidos en alguno de esos estados. Es una consulta por estado y no {@code findAll()} +
     * filtro: el sondeo de envíos la hace cada minuto y cargar la tabla entera de pedidos para quedarse con
     * un puñado cuesta más cuanto más vende la tienda.
     */
    List<UUID> findIdsByStatusIn(Collection<OrderStatus> statuses);

    /**
     * Ids de los pedidos de un usuario en alguno de esos estados. Es lo que busca el checkout para sustituir
     * los pedidos sin pagar del comprador: por el índice de {@code user_id}, sin cargar sus pedidos enteros.
     */
    List<UUID> findIdsByUserIdAndStatusIn(UUID userId, Collection<OrderStatus> statuses);

    /**
     * Ids de los pedidos en esos estados creados ANTES de {@code limite}, los más antiguos primero y como
     * mucho {@code max}. Lo usa la caducidad de pedidos sin pagar: por lotes acotados y por el índice
     * parcial de los estados sin pagar, nunca con un {@code findAll()}.
     */
    List<UUID> findIdsByStatusInAndCreatedAtBefore(Collection<OrderStatus> statuses, Instant limite, int max);

    /**
     * De esos pedidos, los que alguna vez movieron dinero: un pago cobrado o reembolsado, o un movimiento del
     * monedero (cobro de un pedido pagado con saldo). Un pedido cancelado que no está aquí nunca se cobró.
     */
    List<UUID> findIdsWithMoneyMoved(Collection<UUID> orderIds);
}
