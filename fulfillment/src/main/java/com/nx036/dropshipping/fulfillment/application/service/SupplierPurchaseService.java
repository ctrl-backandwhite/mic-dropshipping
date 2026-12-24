package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentErrorCode;
import com.nx036.dropshipping.fulfillment.domain.enums.SourcingStage;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseItemEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseItemRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseRepository.OrderBuyer;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseRepository.QueueRow;
import com.nx036.dropshipping.orders.application.port.SupplierPurchases;
import com.nx036.dropshipping.orders.application.service.OrderWaybills;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * El tramo que va del cobro al cliente hasta que la mercancía sale del almacén chino.
 *
 * <p>Antes de esto el sistema saltaba directamente de «pagado» a «guía internacional creada», y eso
 * daba por supuesto que el producto ya existía en algún sitio. No existe: hay que comprarlo en 1688,
 * el proveedor lo manda al almacén de Dongguan y allí lo reempaquetan. Este servicio registra esos
 * hitos y, sobre todo, impide que se genere una guía —que se paga y arranca el reloj del seguimiento—
 * para mercancía que todavía nadie ha comprado.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupplierPurchaseService implements SupplierPurchases {

    /** Estados en los que el bulto aún no ha salido hacia el almacén. */
    private static final Set<SupplierPurchaseStatus> NOT_ON_THE_MOVE = EnumSet.of(SupplierPurchaseStatus.PENDING,
            SupplierPurchaseStatus.PURCHASED);

    /** Lo que el admin tiene por delante: comprar, esperar al proveedor, o registrar el empaquetado. */
    private static final Set<SupplierPurchaseStatus> OPEN = EnumSet.of(SupplierPurchaseStatus.PENDING,
            SupplierPurchaseStatus.PURCHASED, SupplierPurchaseStatus.IN_TRANSIT, SupplierPurchaseStatus.AT_WAREHOUSE);

    /**
     * Lo que se ve en el tablero: lo pendiente y además lo ya re-empaquetado.
     *
     * <p>No coincide con {@link #OPEN} a propósito. Una compra re-empaquetada ya no da trabajo, pero
     * desaparecía de la pantalla en cuanto se marcaba y no había forma de volver a verla: preguntar
     * «¿qué pasó con el bulto que mandé a empaquetar?» obligaba a rehacer el camino desde el pedido.
     * La cola de exportación sigue usando {@code OPEN}, porque lo re-empaquetado no debe volver a
     * salir en el fichero.
     */
    private static final Set<SupplierPurchaseStatus> BOARD = EnumSet.of(SupplierPurchaseStatus.PENDING,
            SupplierPurchaseStatus.PURCHASED, SupplierPurchaseStatus.IN_TRANSIT, SupplierPurchaseStatus.AT_WAREHOUSE,
            SupplierPurchaseStatus.PACKED);

    /**
     * El almacén destruye sin compensación un bulto que lleve 30 días sin instrucciones. Se avisa a los
     * 20 para que quede margen de reacción: el aviso a los 29 no sirve de nada.
     */
    private static final Duration DESTRUCTION_WARNING = Duration.ofDays(20);

    private final SupplierPurchaseRepository purchaseRepository;
    private final SupplierPurchaseItemRepository itemRepository;
    private final ProductRepository productRepository;
    private final OrderRepository orderRepository;
    private final OrderWaybills waybills;

    @Value("${nexadrop.fulfillment.warehouse-code:CNCHASHAN}")
    private String defaultWarehouseCode;

    /**
     * Al cobrar el pedido, deja anotado qué hay que comprar y a quién.
     *
     * <p>Se agrupa por proveedor porque esa es la unidad física: el proveedor manda un paquete con todo
     * lo que se le compre para el pedido, y el seguimiento nacional es de ese paquete. Es idempotente —
     * un webhook de pago duplicado no debe duplicar la lista de la compra.
     */
    @Override
    @Transactional
    public void planPurchases(Order order) {
        if (order == null || order.getId() == null || purchaseRepository.existsByOrderId(order.getId())) {
            return;
        }
        Map<UUID, List<OrderItem>> bySupplier = groupBySupplier(order.getItems());
        int creadas = 0;
        for (Map.Entry<UUID, List<OrderItem>> e : bySupplier.entrySet()) {
            // Insertar-si-falta en vez de save: otra transacción puede haber creado esta misma compra entre
            // la comprobación de arriba y aquí, y un choque con la restricción única dejaría la transacción
            // del cobro en rollback-only. Si ya existía, sus líneas son de quien la creó.
            if (purchaseRepository.insertIfAbsent(order.getId(), e.getKey(), defaultWarehouseCode,
                    Instant.now()) == 0) {
                continue;
            }
            creadas++;
            SupplierPurchaseEntity purchase = purchaseRepository.findByOrderIdAndSupplierId(order.getId(), e.getKey())
                    .orElseThrow();
            for (OrderItem item : e.getValue()) {
                itemRepository.save(SupplierPurchaseItemEntity.builder().purchaseId(purchase.getId())
                        .orderItemId(item.getId()).quantity(item.getQuantity()).build());
            }
        }
        log.info("Compras planificadas para el pedido {}: {} nueva(s) de {} proveedor(es)", order.getOrderNumber(),
                creadas, bySupplier.size());
    }

    /**
     * Reparte las líneas por proveedor conservando el orden de aparición, para que la cola de compras se
     * lea igual que el pedido.
     *
     * <p>Una línea sin proveedor resoluble se deja fuera en vez de agruparla bajo un id nulo: mezclarla
     * con otra sin proveedor fabricaría una compra a nadie, y es mejor que falte y se vea.
     */
    private Map<UUID, List<OrderItem>> groupBySupplier(List<OrderItem> items) {
        Map<UUID, List<OrderItem>> bySupplier = new LinkedHashMap<>();
        if (items == null) {
            return bySupplier;
        }
        for (OrderItem item : items) {
            UUID supplierId = supplierIdOf(item.getProductId());
            if (supplierId == null) {
                log.warn("Línea {} sin proveedor resoluble: no entra en la cola de compras", item.getId());
                continue;
            }
            bySupplier.computeIfAbsent(supplierId, k -> new ArrayList<>()).add(item);
        }
        return bySupplier;
    }

    /**
     * El proveedor del producto.
     *
     * <p>{@code getSupplier().getId()} sobre la relación perezosa NO dispara consulta: Hibernate tiene
     * el identificador en el proxy. Por eso no hace falta una proyección aparte.
     */
    private UUID supplierIdOf(UUID productId) {
        if (productId == null) {
            return null;
        }
        return productRepository.findById(productId).map(ProductEntity::getSupplier).map(s -> s.getId()).orElse(null);
    }

    /**
     * La cola para el fichero de re-empaquetado: como el tablero (estados {@code BOARD}) pero SIN las
     * compras ya volcadas a un .xls descargado. Es lo que evita repetir un YT que el OMS ya importó.
     */
    public List<SupplierPurchaseEntity> exportQueue() {
        return purchaseRepository.findByStatusInAndExportedAtIsNullOrderByCreatedAtAsc(OPEN);
    }

    /**
     * Marca como exportadas estas compras (las de las filas del fichero): al descargarlo salen de la cola de
     * exportación para no repetirse. Es por compra y no por pedido porque un pedido repartido en varios grupos
     * puede salir en el fichero solo en parte. Idempotente por si el operador descarga dos veces seguidas.
     */
    @Transactional
    public void markExported(Collection<UUID> purchaseIds) {
        if (purchaseIds == null || purchaseIds.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        for (SupplierPurchaseEntity p : purchaseRepository.findAllById(purchaseIds)) {
            if (p.getExportedAt() == null) {
                p.setExportedAt(now);
                p.setUpdatedAt(now);
                purchaseRepository.save(p);
            }
        }
    }

    /**
     * Vuelve a poner una compra en la cola de exportación (marca manual del admin). Limpia la fecha de
     * export para que entre en el próximo fichero; es la única forma de re-exportar algo ya volcado.
     */
    @Transactional
    public SupplierPurchaseEntity requestReexport(UUID purchaseId) {
        SupplierPurchaseEntity p = purchaseRepository.findById(purchaseId)
                .orElseThrow(() -> new NotFoundException(FulfillmentErrorCode.PURCHASE_NOT_FOUND)
                        .because(String.valueOf(purchaseId)));
        p.setExportedAt(null);
        p.setUpdatedAt(Instant.now());
        return purchaseRepository.save(p);
    }

    /**
     * Una compra con todo lo que hace falta para pintarla: el pedido al que pertenece y sus líneas.
     *
     * <p>Existe porque las líneas del pedido son una colección perezosa: resolverlas en el controlador
     * revienta con {@code LazyInitializationException} al no haber ya sesión de Hibernate. La lectura
     * tiene que ocurrir dentro de la transacción, y aquí es donde está.
     */
    public record PurchaseView(SupplierPurchaseEntity purchase, String orderNumber, String orderTracking,
            int parcelsInOrder, String supplierName, List<OrderItem> lines, List<Integer> quantities,
            String orderCurrency, String orderStatus, Buyer buyer) {
    }

    /**
     * De quién es la compra. {@code purchasesInQueue} es cuántas tiene en toda la cola —el panel avisa así de
     * que hay más en otra página—; nulo fuera de la cola paginada.
     */
    public record Buyer(UUID id, String name, String email, Integer purchasesInQueue) {
    }

    /**
     * El tablero de trabajo, PAGINADO en servidor. Antes devolvía la cola entera: con miles de pedidos
     * el back armaba miles de vistas y el front las pintaba todas. Ahora se pide por páginas y, si se
     * quiere, filtrando por un estado concreto (lo que eran las columnas del Kanban) o por comprador
     * (nombre, correo o número de pedido). Va ordenado por comprador, para procesar juntos sus pedidos.
     */
    @Transactional(readOnly = true)
    public Page<PurchaseView> openQueueView(SupplierPurchaseStatus statusFilter, String search, int page, int size) {
        Collection<SupplierPurchaseStatus> statuses = statusFilter != null ? EnumSet.of(statusFilter) : BOARD;
        int safeSize = size < 1 ? 25 : Math.min(size, 200);
        Pageable pageable = PageRequest.of(Math.max(page, 0), safeSize);
        Page<QueueRow> found = purchaseRepository.queueByBuyer(statuses.stream().map(Enum::name).toList(),
                search == null ? "" : search.trim(), pageable);
        Map<UUID, Integer> buyerPurchases = new LinkedHashMap<>();
        found.forEach(f -> buyerPurchases.put(f.getId(), f.getBuyerPurchases()));
        // findAllById no respeta el orden pedido: se vuelve a poner el de la cola.
        Map<UUID, SupplierPurchaseEntity> byId = purchaseRepository.findAllById(buyerPurchases.keySet()).stream()
                .collect(Collectors.toMap(SupplierPurchaseEntity::getId, Function.identity()));
        List<SupplierPurchaseEntity> ordered = buyerPurchases.keySet().stream().map(byId::get).filter(Objects::nonNull)
                .toList();
        return new PageImpl<>(toViews(ordered, buyerPurchases), pageable, found.getTotalElements());
    }

    @Transactional(readOnly = true)
    public List<PurchaseView> viewsForOrder(UUID orderId) {
        return toViews(purchaseRepository.findByOrderId(orderId));
    }

    /**
     * Genera las compras de un pedido ya pagado que no las tiene.
     *
     * <p>Los pedidos cobrados antes de esta funcionalidad se quedaron sin lista de la compra, y sin ella
     * no aparecen en la cola ni se pueden reempaquetar. Se apoya en {@link #planPurchases}, que es
     * idempotente, así que llamarlo sobre un pedido que ya las tiene no duplica nada.
     */
    @Transactional
    public List<PurchaseView> planForExistingOrder(UUID orderId) {
        Order order = orderRepository.findById(orderId).orElseThrow(
                () -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND).because(String.valueOf(orderId)));
        planPurchases(order);
        return toViews(purchaseRepository.findByOrderId(orderId));
    }

    @Transactional(readOnly = true)
    public List<PurchaseView> atRiskViews() {
        return toViews(atRiskOfDestruction());
    }

    private List<PurchaseView> toViews(List<SupplierPurchaseEntity> purchases) {
        return toViews(purchases, Map.of());
    }

    private List<PurchaseView> toViews(List<SupplierPurchaseEntity> purchases, Map<UUID, Integer> buyerPurchases) {
        List<PurchaseView> out = new ArrayList<>();
        Map<UUID, OrderBuyer> buyers = buyersOf(purchases);
        for (SupplierPurchaseEntity p : purchases) {
            Order order = orderRepository.findById(p.getOrderId()).orElse(null);
            Map<UUID, OrderItem> byId = new LinkedHashMap<>();
            if (order != null && order.getItems() != null) {
                order.getItems().forEach(i -> byId.put(i.getId(), i));
            }
            List<OrderItem> lines = new ArrayList<>();
            List<Integer> quantities = new ArrayList<>();
            String supplierName = null;
            for (SupplierPurchaseItemEntity link : itemRepository.findByPurchaseId(p.getId())) {
                OrderItem item = byId.get(link.getOrderItemId());
                if (item == null) {
                    continue;
                }
                supplierName = supplierName != null ? supplierName : item.getSupplierName();
                lines.add(item);
                quantities.add(link.getQuantity());
            }
            int parcels = purchaseRepository.findByOrderId(p.getOrderId()).size();
            out.add(new PurchaseView(p, order != null ? order.getOrderNumber() : null,
                    order != null ? String.join(", ", waybills.de(order)) : null, parcels, supplierName, lines,
                    quantities, order != null ? order.getCurrency() : null,
                    order != null && order.getStatus() != null ? order.getStatus().name() : null,
                    toBuyer(buyers.get(p.getOrderId()), buyerPurchases.get(p.getId()))));
        }
        return out;
    }

    private Map<UUID, OrderBuyer> buyersOf(List<SupplierPurchaseEntity> purchases) {
        Set<UUID> orderIds = purchases.stream().map(SupplierPurchaseEntity::getOrderId).collect(Collectors.toSet());
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        return purchaseRepository.compradoresDe(orderIds).stream()
                .collect(Collectors.toMap(OrderBuyer::getPedidoId, Function.identity()));
    }

    private static Buyer toBuyer(OrderBuyer buyer, Integer purchasesInQueue) {
        return buyer == null
                ? null
                : new Buyer(buyer.getCompradorId(), buyer.getDisplayName(), buyer.getEmailAddress(), purchasesInQueue);
    }

    @Transactional(readOnly = true)
    public List<SupplierPurchaseEntity> forOrder(UUID orderId) {
        return purchaseRepository.findByOrderId(orderId);
    }

    @Transactional(readOnly = true)
    public List<SupplierPurchaseItemEntity> itemsOf(UUID purchaseId) {
        return itemRepository.findByPurchaseId(purchaseId);
    }

    /** Comprado y pagado en 1688. El coste real es lo que convierte el margen en un dato y no una estimación. */
    @Transactional
    public SupplierPurchaseEntity markPurchased(UUID id, String purchaseRef, Long costCnyCents, Long shippingCnyCents) {
        SupplierPurchaseEntity p = require(id);
        p.setPurchaseRef(purchaseRef);
        p.setCostCnyCents(costCnyCents);
        p.setShippingCnyCents(shippingCnyCents);
        p.setPurchasedAt(Instant.now());
        p.setStatus(SupplierPurchaseStatus.PURCHASED);
        return save(p);
    }

    /**
     * El proveedor lo ha despachado: ya hay seguimiento nacional.
     *
     * <p>Este es el hito que habilita la guía internacional. El número no se normaliza a mayúsculas ni se
     * recorta más allá de los espacios: el almacén empareja por coincidencia exacta.
     */
    @Transactional
    public SupplierPurchaseEntity markShipped(UUID id, String domesticTracking, String carrier) {
        SupplierPurchaseEntity p = require(id);
        p.setDomesticTracking(domesticTracking == null ? null : domesticTracking.trim());
        p.setDomesticCarrier(carrier);
        p.setShippedAt(Instant.now());
        p.setStatus(SupplierPurchaseStatus.IN_TRANSIT);
        return save(p);
    }

    /** El almacén ha recibido el bulto. Desde aquí corren los 30 días hasta la destrucción. */
    @Transactional
    public SupplierPurchaseEntity markReceived(UUID id) {
        SupplierPurchaseEntity p = require(id);
        p.setReceivedAt(Instant.now());
        p.setStatus(SupplierPurchaseStatus.AT_WAREHOUSE);
        return save(p);
    }

    /**
     * Orden de re-empaquetado dada de alta en Yunfulfillment: el bulto ya tiene instrucciones.
     *
     * <p>Exige haber descargado antes el fichero, y no es burocracia: el número que se teclea aquí lo
     * devuelve el OMS al importar ese fichero, así que sin exportar no puede existir. Marcarlo igual
     * dejaba el pedido en un callejón sin salida —la compra salía del tablero y, al tener ya orden de
     * re-empaquetado, la validación la rechazaba para siempre—, y encima sin haber mandado al almacén
     * ninguna instrucción sobre un bulto que allí sigue contando sus 30 días.
     */
    @Transactional
    public SupplierPurchaseEntity markPacked(UUID id, String packOrderNo, String serviceType) {
        SupplierPurchaseEntity p = require(id);
        if (p.getExportedAt() == null) {
            // Con código catalogado, no con mensaje suelto: el manejador traduce por el código y un
            // texto libre acabaría sustituido por el genérico «no se pudo completar la operación».
            throw new BusinessException(ErrorCode.PURCHASE_NOT_EXPORTED);
        }
        p.setPackOrderNo(packOrderNo);
        p.setPackServiceType(serviceType);
        p.setPackSubmittedAt(Instant.now());
        p.setStatus(SupplierPurchaseStatus.PACKED);
        return save(p);
    }

    /**
     * Anota en las compras vigentes de un pedido de almacén (las de un grupo de salida del pedido) la orden que el
     * almacén acaba de aceptar POR API.
     *
     * <p>Distinto de {@link #markPacked}: no cambia el estado de la compra. La orden se registra en cuanto
     * hay seguimiento nacional y YT, mucho antes de que el bulto llegue al almacén, así que pasarla a
     * {@code PACKED} aquí borraría el «en tránsito / recibido» que el admin sigue necesitando. Lo que sí
     * hace es sacarla de la cola del .xls ({@code exportedAt}) y dejar el número de orden a la vista, que
     * es también lo que la saca del aviso de bultos en riesgo de destrucción.
     */
    @Transactional
    public void markRegisteredByApi(UUID orderId, Collection<String> domesticNumbers, String orderCode,
            String serviceType) {
        Instant now = Instant.now();
        for (SupplierPurchaseEntity p : purchasesOfGroup(orderId, domesticNumbers)) {
            p.setPackOrderNo(orderCode);
            p.setPackServiceType(serviceType);
            p.setPackSubmittedAt(now);
            if (p.getExportedAt() == null) {
                p.setExportedAt(now);
            }
            save(p);
        }
    }

    /**
     * Deshace {@link #markRegisteredByApi} cuando la orden se anula en el almacén: las compras vuelven a no
     * tener orden, para que el .xls y el aviso de destrucción las vuelvan a contar.
     */
    @Transactional
    public void clearRegistrationByApi(UUID orderId, Collection<String> domesticNumbers) {
        for (SupplierPurchaseEntity p : purchasesOfGroup(orderId, domesticNumbers)) {
            p.setPackOrderNo(null);
            p.setPackServiceType(null);
            p.setPackSubmittedAt(null);
            p.setExportedAt(null);
            save(p);
        }
    }

    /**
     * Las compras vigentes del pedido que pertenecen a un pedido de almacén, que se reconocen por su
     * seguimiento nacional. Sin seguimientos (registro anterior a los grupos) son todas: el pedido entero
     * era un solo pedido de almacén.
     */
    private List<SupplierPurchaseEntity> purchasesOfGroup(UUID orderId, Collection<String> domesticNumbers) {
        return purchaseRepository
                .findByOrderId(
                        orderId)
                .stream().filter(p -> p.getStatus() != SupplierPurchaseStatus.CANCELLED)
                .filter(p -> domesticNumbers == null || domesticNumbers.isEmpty() || (p.getDomesticTracking() != null
                        && domesticNumbers.contains(p.getDomesticTracking().trim())))
                .toList();
    }

    /** El pedido al que pertenece una compra; {@code NotFoundException} si la compra no existe. */
    @Override
    @Transactional(readOnly = true)
    public UUID orderIdOf(UUID purchaseId) {
        return require(purchaseId).getOrderId();
    }

    @Override
    @Transactional
    public void cancelPurchase(UUID purchaseId, String reason) {
        cancel(purchaseId, reason);
    }

    @Transactional
    public SupplierPurchaseEntity cancel(UUID id, String reason) {
        SupplierPurchaseEntity p = require(id);
        p.setStatus(SupplierPurchaseStatus.CANCELLED);
        p.setNotes(reason);
        return save(p);
    }

    /**
     * Deshace una cancelación: la compra vuelve a «Por comprar».
     *
     * <p>Sin esto, cancelar por error no tenía vuelta atrás. {@link #planPurchases} no regenera nada en un
     * pedido que ya tiene compras, aunque estén todas canceladas, así que el pedido se quedaba cobrado y
     * sin forma de comprarse. Vuelve a PENDING y no al estado que tenía antes de cancelarse, porque ese
     * estado no se guarda; desde ahí el admin la avanza como cualquier otra.
     *
     * <p>Se niega si el PEDIDO está cancelado o reembolsado: reabrir la compra de una venta que ya no
     * existe es invitar a pagar en 1688 una mercancía que nadie va a recibir. También limpia la marca de
     * exportación, para que el siguiente .xls y la detección del almacén la vuelvan a contar.
     */
    @Transactional
    public SupplierPurchaseEntity reopen(UUID id) {
        SupplierPurchaseEntity p = require(id);
        if (p.getStatus() != SupplierPurchaseStatus.CANCELLED) {
            throw new BusinessException(ErrorCode.PURCHASE_NOT_CANCELLED);
        }
        Optional<Order> order = orderRepository.findById(p.getOrderId());
        if (order.isPresent() && order.get().getStatus() != null && order.get().getStatus().progress() < 0) {
            throw new BusinessException(ErrorCode.PURCHASE_ORDER_CLOSED);
        }
        p.setStatus(SupplierPurchaseStatus.PENDING);
        p.setNotes(null);
        p.setExportedAt(null);
        log.info("Compra {} del pedido {} reabierta: vuelve a «Por comprar»", p.getId(), p.getOrderId());
        return save(p);
    }

    /**
     * Retira del tablero las compras de un pedido que todavía no se han comprado al proveedor.
     *
     * <p>El tablero se pinta por el estado de la COMPRA y no mira el del pedido, así que un pedido
     * cancelado dejaba sus tarjetas ahí: el admin acababa comprando en 1688 género de una venta que ya
     * no existe, y ese dinero no se recupera de nadie.
     *
     * <p><b>Solo toca {@link SupplierPurchaseStatus#PENDING}</b>, que es el único estado en el que no ha
     * salido dinero. Lo ya comprado sigue en el tablero a propósito aunque el pedido esté cancelado:
     * esa mercancía existe, va camino del almacén y allí <b>se destruye sin compensación a los 30
     * días</b> si nadie da instrucciones. Esconderla sería perder el rastro de un bulto real.
     *
     * @return cuántas compras se retiraron, para dejarlo dicho en el registro
     */
    @Override
    @Transactional
    public int cancelUnbought(UUID orderId, String reason) {
        if (orderId == null) {
            return 0;
        }
        int withdrawnOnes = 0;
        for (SupplierPurchaseEntity p : purchaseRepository.findByOrderId(orderId)) {
            if (p.getStatus() != SupplierPurchaseStatus.PENDING) {
                continue;
            }
            p.setStatus(SupplierPurchaseStatus.CANCELLED);
            p.setNotes(reason);
            save(p);
            withdrawnOnes++;
        }
        return withdrawnOnes;
    }

    /**
     * ¿Está ya comprada toda la mercancía del pedido?
     *
     * <p>Cierto cuando el pedido tiene compras y ninguna sigue pendiente de comprar. Las canceladas no
     * cuentan: un proveedor descartado no puede dejar el pedido esperando para siempre.
     *
     * <p>Es lo que permite dar el pedido por enviado al proveedor sin que nadie tenga que acordarse de
     * pulsar nada. Antes ese paso era manual, y olvidarlo dejaba al cliente viendo «pagado» con la
     * mercancía ya comprada, y al admin sin poder exportar el fichero de re-empaquetado.
     */
    /**
     * ¿Se ha comprado ya algo de este pedido en 1688?
     *
     * <p>Es el freno del desistimiento del cliente, y hace falta porque el tablero de compras avanza
     * por su cuenta: marcar «COMPRADO» NO mueve el estado del pedido, que sigue en PAGADO hasta que
     * salen TODAS sus compras. Sin esta comprobación, un pedido con el género ya pagado en 1688 seguía
     * ofreciendo «Cancelar pedido» y el reembolso salía entero de la caja del comercio.
     *
     * <p>Basta con que UNA compra haya avanzado: en un pedido de dos proveedores, que uno siga sin
     * comprar no devuelve lo que ya pagó el otro.
     */
    @Override
    @Transactional(readOnly = true)
    public boolean anyBought(UUID orderId) {
        return purchaseRepository.existsByOrderIdAndStatusIn(orderId, ALREADY_PURCHASED);
    }

    /**
     * Estados en los que el dinero ya salió hacia el proveedor.
     *
     * <p>Se deriva del propio enum en vez de enumerarlos a mano: un estado nuevo entra solo por su
     * avance y no se queda fuera del freno por despiste.
     */
    private static final Set<SupplierPurchaseStatus> ALREADY_PURCHASED = Arrays.stream(SupplierPurchaseStatus.values())
            .filter(SupplierPurchaseStatus::alreadyBought)
            .collect(Collectors.toCollection(() -> EnumSet.noneOf(SupplierPurchaseStatus.class)));

    /**
     * De los pedidos dados, cuáles tienen ya género comprado. Misma regla que {@link #anyBought(UUID)},
     * en una sola consulta, para poder marcar una lista entera sin ir pedido por pedido.
     */
    @Override
    @Transactional(readOnly = true)
    public Set<UUID> ordersAlreadyBought(Collection<UUID> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Set.of();
        }
        return purchaseRepository.findByOrderIdInAndStatusIn(orderIds, ALREADY_PURCHASED).stream()
                .map(SupplierPurchaseEntity::getOrderId).collect(Collectors.toSet());
    }

    /**
     * Etapa del tramo proveedor -> almacén que ve el comprador: la de la compra MÁS atrasada del pedido
     * (comparada por {@code progress()}), sin contar las canceladas. Vacío si el pedido no tiene compras o
     * todas están canceladas.
     */
    @Transactional(readOnly = true)
    public Optional<SourcingStage> sourcingStageOf(UUID orderId) {
        return purchaseRepository.findByOrderId(orderId).stream().map(SupplierPurchaseEntity::getStatus)
                .filter(s -> s != SupplierPurchaseStatus.CANCELLED)
                .min(Comparator.comparingInt(SupplierPurchaseStatus::progress)).map(SourcingStage::from);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> buyerStageOf(UUID orderId) {
        return sourcingStageOf(orderId).map(SourcingStage::name);
    }

    @Transactional(readOnly = true)
    public boolean allPurchased(UUID orderId) {
        return purchaseRepository.existsByOrderId(orderId)
                && !purchaseRepository.existsByOrderIdAndStatusIn(orderId, EnumSet.of(SupplierPurchaseStatus.PENDING));
    }

    /**
     * ¿Se puede ya crear la guía internacional de este pedido?
     *
     * <p>Solo cuando TODOS sus bultos van camino del almacén. Un pedido de dos proveedores donde uno ha
     * enviado y el otro ni se ha comprado no tiene mercancía completa: emitir la guía ahí significa
     * pagarla y arrancar el reloj del seguimiento del cliente sobre un paquete a medias.
     *
     * <p>Los pedidos anteriores a esta funcionalidad no tienen compras registradas. Para ellos se
     * responde que sí, porque su mercancía se gestionó fuera del sistema y bloquearlos ahora
     * congelaría envíos que ya estaban en marcha.
     */
    @Transactional(readOnly = true)
    public boolean readyForInternationalShipment(UUID orderId) {
        if (!purchaseRepository.existsByOrderId(orderId)) {
            return true;
        }
        return !purchaseRepository.existsByOrderIdAndStatusIn(orderId, NOT_ON_THE_MOVE);
    }

    /**
     * Bultos que llevan demasiado tiempo en el almacén sin orden de re-empaquetado.
     *
     * <p>Es la única pérdida irreversible de todo el flujo: a los 30 días el almacén los destruye y el
     * contrato excluye cualquier compensación.
     */
    @Transactional(readOnly = true)
    public List<SupplierPurchaseEntity> atRiskOfDestruction() {
        Instant limit = Instant.now().minus(DESTRUCTION_WARNING);
        return purchaseRepository.findByStatusInOrderByCreatedAtAsc(EnumSet.of(SupplierPurchaseStatus.AT_WAREHOUSE))
                .stream().filter(p -> p.getPackOrderNo() == null && p.getReceivedAt() != null
                        && p.getReceivedAt().isBefore(limit))
                .toList();
    }

    private SupplierPurchaseEntity save(SupplierPurchaseEntity p) {
        p.setUpdatedAt(Instant.now());
        return purchaseRepository.save(p);
    }

    /**
     * La compra, o un 404 con un motivo que se entienda.
     *
     * <p>Antes lanzaba {@code IllegalArgumentException}, que el manejador global traduce a un 400
     * «Parámetros de la petición inválidos» — y no es eso: los parámetros están bien, lo que falta es la
     * compra. Pasa en cuanto la pantalla lleva un rato abierta y la fila ya no existe.
     */
    private SupplierPurchaseEntity require(UUID id) {
        Optional<SupplierPurchaseEntity> found = purchaseRepository.findById(id);
        return found.orElseThrow(() -> new NotFoundException(FulfillmentErrorCode.PURCHASE_NOT_FOUND));
    }
}
