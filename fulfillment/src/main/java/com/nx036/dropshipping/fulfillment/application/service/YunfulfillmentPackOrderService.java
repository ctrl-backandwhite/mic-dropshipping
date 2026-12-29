package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.catalog.domain.enums.WarehouseStatus;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.fulfillment.application.port.JointShipments;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderRow;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.ReadyGroup;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.ReadyOrder;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentErrorCode;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.PackWarehouse;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.WarehouseOrderStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.WarehouseUnreachableException;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient.CreateRequest;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient.Outcome;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentClient.RemoteOrder;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunFulfillmentException;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Registro, por API, del pedido de consolidación o reempaquetado en el almacén de Yunfulfillment
 * (Dongguan). Sustituye a subir a mano el .xls de {@link PackOrderExportService}, que queda de respaldo.
 *
 * <p><b>El cron NUNCA envía.</b> Solo detecta los pedidos listos (todos sus bultos con seguimiento
 * nacional y el pedido con su YT) y los deja {@code PENDING} en el panel. Un administrador decide:
 * {@link #send} crea la orden en el almacén y {@link #cancel} la descarta (y la anula allí si ya existía).
 * Si algo lleva días pendiente se avisa por correo ({@code PackOrderAlertScheduler}): un bulto sin orden
 * registrada se destruye a los 30 días sin compensación.
 *
 * <p><b>Un pedido de almacén por grupo de salida.</b> Un pedido repartido en bultos de 2 kg tiene una guía
 * por bulto, y el almacén solo admite un servicio por orden (reempaquetar, dividir o consolidar), así que el
 * pedido se parte en grupos ({@link DispatchGroups}) y cada uno se registra por separado. Las acciones por
 * pedido (enviar, cancelar, borrar) recorren sus grupos, y el pedido solo cuenta como salido del almacén
 * cuando salieron todos.
 *
 * <p><b>Idempotencia.</b> Una fila por grupo ({@code (order_id, grupo)} único) y un {@code UPDATE} condicional
 * ({@code claim}) para pasar de PENDING/FAILED a SUBMITTING: solo quien lo gana llama al almacén, así que
 * dos clics o dos réplicas no duplican. Un corte tras enviar la petición deja {@code UNCERTAIN}: se aclara
 * solo, con una lectura de la lista de órdenes del almacén, antes de permitir nada más.
 *
 * <p><b>Fallo.</b> Nunca rompe el pedido: queda {@code FAILED} con el motivo y solo se reintenta con el
 * botón. Apagado por defecto ({@code nexadrop.yunfulfillment.enabled}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class YunfulfillmentPackOrderService {

    /** Una reserva con la llamada «en vuelo» más vieja que esto es de una réplica que murió a medias. */
    private static final Duration STALE_CLAIM = Duration.ofMinutes(10);
    /** Cada cuánto se reintenta aclarar una creación dudosa (lectura, no escritura). */
    private static final Duration RECONCILE_EVERY = Duration.ofMinutes(2);
    /** Margen hacia atrás al buscar la orden dudosa, por si los relojes no coinciden. */
    private static final Duration RECONCILE_MARGIN = Duration.ofHours(1);
    private static final int MAX_ERROR_LENGTH = 1000;
    private static final long NO_REPLY_HOURS = 6;
    public static final int REASON_MIN = 3;
    public static final int REASON_MAX = 200;

    /** Desde estos estados un admin puede enviar. */
    private static final Set<PackOrderRegistrationStatus> SENDABLE = EnumSet.of(PackOrderRegistrationStatus.PENDING,
            PackOrderRegistrationStatus.FAILED);

    private final YunFulfillmentClient client;
    private final PackOrderExportService exportService;
    private final SupplierPurchaseService purchaseService;
    private final PackOrderRegistrationRepository repository;
    private final OrderRepository orderRepository;
    private final FulfillmentSyncScheduler fulfillmentSync;
    private final WarehouseStaffNotifier staffNotice;

    @Value("${nexadrop.yunfulfillment.enabled:false}")
    private boolean enabled;

    /** {@code verify=1} manda la orden a revisión; {@code false} la deja en borrador (para certificar). */
    @Value("${nexadrop.yunfulfillment.verify:true}")
    private boolean verify;

    /** Días pendiente a partir de los cuales el panel lo marca y el correo diario lo menciona. */
    @Value("${nexadrop.yunfulfillment.pending-alert-days:3}")
    private int pendingAlertDays;

    /** Los pedidos que comparten paquete. Sin ese servicio, cada pedido viaja solo. */
    private JointShipments jointShipments = JointShipments.NONE;

    @Autowired(required = false)
    void setJointShipments(JointShipments jointShipments) {
        this.jointShipments = jointShipments;
    }

    /** El pedido a cuyo nombre está el registro: el principal del paquete, o él mismo. */
    private UUID ownerOf(UUID orderId) {
        return jointShipments.hostOf(orderId).orElse(orderId);
    }

    /** Las compras de todo lo que sale en ese paquete. */
    private List<SupplierPurchaseEntity> purchasesOf(UUID orderId) {
        return jointShipments.sharingParcelWith(orderId).stream().flatMap(id -> purchaseService.forOrder(id).stream())
                .toList();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int pendingAlertDays() {
        return pendingAlertDays;
    }

    /**
     * Una pasada del seguimiento: consulta al almacén cada orden REGISTERED que aún no ha salido. Yunfulfillment
     * no tiene webhook, así que se pregunta. Un fallo con una orden no corta las demás.
     *
     * @return cuántas órdenes se consultaron (con o sin éxito)
     */
    public int trackOrders() {
        if (!enabled) {
            return 0;
        }
        int queried = 0;
        for (PackOrderRegistrationEntity r : repository
                .findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED)) {
            if (r.getOrderCode() == null || r.getOrderCode().isBlank()) {
                continue;
            }
            try {
                trackOrder(r);
                queried++;
            } catch (RuntimeException e) {
                log.error("Yunfulfillment: error siguiendo la orden {} del pedido {}", r.getOrderCode(), r.getOrderId(),
                        e);
            }
        }
        return queried;
    }

    /**
     * Lee el estado de UNA orden y hace avanzar lo nuestro. Idempotente y solo avanza: una compra que el admin
     * ya marcó no se repite ni retrocede. Si el almacén no responde no cambia ningún estado: solo anota desde cuándo.
     *
     * <p>No es transaccional a propósito: hay una llamada de red en medio y cada paso (marcar una compra,
     * guardar la orden) ya es su propia transacción.
     */
    public void trackOrder(PackOrderRegistrationEntity reg) {
        Instant now = Instant.now();
        WarehouseOrderStatus status;
        try {
            status = client.queryOrder(reg.getOrderCode());
        } catch (WarehouseUnreachableException e) {
            reg.setCheckError(truncate(e.getMessage()));
            if (reg.getCheckFailingSince() == null) {
                reg.setCheckFailingSince(now);
            }
            reg.setUpdatedAt(now);
            repository.save(reg);
            log.warn("Yunfulfillment: el almacén no responde sobre la orden {} (desde {}): {}", reg.getOrderCode(),
                    reg.getCheckFailingSince(), e.getMessage());
            return;
        }
        WarehouseStatus previous = reg.getWarehouseStatus();
        boolean departed = status.departedAt() != null || status.status() == WarehouseStatus.ENVIADA;
        boolean repacked = status.repackedAt() != null || departed;

        markArrivals(reg.getOrderId(), status.arrivals());
        if (repacked) {
            markRepacked(reg, status);
        }

        reg.setWarehouseStatus(status.status());
        reg.setArrivedCount((int) status.arrivals().values().stream().filter(t -> t != null).count());
        reg.setExpectedCount(status.arrivals().size());
        reg.setWarehouseFeeCnyCents(status.costCnyCents());
        if (status.repackedAt() != null) {
            reg.setPackedAt(status.repackedAt());
        } else if (repacked && reg.getPackedAt() == null) {
            reg.setPackedAt(status.departedAt() != null ? status.departedAt() : now);
        }
        reg.setCheckedAt(now);
        reg.setCheckError(null);
        reg.setCheckFailingSince(null);
        reg.setUpdatedAt(now);
        notifyIncidentOrVoid(reg, status, previous);
        if (departed) {
            reg.setOutboundAt(status.departedAt() != null ? status.departedAt() : now);
        }
        repository.save(reg);
        // La guía del transportista se fuerza cuando salió el ÚLTIMO grupo: con uno solo fuera, el pedido
        // aún tiene bultos en el almacén y marcarlo en camino sería avisar de una salida que no ha ocurrido.
        if (departed && allGroupsDispatched(reg)) {
            // El principal primero: es quien pregunta al transportista, y los demás copian lo que él sabe.
            jointShipments.sharingParcelWith(reg.getOrderId()).forEach(this::forceOrderWaybill);
        }
    }

    /**
     * ¿Salieron del almacén todos los pedidos de almacén del pedido? Los cancelados no cuentan: ya no
     * van a salir. Un grupo todavía sin registro no se ve desde aquí; el cron lo detecta en minutos.
     */
    private boolean allGroupsDispatched(PackOrderRegistrationEntity actual) {
        // El grupo que se acaba de guardar se toma tal cual y no de la lectura: es el que acaba de salir.
        return repository.findByOrderIdOrderByDispatchGroupAsc(actual.getOrderId()).stream()
                .filter(r -> !Objects.equals(r.getId(), actual.getId()))
                .filter(r -> r.getStatus() != PackOrderRegistrationStatus.CANCELLED)
                .allMatch(r -> r.getOutboundAt() != null);
    }

    /** Las compras del pedido cuyo seguimiento nacional el almacén ya recibió pasan a «en el almacén». */
    private void markArrivals(UUID orderId, Map<String, Instant> arrivals) {
        for (SupplierPurchaseEntity p : purchasesOf(orderId)) {
            String domestic = p.getDomesticTracking() == null ? null : p.getDomesticTracking().trim();
            if (domestic != null && arrivals.get(domestic) != null && onTheWay(p)) {
                purchaseService.markReceived(p.getId());
            }
        }
    }

    /**
     * El almacén reempaquetó: todas las compras vigentes DEL GRUPO pasan a PACKED. Una que aún no constaba como llegada
     * pasa antes por «en el almacén» (si lo reempaquetó, llegó).
     */
    private void markRepacked(PackOrderRegistrationEntity reg, WarehouseOrderStatus status) {
        Set<String> ofGroup = domesticOf(reg);
        for (SupplierPurchaseEntity p : purchasesOf(reg.getOrderId())) {
            if (p.getStatus() == SupplierPurchaseStatus.CANCELLED || p.getStatus() == SupplierPurchaseStatus.PACKED) {
                continue;
            }
            // Solo las compras de ESTE pedido de almacén: las de otro grupo siguen su propio camino.
            if (!ofGroup.isEmpty()
                    && (p.getDomesticTracking() == null || !ofGroup.contains(p.getDomesticTracking().trim()))) {
                continue;
            }
            try {
                if (onTheWay(p)) {
                    purchaseService.markReceived(p.getId());
                }
                purchaseService.markPacked(p.getId(), reg.getOrderCode(), reg.getServiceType());
            } catch (RuntimeException e) {
                // Una compra que no se deja marcar (p. ej. sin volcado previo) no impide anotar el resto.
                log.warn("Yunfulfillment: no se pudo marcar reempaquetada la compra {}: {}", p.getId(), e.getMessage());
            }
        }
    }

    private static boolean onTheWay(SupplierPurchaseEntity p) {
        return p.getStatus() == SupplierPurchaseStatus.PURCHASED || p.getStatus() == SupplierPurchaseStatus.IN_TRANSIT;
    }

    /**
     * Avisa al personal una vez por incidencia nueva (la huella es el propio texto) y una vez por anulación.
     * No cancela nada: un descarte del almacén puede ser un error y lo decide una persona.
     */
    private void notifyIncidentOrVoid(PackOrderRegistrationEntity reg, WarehouseOrderStatus status,
            WarehouseStatus previous) {
        String incident = null;
        if (status.status() == WarehouseStatus.INCIDENCIA || !status.incidents().isEmpty()) {
            incident = status.incidents().isEmpty()
                    ? FulfillmentMessage.WAREHOUSE_INCIDENT_NO_DETAIL.of(LocaleHolder.get())
                    : String.join("; ", status.incidents());
        }
        if (incident != null && !incident.equals(reg.getExceptionInfo())) {
            String detail = incident;
            staffNotice.notifyAdmins(lang -> FulfillmentMessage.WAREHOUSE_INCIDENT_TITLE.of(lang, reg.getOrderCode()),
                    lang -> FulfillmentMessage.WAREHOUSE_INCIDENT_BODY.of(lang, orderNumberOf(reg), reg.getYtNumber(),
                            detail));
        }
        reg.setExceptionInfo(incident);
        if (status.status() == WarehouseStatus.ANULADA && previous != WarehouseStatus.ANULADA) {
            staffNotice.notifyAdmins(lang -> FulfillmentMessage.WAREHOUSE_VOIDED_TITLE.of(lang, reg.getOrderCode()),
                    lang -> FulfillmentMessage.WAREHOUSE_VOIDED_BODY.of(lang, orderNumberOf(reg), reg.getYtNumber()));
        }
    }

    private String orderNumberOf(PackOrderRegistrationEntity reg) {
        return orderRepository.findById(reg.getOrderId()).map(Order::getOrderNumber)
                .orElse(String.valueOf(reg.getOrderId()));
    }

    /** Fuerza ya la lectura de la guía del transportista de ESE pedido, sin esperar al ciclo de 60 s. */
    private void forceOrderWaybill(UUID orderId) {
        try {
            fulfillmentSync.syncOrderById(orderId, true);
        } catch (RuntimeException e) {
            log.warn("Yunfulfillment: no se pudo forzar el seguimiento de la guía del pedido {}: {}", orderId,
                    e.getMessage());
        }
    }

    /** Órdenes que llevan más de {@value #SIN_RESPUESTA_HORAS} h sin que el almacén conteste a la consulta. */
    public List<PackOrderRegistrationEntity> withoutWarehouseReply() {
        Instant limit = Instant.now().minus(Duration.ofHours(NO_REPLY_HOURS));
        return repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED).stream()
                .filter(r -> r.getCheckFailingSince() != null && r.getCheckFailingSince().isBefore(limit)).toList();
    }

    /** Órdenes con una incidencia abierta en el almacén. */
    public List<PackOrderRegistrationEntity> withWarehouseIncident() {
        return repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED).stream()
                .filter(r -> r.getExceptionInfo() != null && !r.getExceptionInfo().isBlank()).toList();
    }

    /** Resumen de una pasada, para el log y las pruebas. */
    public record RunSummary(int detected, int removed, int reconciled) {
    }

    /** Una fila de la bandeja: el registro y el número de pedido que ve el admin. */
    public record PackOrderItem(PackOrderRegistrationEntity registration, String orderNumber) {
    }

    /**
     * Una pasada del cron. Solo LEE del almacén (aclarar dudosos) y escribe en nuestra base: inserta
     * {@code PENDING} para los pedidos listos sin registro, refresca los datos de los pendientes y borra
     * los que dejaron de estar listos. No llama a ninguna operación de escritura del almacén.
     */
    public RunSummary runPending() {
        if (!enabled) {
            return new RunSummary(0, 0, 0);
        }
        Instant now = Instant.now();
        recoverStaleClaims(now);
        int reconciled = 0;
        for (PackOrderRegistrationEntity r : repository
                .findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN))) {
            if (r.getNextAttemptAt() == null || !r.getNextAttemptAt().isAfter(now)) {
                reconcile(r);
                reconciled++;
            }
        }
        List<ReadyOrder> ready = exportService.readiness().ready();
        Set<UUID> readyIds = new HashSet<>();
        for (ReadyOrder r : ready) {
            readyIds.add(r.order().getId());
        }
        Map<GroupKey, PackOrderRegistrationEntity> existing = new HashMap<>();
        if (!readyIds.isEmpty()) {
            for (PackOrderRegistrationEntity r : repository.findByOrderIdIn(readyIds)) {
                existing.put(new GroupKey(r.getOrderId(), r.getDispatchGroup()), r);
            }
        }
        Set<GroupKey> readyKeys = new HashSet<>();
        int detected = 0;
        for (ReadyOrder r : ready) {
            for (ReadyGroup g : r.groups()) {
                GroupKey key = new GroupKey(r.order().getId(), g.group());
                readyKeys.add(key);
                PackOrderRegistrationEntity reg = existing.get(key);
                try {
                    if (reg == null) {
                        detected += insertPending(r.order().getId(), g, now) ? 1 : 0;
                    } else if (reg.getStatus() == PackOrderRegistrationStatus.PENDING) {
                        refreshSnapshot(reg, g.row());
                        repository.save(reg);
                    }
                } catch (RuntimeException e) {
                    // Un fallo con un grupo no puede dejar sin detectar a los demás.
                    log.error("Yunfulfillment: error detectando el grupo {} del pedido {}", g.group(),
                            r.order().getId(), e);
                }
            }
        }
        int removed = 0;
        for (PackOrderRegistrationEntity p : repository
                .findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING))) {
            if (!readyKeys.contains(new GroupKey(p.getOrderId(), p.getDispatchGroup()))) {
                // Ya no está listo (compra cancelada, guía anulada...): enviarlo con datos viejos sería un error.
                repository.delete(p);
                removed++;
            }
        }
        if (detected + removed + reconciled > 0) {
            log.info("Yunfulfillment: {} pendiente(s) nuevo(s), {} retirado(s), {} aclarado(s)", detected, removed,
                    reconciled);
        }
        return new RunSummary(detected, removed, reconciled);
    }

    /**
     * Envía UN pedido al almacén (botón «Enviar» o «Reintentar»): crea la orden de cada uno de sus grupos
     * que esté en {@code PENDING} o {@code FAILED}. Recalcula en ese momento si el pedido sigue listo y manda
     * los números ACTUALES, no los de cuando se detectó.
     *
     * <p>Primero se comprueba todo y después se llama al almacén: si un grupo no está listo no se envía
     * ninguno, para no dejar el pedido a medias por un fallo que se veía de antemano.
     *
     * @return el registro más urgente del pedido tras el envío (el de un grupo con fallo antes que uno bueno)
     */
    public PackOrderRegistrationEntity send(UUID requestedOrderId) {
        requireEnabled();
        UUID orderId = ownerOf(requestedOrderId);
        List<PackOrderRegistrationEntity> groups = repository.findByOrderIdOrderByDispatchGroupAsc(orderId);
        PackOrderRegistrationEntity representative = representative(groups)
                .orElseThrow(() -> new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING)
                        .because("El pedido no está pendiente de enviar"));
        List<PackOrderRegistrationEntity> toSend = groups.stream().filter(r -> SENDABLE.contains(r.getStatus()))
                .toList();
        if (toSend.isEmpty()) {
            switch (representative.getStatus()) {
                case DRAFT, REGISTERED -> throw new BusinessException(ErrorCode.PACK_ORDER_ALREADY_REGISTERED)
                        .because("El pedido ya tiene la orden " + representative.getOrderCode());
                case SUBMITTING, UNCERTAIN -> throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS)
                        .because("Hay una llamada al almacén en curso o por aclarar");
                default -> throw new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING)
                        .because("El pedido está cancelado: bórralo para que se vuelva a detectar");
            }
        }
        List<SupplierPurchaseEntity> purchases = purchasesOf(orderId);
        for (PackOrderRegistrationEntity reg : toSend) {
            // Subido a mano por .xls (o con orden ya anotada): enviarlo registraría el mismo YT dos veces.
            Set<String> ofGroup = domesticOf(reg);
            for (SupplierPurchaseEntity p : purchases) {
                if (p.getStatus() != SupplierPurchaseStatus.CANCELLED && belongsToGroup(p, ofGroup)
                        && (p.getPackOrderNo() != null || p.getExportedAt() != null)) {
                    throw new BusinessException(ErrorCode.PACK_ORDER_ALREADY_REGISTERED).because(
                            "La compra " + p.getId() + " ya tiene orden de re-empaquetado o se volcó a un .xls");
                }
            }
        }
        Map<Integer, ReadyGroup> readyByGroup = new HashMap<>();
        exportService.readiness().ready().stream().filter(o -> o.order().getId().equals(orderId))
                .forEach(o -> o.groups().forEach(g -> readyByGroup.put(g.group(), g)));
        for (PackOrderRegistrationEntity reg : toSend) {
            if (!readyByGroup.containsKey(reg.getDispatchGroup())) {
                throw new BusinessException(ErrorCode.PACK_ORDER_NOT_READY).withDetail(notReadyReasons(orderId));
            }
        }
        for (PackOrderRegistrationEntity reg : toSend) {
            if (repository.claim(reg.getId(), SENDABLE, Instant.now()) != 1) {
                throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS)
                        .because("Otra llamada se ha adelantado con este pedido");
            }
            submit(repository.findById(reg.getId()).orElseThrow(), readyByGroup.get(reg.getDispatchGroup()));
        }
        return representative(repository.findByOrderIdOrderByDispatchGroupAsc(orderId)).orElseThrow();
    }

    /**
     * Cancela el registro de un pedido (botón «Cancelar»), con motivo obligatorio, grupo por grupo.
     * PENDING o FAILED se descartan solo aquí; DRAFT o REGISTERED se anulan también en el almacén y, si este
     * lo rechaza, ese grupo no cambia (y los siguientes tampoco se tocan). Un grupo ya cancelado se salta.
     */
    public PackOrderRegistrationEntity cancel(UUID requestedOrderId, String reason) {
        UUID orderId = ownerOf(requestedOrderId);
        String clean = reason == null ? "" : reason.trim();
        if (clean.length() < REASON_MIN || clean.length() > REASON_MAX) {
            throw new BusinessException(FulfillmentErrorCode.CANCEL_REASON_LENGTH, REASON_MIN, REASON_MAX);
        }
        List<PackOrderRegistrationEntity> groups = repository.findByOrderIdOrderByDispatchGroupAsc(orderId);
        if (groups.isEmpty()) {
            throw new NotFoundException(FulfillmentErrorCode.PACK_ORDER_NOT_FOUND);
        }
        // Antes de tocar nada: con una llamada en curso en cualquier grupo no se cancela ninguno.
        for (PackOrderRegistrationEntity reg : groups) {
            if (reg.getStatus() == PackOrderRegistrationStatus.SUBMITTING
                    || reg.getStatus() == PackOrderRegistrationStatus.UNCERTAIN) {
                throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS)
                        .because("Hay una llamada al almacén en curso o por aclarar");
            }
        }
        List<PackOrderRegistrationEntity> live = groups.stream()
                .filter(r -> r.getStatus() != PackOrderRegistrationStatus.CANCELLED).toList();
        if (live.isEmpty()) {
            throw new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING).because("El pedido ya está cancelado");
        }
        for (PackOrderRegistrationEntity reg : live) {
            if (reg.getStatus() == PackOrderRegistrationStatus.DRAFT
                    || reg.getStatus() == PackOrderRegistrationStatus.REGISTERED) {
                cancelInWarehouse(reg, clean);
            }
            reg.setStatus(PackOrderRegistrationStatus.CANCELLED);
            reg.setCancelReason(clean);
            reg.setNextAttemptAt(null);
            reg.setUpdatedAt(Instant.now());
            repository.save(reg);
        }
        log.info("Yunfulfillment: pedido {} cancelado ({}), {} grupo(s)", orderId, clean, live.size());
        return representative(repository.findByOrderIdOrderByDispatchGroupAsc(orderId)).orElseThrow();
    }

    private void cancelInWarehouse(PackOrderRegistrationEntity reg, String reason) {
        requireEnabled();
        Outcome outcome;
        try {
            outcome = client.cancelConsolidationOrder(reg.getOrderCode(), reason);
        } catch (YunFulfillmentException e) {
            throw new BusinessException(ErrorCode.PACK_ORDER_CANCEL_REJECTED).because(e.getMessage());
        }
        if (!outcome.success()) {
            throw new BusinessException(ErrorCode.PACK_ORDER_CANCEL_REJECTED).because(outcome.reason());
        }
        if (reg.getStatus() == PackOrderRegistrationStatus.REGISTERED) {
            jointShipments.sharingParcelWith(reg.getOrderId())
                    .forEach(id -> purchaseService.clearRegistrationByApi(id, domesticOf(reg)));
        }
    }

    /**
     * Borra los registros CANCELADOS de un pedido para que el cron vuelva a detectar sus grupos como
     * pendientes. Los grupos que no están cancelados no se tocan.
     */
    public void reset(UUID requestedOrderId) {
        UUID orderId = ownerOf(requestedOrderId);
        List<PackOrderRegistrationEntity> groups = repository.findByOrderIdOrderByDispatchGroupAsc(orderId);
        if (groups.isEmpty()) {
            throw new NotFoundException(FulfillmentErrorCode.PACK_ORDER_NOT_FOUND);
        }
        List<PackOrderRegistrationEntity> cancelled = groups.stream()
                .filter(r -> r.getStatus() == PackOrderRegistrationStatus.CANCELLED).toList();
        if (cancelled.isEmpty()) {
            throw new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING)
                    .because("Solo se puede borrar un registro cancelado");
        }
        repository.deleteAll(cancelled);
        log.info("Yunfulfillment: borrado el registro cancelado del pedido {} ({} grupo(s))", orderId,
                cancelled.size());
    }

    /** El registro más urgente del pedido (el de un grupo con fallo antes que el de uno ya enviado). */
    public Optional<PackOrderRegistrationEntity> find(UUID orderId) {
        return representative(repository.findByOrderIdOrderByDispatchGroupAsc(ownerOf(orderId)));
    }

    /** Los registros de varios pedidos de una vez, para pintar una página sin una consulta por fila. */
    public Map<UUID, PackOrderRegistrationEntity> findAll(Collection<UUID> orderIds) {
        Map<UUID, PackOrderRegistrationEntity> out = new HashMap<>();
        if (orderIds == null || orderIds.isEmpty()) {
            return out;
        }
        Map<UUID, List<PackOrderRegistrationEntity>> byOrder = new LinkedHashMap<>();
        Map<UUID, UUID> owners = new LinkedHashMap<>();
        orderIds.forEach(id -> owners.put(id, ownerOf(id)));
        for (PackOrderRegistrationEntity r : repository.findByOrderIdIn(new LinkedHashSet<>(owners.values()))) {
            byOrder.computeIfAbsent(r.getOrderId(), k -> new ArrayList<>()).add(r);
        }
        owners.forEach(
                (id, owner) -> representative(byOrder.getOrDefault(owner, List.of())).ifPresent(r -> out.put(id, r)));
        return out;
    }

    /**
     * Qué registro enseña el panel cuando un pedido tiene varios grupos: el que más atención pide.
     * Orden: dudoso, fallido, en vuelo, pendiente, borrador, registrado, cancelado; a igualdad, el grupo menor.
     */
    private static Optional<PackOrderRegistrationEntity> representative(List<PackOrderRegistrationEntity> groups) {
        return groups.stream().min(Comparator.comparingInt((PackOrderRegistrationEntity r) -> urgency(r.getStatus()))
                .thenComparingInt(PackOrderRegistrationEntity::getDispatchGroup));
    }

    private static int urgency(PackOrderRegistrationStatus status) {
        return switch (status) {
            case UNCERTAIN -> 0;
            case FAILED -> 1;
            case SUBMITTING -> 2;
            case PENDING -> 3;
            case DRAFT -> 4;
            case REGISTERED -> 5;
            case CANCELLED -> 6;
        };
    }

    /** Las guías YT de este pedido de almacén. */
    private static Set<String> waybillsOf(PackOrderRegistrationEntity reg) {
        Set<String> out = new HashSet<>();
        if (reg.getYtNumber() != null) {
            Arrays.stream(reg.getYtNumber().split(",")).map(String::trim).filter(t -> !t.isEmpty()).forEach(out::add);
        }
        return out;
    }

    private static Set<String> waybillsOfOrder(RemoteOrder order) {
        Set<String> out = new HashSet<>();
        order.trackingNumbers().forEach(t -> out.add(t == null ? "" : t.trim()));
        return out;
    }

    /** Los seguimientos nacionales de este pedido de almacén; vacío si no constan (se tomaría el pedido entero). */
    private static Set<String> domesticOf(PackOrderRegistrationEntity reg) {
        Set<String> out = new HashSet<>();
        if (reg.getDomesticNumbers() != null) {
            Arrays.stream(reg.getDomesticNumbers().split(",")).map(String::trim).filter(t -> !t.isEmpty())
                    .forEach(out::add);
        }
        return out;
    }

    private static boolean belongsToGroup(SupplierPurchaseEntity p, Set<String> ofGroup) {
        return ofGroup.isEmpty()
                || (p.getDomesticTracking() != null && ofGroup.contains(p.getDomesticTracking().trim()));
    }

    /** La clave de un pedido de almacén: el pedido de cliente y su grupo de salida. */
    private record GroupKey(UUID orderId, int group) {
    }

    /**
     * La bandeja del panel, paginada en servidor. Sin filtro (o con uno vacío) devuelve todos los estados;
     * lo más antiguo primero, porque es lo que más urge.
     */
    // Transacción de lectura: el número de cada pedido sale de mapear el pedido, y el mapeo toca sus líneas
    // (colección perezosa). Sin sesión reventaba con LazyInitializationException y la bandeja respondía 500,
    // que el panel pintaba como vacía (PRE, 6-dic-2026, con el primer pedido real esperando).
    @Transactional(readOnly = true)
    public Page<PackOrderItem> list(Collection<PackOrderRegistrationStatus> statuses, int page, int size) {
        Collection<PackOrderRegistrationStatus> filter = statuses == null || statuses.isEmpty()
                ? EnumSet.allOf(PackOrderRegistrationStatus.class)
                : statuses;
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by("createdAt").ascending());
        return repository.findByStatusIn(filter, pageable).map(r -> new PackOrderItem(r,
                orderRepository.findById(r.getOrderId()).map(Order::getOrderNumber).orElse(null)));
    }

    /** Días que lleva pendiente (desde que se detectó); null si no es PENDING. */
    public Integer daysPending(PackOrderRegistrationEntity r) {
        if (r.getStatus() != PackOrderRegistrationStatus.PENDING || r.getPendingSince() == null) {
            return null;
        }
        return (int) Duration.between(r.getPendingSince(), Instant.now()).toDays();
    }

    /** ¿Hace falta que un admin mire esto? PENDING pasado de umbral, FAILED o UNCERTAIN. */
    public boolean needsAttention(PackOrderRegistrationEntity r) {
        PackOrderRegistrationStatus st = r.getStatus();
        if (st == PackOrderRegistrationStatus.FAILED || st == PackOrderRegistrationStatus.UNCERTAIN) {
            return true;
        }
        Integer days = daysPending(r);
        return days != null && days > pendingAlertDays;
    }

    /** Los pendientes con más días que el umbral, para el correo de aviso. */
    public List<PackOrderRegistrationEntity> overduePending() {
        return repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING)).stream()
                .filter(r -> needsAttention(r)).toList();
    }

    public List<PackOrderRegistrationEntity> failed() {
        return repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.FAILED));
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new BusinessException(ErrorCode.PACK_ORDER_API_DISABLED)
                    .because("nexadrop.yunfulfillment.enabled está en false");
        }
    }

    /** Crea la fila PENDING del grupo. {@code false} si otra réplica la creó antes (índice único). */
    private boolean insertPending(UUID orderId, ReadyGroup ready, Instant now) {
        PackOrderRegistrationEntity fresh = PackOrderRegistrationEntity.builder().orderId(orderId)
                .dispatchGroup(ready.group()).status(PackOrderRegistrationStatus.PENDING).draft(!verify).attempts(0)
                .pendingSince(now).createdAt(now).updatedAt(now).build();
        refreshSnapshot(fresh, ready.row());
        try {
            repository.saveAndFlush(fresh);
            return true;
        } catch (DataIntegrityViolationException e) {
            log.debug("Yunfulfillment: el grupo {} del pedido {} ya lo detectó otra réplica", ready.group(), orderId);
            return false;
        }
    }

    private void refreshSnapshot(PackOrderRegistrationEntity reg, PackOrderRow row) {
        reg.setServiceType(row.service().name());
        reg.setYtNumber(String.join(",", row.ytNumbers()));
        reg.setDomesticNumbers(String.join(",", row.domesticNumbers()));
        reg.setDraft(!verify);
    }

    private PackOrderRegistrationEntity submit(PackOrderRegistrationEntity reg, ReadyGroup ready) {
        PackOrderRow row = ready.row();
        CreateRequest request = new CreateRequest(PackWarehouse.fromCode(row.warehouse()).name(), row.service().code(),
                row.domesticNumbers(), row.ytNumbers(), row.remarks(), verify);
        // Lo que se manda queda anotado tal cual: es lo que se compara si luego hay que aclarar un fallo.
        refreshSnapshot(reg, row);
        Outcome outcome;
        try {
            outcome = client.createConsolidationOrder(request);
        } catch (YunFulfillmentException e) {
            if (e.requestMayHaveReached()) {
                return markUncertain(reg, e.getMessage());
            }
            return markFailed(reg, e.getMessage());
        }
        if (!outcome.success()) {
            return markFailed(reg, outcome.reason());
        }
        if (outcome.orderCode() == null || outcome.orderCode().isBlank()) {
            // «Success» sin número de orden: no hay nada que guardar, y repetir duplicaría. Se aclara.
            return markUncertain(reg, FulfillmentMessage.REGISTERED_WITHOUT_CODE.of(LocaleHolder.get()));
        }
        return markRegistered(reg, outcome.orderCode());
    }

    private PackOrderRegistrationEntity markRegistered(PackOrderRegistrationEntity reg, String orderCode) {
        Instant now = Instant.now();
        reg.setOrderCode(orderCode);
        reg.setStatus(reg.isDraft() ? PackOrderRegistrationStatus.DRAFT : PackOrderRegistrationStatus.REGISTERED);
        reg.setRegisteredAt(now);
        reg.setLastError(null);
        reg.setNextAttemptAt(null);
        reg.setUpdatedAt(now);
        PackOrderRegistrationEntity saved = repository.save(reg);
        if (!saved.isDraft()) {
            // Solo lo enviado a revisión cuenta como orden dada de alta; un borrador sigue pendiente.
            jointShipments.sharingParcelWith(saved.getOrderId()).forEach(id -> purchaseService.markRegisteredByApi(id,
                    domesticOf(saved), orderCode, saved.getServiceType()));
        }
        log.info("Yunfulfillment: pedido {} registrado como {} ({}{})", saved.getOrderId(), orderCode,
                saved.getServiceType(), saved.isDraft() ? ", borrador" : "");
        return saved;
    }

    private PackOrderRegistrationEntity markFailed(PackOrderRegistrationEntity reg, String error) {
        reg.setStatus(PackOrderRegistrationStatus.FAILED);
        reg.setLastError(truncate(error));
        reg.setNextAttemptAt(null);
        reg.setUpdatedAt(Instant.now());
        log.warn("Yunfulfillment: fallo registrando el pedido {} (intento {}): {}", reg.getOrderId(), reg.getAttempts(),
                error);
        return repository.save(reg);
    }

    private PackOrderRegistrationEntity markUncertain(PackOrderRegistrationEntity reg, String error) {
        Instant now = Instant.now();
        reg.setStatus(PackOrderRegistrationStatus.UNCERTAIN);
        reg.setLastError(truncate(error));
        reg.setNextAttemptAt(now.plus(RECONCILE_EVERY));
        reg.setUpdatedAt(now);
        log.warn("Yunfulfillment: no se sabe si el almacén creó la orden del pedido {}: {}", reg.getOrderId(), error);
        return repository.save(reg);
    }

    /**
     * Averigua si una creación dudosa llegó a existir, mirando la lista de órdenes del almacén (solo
     * lectura). Si está, se adopta su {@code order_code}; si no, pasa a {@code FAILED} para que el admin
     * decida. Si la propia consulta falla se queda como estaba: no se decide nada a ciegas.
     */
    void reconcile(PackOrderRegistrationEntity reg) {
        Instant since = (reg.getClaimedAt() != null ? reg.getClaimedAt() : reg.getCreatedAt()).minus(RECONCILE_MARGIN);
        List<RemoteOrder> remote;
        try {
            remote = client.listOrdersCreatedSince(since);
        } catch (YunFulfillmentException e) {
            reg.setLastError(truncate(FulfillmentMessage.RECONCILE_FAILED.of(LocaleHolder.get(), e.getMessage())));
            reg.setNextAttemptAt(Instant.now().plus(RECONCILE_EVERY));
            reg.setUpdatedAt(Instant.now());
            repository.save(reg);
            return;
        }
        // Se compara el CONJUNTO de guías, no el texto: el almacén las devuelve en el orden que quiere y con
        // varias YT por orden, «YT1,YT2» y «YT2,YT1» son la misma orden.
        Set<String> waybills = waybillsOf(reg);
        Optional<RemoteOrder> found = remote.stream()
                .filter(o -> !o.discarded() && !waybills.isEmpty() && waybillsOfOrder(o).equals(waybills)).findFirst();
        if (found.isPresent()) {
            log.info("Yunfulfillment: la orden dudosa del pedido {} existía: {}", reg.getOrderId(),
                    found.get().orderCode());
            markRegistered(reg, found.get().orderCode());
            return;
        }
        reg.setStatus(PackOrderRegistrationStatus.FAILED);
        reg.setLastError(truncate(FulfillmentMessage.PACK_ORDER_NEVER_CREATED.of(LocaleHolder.get(),
                reg.getLastError() == null ? "-" : reg.getLastError())));
        reg.setNextAttemptAt(null);
        reg.setUpdatedAt(Instant.now());
        repository.save(reg);
    }

    /** Una reserva en vuelo demasiado vieja es de una réplica que murió: no se sabe cómo acabó. */
    private void recoverStaleClaims(Instant now) {
        for (PackOrderRegistrationEntity r : repository
                .findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.SUBMITTING))) {
            if (r.getClaimedAt() != null && r.getClaimedAt().isBefore(now.minus(STALE_CLAIM))) {
                markUncertain(r, FulfillmentMessage.WAREHOUSE_CALL_INTERRUPTED.of(LocaleHolder.get()));
            }
        }
    }

    private List<String> notReadyReasons(UUID orderId) {
        List<String> reasons = exportService.plan().issues().stream().filter(i -> orderId.equals(i.orderId()))
                .map(PackOrderExportService.PackOrderIssue::reason).toList();
        if (!reasons.isEmpty()) {
            return reasons;
        }
        List<SupplierPurchaseEntity> purchases = purchasesOf(orderId);
        return List.of(purchases.isEmpty()
                ? FulfillmentMessage.ORDER_WITHOUT_PURCHASES.of(LocaleHolder.get())
                : FulfillmentMessage.NOTHING_LEFT_TO_REGISTER.of(LocaleHolder.get()));
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= MAX_ERROR_LENGTH ? s : s.substring(0, MAX_ERROR_LENGTH);
    }
}
