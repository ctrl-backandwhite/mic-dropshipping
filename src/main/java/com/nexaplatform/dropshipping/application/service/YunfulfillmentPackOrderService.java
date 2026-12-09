package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderRow;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.ReadyOrder;
import com.nexaplatform.dropshipping.domain.enums.EstadoDelAlmacen;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.domain.enums.PackWarehouse;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.AlmacenNoResponde;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.EstadoDeOrdenDelAlmacen;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.CreateRequest;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.Outcome;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.RemoteOrder;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentException;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
 * <p><b>Idempotencia.</b> Una fila por pedido ({@code order_id} único) y un {@code UPDATE} condicional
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
    private static final long SIN_RESPUESTA_HORAS = 6;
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
    private final SourcingStageNotifier stageNotifier;
    private final FulfillmentSyncScheduler fulfillmentSync;
    private final AvisoDelAlmacenAlPersonal staffNotice;

    @Value("${nexadrop.yunfulfillment.enabled:false}")
    private boolean enabled;

    /** {@code verify=1} manda la orden a revisión; {@code false} la deja en borrador (para certificar). */
    @Value("${nexadrop.yunfulfillment.verify:true}")
    private boolean verify;

    /** Días pendiente a partir de los cuales el panel lo marca y el correo diario lo menciona. */
    @Value("${nexadrop.yunfulfillment.pending-alert-days:3}")
    private int pendingAlertDays;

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
    public int seguirOrdenes() {
        if (!enabled) {
            return 0;
        }
        int consultadas = 0;
        for (PackOrderRegistrationEntity r : repository
                .findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED)) {
            if (r.getOrderCode() == null || r.getOrderCode().isBlank()) {
                continue;
            }
            try {
                seguirOrden(r);
                consultadas++;
            } catch (RuntimeException e) {
                log.error("Yunfulfillment: error siguiendo la orden {} del pedido {}", r.getOrderCode(), r.getOrderId(),
                        e);
            }
        }
        return consultadas;
    }

    /**
     * Lee el estado de UNA orden y hace avanzar lo nuestro. Idempotente y solo avanza: una compra que el admin
     * ya marcó no se repite ni retrocede, y un aviso al comprador sale una vez (lo garantiza
     * {@link SourcingStageNotifier}). Si el almacén no responde no cambia ningún estado: solo anota desde cuándo.
     *
     * <p>No es transaccional a propósito: hay una llamada de red en medio y cada paso (marcar una compra,
     * guardar la orden) ya es su propia transacción.
     */
    public void seguirOrden(PackOrderRegistrationEntity reg) {
        Instant now = Instant.now();
        EstadoDeOrdenDelAlmacen estado;
        try {
            estado = client.consultarOrden(reg.getOrderCode());
        } catch (AlmacenNoResponde e) {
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
        EstadoDelAlmacen anterior = reg.getWarehouseStatus();
        boolean salio = estado.salidaEl() != null || estado.estado() == EstadoDelAlmacen.ENVIADA;
        boolean reempaquetada = estado.reempaquetadoEl() != null || salio;

        boolean avanzo = marcaLlegadas(reg.getOrderId(), estado.llegadas());
        if (reempaquetada) {
            avanzo |= marcaReempaquetado(reg, estado);
        }
        if (avanzo) {
            stageNotifier.avisaSiAvanza(reg.getOrderId());
        }

        reg.setWarehouseStatus(estado.estado());
        reg.setArrivedCount((int) estado.llegadas().values().stream().filter(t -> t != null).count());
        reg.setExpectedCount(estado.llegadas().size());
        reg.setWarehouseFeeCnyCents(estado.costeCnyCents());
        if (estado.reempaquetadoEl() != null) {
            reg.setPackedAt(estado.reempaquetadoEl());
        } else if (reempaquetada && reg.getPackedAt() == null) {
            reg.setPackedAt(estado.salidaEl() != null ? estado.salidaEl() : now);
        }
        reg.setCheckedAt(now);
        reg.setCheckError(null);
        reg.setCheckFailingSince(null);
        reg.setUpdatedAt(now);
        avisaDeIncidenciaOAnulacion(reg, estado, anterior);
        if (salio) {
            reg.setOutboundAt(estado.salidaEl() != null ? estado.salidaEl() : now);
        }
        repository.save(reg);
        if (salio) {
            forzarGuiaDelPedido(reg.getOrderId());
        }
    }

    /** Las compras del pedido cuyo seguimiento nacional el almacén ya recibió pasan a «en el almacén». */
    private boolean marcaLlegadas(UUID orderId, Map<String, Instant> llegadas) {
        boolean avanzo = false;
        for (SupplierPurchaseEntity p : purchaseService.forOrder(orderId)) {
            String domestic = p.getDomesticTracking() == null ? null : p.getDomesticTracking().trim();
            if (domestic != null && llegadas.get(domestic) != null && enCamino(p)) {
                purchaseService.markReceived(p.getId());
                avanzo = true;
            }
        }
        return avanzo;
    }

    /**
     * El almacén reempaquetó: todas las compras vigentes pasan a PACKED. Una que aún no constaba como llegada
     * pasa antes por «en el almacén» (si lo reempaquetó, llegó).
     */
    private boolean marcaReempaquetado(PackOrderRegistrationEntity reg, EstadoDeOrdenDelAlmacen estado) {
        boolean avanzo = false;
        for (SupplierPurchaseEntity p : purchaseService.forOrder(reg.getOrderId())) {
            if (p.getStatus() == SupplierPurchaseStatus.CANCELLED || p.getStatus() == SupplierPurchaseStatus.PACKED) {
                continue;
            }
            try {
                if (enCamino(p)) {
                    purchaseService.markReceived(p.getId());
                }
                purchaseService.markPacked(p.getId(), reg.getOrderCode(), reg.getServiceType());
                avanzo = true;
            } catch (RuntimeException e) {
                // Una compra que no se deja marcar (p. ej. sin volcado previo) no impide anotar el resto.
                log.warn("Yunfulfillment: no se pudo marcar reempaquetada la compra {}: {}", p.getId(), e.getMessage());
            }
        }
        return avanzo;
    }

    private static boolean enCamino(SupplierPurchaseEntity p) {
        return p.getStatus() == SupplierPurchaseStatus.PURCHASED || p.getStatus() == SupplierPurchaseStatus.IN_TRANSIT;
    }

    /**
     * Avisa al personal una vez por incidencia nueva (la huella es el propio texto) y una vez por anulación.
     * No cancela nada: un descarte del almacén puede ser un error y lo decide una persona.
     */
    private void avisaDeIncidenciaOAnulacion(PackOrderRegistrationEntity reg, EstadoDeOrdenDelAlmacen estado,
            EstadoDelAlmacen anterior) {
        String incidencia = null;
        if (estado.estado() == EstadoDelAlmacen.INCIDENCIA || !estado.incidencias().isEmpty()) {
            incidencia = estado.incidencias().isEmpty()
                    ? "El almacén marcó la orden como incidencia sin detalle"
                    : String.join("; ", estado.incidencias());
        }
        if (incidencia != null && !incidencia.equals(reg.getExceptionInfo())) {
            staffNotice.avisa("Almacén: incidencia en la orden " + reg.getOrderCode(),
                    "Pedido " + numeroDePedido(reg) + " (YT " + reg.getYtNumber() + "): " + incidencia);
        }
        reg.setExceptionInfo(incidencia);
        if (estado.estado() == EstadoDelAlmacen.ANULADA && anterior != EstadoDelAlmacen.ANULADA) {
            staffNotice.avisa("Almacén: orden " + reg.getOrderCode() + " anulada",
                    "El almacén ha descartado la orden del pedido " + numeroDePedido(reg) + " (YT " + reg.getYtNumber()
                            + "). No se ha cancelado nada por nuestra parte: revísalo.");
        }
    }

    private String numeroDePedido(PackOrderRegistrationEntity reg) {
        return orderRepository.findById(reg.getOrderId()).map(Order::getOrderNumber)
                .orElse(String.valueOf(reg.getOrderId()));
    }

    /** Fuerza ya la lectura de la guía del transportista de ESE pedido, sin esperar al ciclo de 60 s. */
    private void forzarGuiaDelPedido(UUID orderId) {
        try {
            fulfillmentSync.syncOrderById(orderId, true);
        } catch (RuntimeException e) {
            log.warn("Yunfulfillment: no se pudo forzar el seguimiento de la guía del pedido {}: {}", orderId,
                    e.getMessage());
        }
    }

    /** Órdenes que llevan más de {@value #SIN_RESPUESTA_HORAS} h sin que el almacén conteste a la consulta. */
    public List<PackOrderRegistrationEntity> sinRespuestaDelAlmacen() {
        Instant limite = Instant.now().minus(Duration.ofHours(SIN_RESPUESTA_HORAS));
        return repository.findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus.REGISTERED).stream()
                .filter(r -> r.getCheckFailingSince() != null && r.getCheckFailingSince().isBefore(limite)).toList();
    }

    /** Órdenes con una incidencia abierta en el almacén. */
    public List<PackOrderRegistrationEntity> conIncidenciaEnElAlmacen() {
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
        Map<UUID, PackOrderRegistrationEntity> existing = findAll(readyIds);
        int detected = 0;
        for (ReadyOrder r : ready) {
            PackOrderRegistrationEntity reg = existing.get(r.order().getId());
            try {
                if (reg == null) {
                    detected += insertPending(r, now) ? 1 : 0;
                } else if (reg.getStatus() == PackOrderRegistrationStatus.PENDING) {
                    refreshSnapshot(reg, r.row());
                    repository.save(reg);
                }
            } catch (RuntimeException e) {
                // Un fallo con un pedido no puede dejar sin detectar a los demás.
                log.error("Yunfulfillment: error detectando el pedido {}", r.order().getId(), e);
            }
        }
        int removed = 0;
        for (PackOrderRegistrationEntity p : repository
                .findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.PENDING))) {
            if (!readyIds.contains(p.getOrderId())) {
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
     * Envía UN pedido al almacén (botón «Enviar» o «Reintentar»). Solo desde {@code PENDING} o
     * {@code FAILED}. Recalcula en ese momento si el pedido sigue listo y manda los números ACTUALES, no
     * los de cuando se detectó.
     */
    public PackOrderRegistrationEntity send(UUID orderId) {
        requireEnabled();
        PackOrderRegistrationEntity reg = repository.findByOrderId(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING.name(),
                        "El pedido no está pendiente de enviar"));
        switch (reg.getStatus()) {
            case DRAFT, REGISTERED -> throw new BusinessException(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name(),
                    "El pedido ya tiene la orden " + reg.getOrderCode());
            case SUBMITTING, UNCERTAIN -> throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS.name(),
                    "Hay una llamada al almacén en curso o por aclarar");
            case CANCELLED -> throw new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING.name(),
                    "El pedido está cancelado: bórralo para que se vuelva a detectar");
            default -> {
                // PENDING / FAILED: se envía abajo.
            }
        }
        // Subido a mano por .xls (o con orden ya anotada): enviarlo registraría el mismo YT dos veces.
        for (SupplierPurchaseEntity p : purchaseService.forOrder(orderId)) {
            if (p.getStatus() != SupplierPurchaseStatus.CANCELLED
                    && (p.getPackOrderNo() != null || p.getExportedAt() != null)) {
                throw new BusinessException(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name(),
                        "La compra " + p.getId() + " ya tiene orden de re-empaquetado o se volcó a un .xls");
            }
        }
        ReadyOrder ready = exportService.readiness().ready().stream().filter(o -> o.order().getId().equals(orderId))
                .findFirst().orElse(null);
        if (ready == null) {
            throw new BusinessException(ErrorCode.PACK_ORDER_NOT_READY.name(),
                    "El pedido no está listo para el almacén", notReadyReasons(orderId));
        }
        if (repository.claim(reg.getId(), SENDABLE, Instant.now()) != 1) {
            throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS.name(),
                    "Otra llamada se ha adelantado con este pedido");
        }
        return submit(repository.findById(reg.getId()).orElseThrow(), ready);
    }

    /**
     * Cancela el registro de un pedido (botón «Cancelar»), con motivo obligatorio. PENDING o FAILED se
     * descartan solo aquí; DRAFT o REGISTERED se anulan también en el almacén y, si este lo rechaza, no
     * cambia nada.
     */
    public PackOrderRegistrationEntity cancel(UUID orderId, String reason) {
        String clean = reason == null ? "" : reason.trim();
        if (clean.length() < REASON_MIN || clean.length() > REASON_MAX) {
            throw new BusinessException(
                    "El motivo debe tener entre " + REASON_MIN + " y " + REASON_MAX + " caracteres");
        }
        PackOrderRegistrationEntity reg = repository.findByOrderId(orderId)
                .orElseThrow(() -> new NotFoundException("Este pedido no tiene registro en Yunfulfillment"));
        switch (reg.getStatus()) {
            case SUBMITTING, UNCERTAIN -> throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS.name(),
                    "Hay una llamada al almacén en curso o por aclarar");
            case CANCELLED ->
                throw new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING.name(), "El pedido ya está cancelado");
            case DRAFT, REGISTERED -> cancelInWarehouse(reg, clean);
            default -> {
                // PENDING / FAILED: no hay nada en el almacén.
            }
        }
        Instant now = Instant.now();
        reg.setStatus(PackOrderRegistrationStatus.CANCELLED);
        reg.setCancelReason(clean);
        reg.setNextAttemptAt(null);
        reg.setUpdatedAt(now);
        log.info("Yunfulfillment: pedido {} cancelado ({})", orderId, clean);
        return repository.save(reg);
    }

    private void cancelInWarehouse(PackOrderRegistrationEntity reg, String reason) {
        requireEnabled();
        Outcome outcome;
        try {
            outcome = client.cancelConsolidationOrder(reg.getOrderCode(), reason);
        } catch (YunFulfillmentException e) {
            throw new BusinessException(ErrorCode.PACK_ORDER_CANCEL_REJECTED.name(), e.getMessage());
        }
        if (!outcome.success()) {
            throw new BusinessException(ErrorCode.PACK_ORDER_CANCEL_REJECTED.name(), outcome.reason());
        }
        if (reg.getStatus() == PackOrderRegistrationStatus.REGISTERED) {
            purchaseService.clearRegistrationByApi(reg.getOrderId());
        }
    }

    /**
     * Borra el registro de un pedido CANCELADO para que el cron lo vuelva a detectar como pendiente.
     */
    public void reset(UUID orderId) {
        PackOrderRegistrationEntity r = repository.findByOrderId(orderId)
                .orElseThrow(() -> new NotFoundException("Este pedido no tiene registro en Yunfulfillment"));
        if (r.getStatus() != PackOrderRegistrationStatus.CANCELLED) {
            throw new BusinessException(ErrorCode.PACK_ORDER_NOT_PENDING.name(),
                    "Solo se puede borrar un registro cancelado");
        }
        repository.delete(r);
        log.info("Yunfulfillment: borrado el registro cancelado del pedido {}", orderId);
    }

    public Optional<PackOrderRegistrationEntity> find(UUID orderId) {
        return repository.findByOrderId(orderId);
    }

    /** Los registros de varios pedidos de una vez, para pintar una página sin una consulta por fila. */
    public Map<UUID, PackOrderRegistrationEntity> findAll(Collection<UUID> orderIds) {
        Map<UUID, PackOrderRegistrationEntity> out = new HashMap<>();
        if (orderIds == null || orderIds.isEmpty()) {
            return out;
        }
        for (PackOrderRegistrationEntity r : repository.findByOrderIdIn(orderIds)) {
            out.put(r.getOrderId(), r);
        }
        return out;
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
            throw new BusinessException(ErrorCode.PACK_ORDER_API_DISABLED.name(),
                    "nexadrop.yunfulfillment.enabled está en false");
        }
    }

    /** Crea la fila PENDING. {@code false} si otra réplica la creó antes (índice único). */
    private boolean insertPending(ReadyOrder ready, Instant now) {
        PackOrderRegistrationEntity fresh = PackOrderRegistrationEntity.builder().orderId(ready.order().getId())
                .status(PackOrderRegistrationStatus.PENDING).draft(!verify).attempts(0).pendingSince(now).createdAt(now)
                .updatedAt(now).build();
        refreshSnapshot(fresh, ready.row());
        try {
            repository.saveAndFlush(fresh);
            return true;
        } catch (DataIntegrityViolationException e) {
            log.debug("Yunfulfillment: el pedido {} ya lo detectó otra réplica", ready.order().getId());
            return false;
        }
    }

    private void refreshSnapshot(PackOrderRegistrationEntity reg, PackOrderRow row) {
        reg.setServiceType(row.service().name());
        reg.setYtNumber(String.join(",", row.ytNumbers()));
        reg.setDomesticNumbers(String.join(",", row.domesticNumbers()));
        reg.setDraft(!verify);
    }

    private PackOrderRegistrationEntity submit(PackOrderRegistrationEntity reg, ReadyOrder ready) {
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
            return markUncertain(reg, "El almacén respondió Success sin order_code");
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
            purchaseService.markRegisteredByApi(saved.getOrderId(), orderCode, saved.getServiceType());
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
            reg.setLastError(truncate("No se pudo aclarar si existe la orden: " + e.getMessage()));
            reg.setNextAttemptAt(Instant.now().plus(RECONCILE_EVERY));
            reg.setUpdatedAt(Instant.now());
            repository.save(reg);
            return;
        }
        String yt = reg.getYtNumber();
        Optional<RemoteOrder> found = remote.stream().filter(o -> !o.discarded() && o.trackingNumbers().contains(yt))
                .findFirst();
        if (found.isPresent()) {
            log.info("Yunfulfillment: la orden dudosa del pedido {} existía: {}", reg.getOrderId(),
                    found.get().orderCode());
            markRegistered(reg, found.get().orderCode());
            return;
        }
        reg.setStatus(PackOrderRegistrationStatus.FAILED);
        reg.setLastError(truncate("La orden no llegó a crearse en el almacén; puedes reintentar. Último aviso: "
                + (reg.getLastError() == null ? "-" : reg.getLastError())));
        reg.setNextAttemptAt(null);
        reg.setUpdatedAt(Instant.now());
        repository.save(reg);
    }

    /** Una reserva en vuelo demasiado vieja es de una réplica que murió: no se sabe cómo acabó. */
    private void recoverStaleClaims(Instant now) {
        for (PackOrderRegistrationEntity r : repository
                .findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.SUBMITTING))) {
            if (r.getClaimedAt() != null && r.getClaimedAt().isBefore(now.minus(STALE_CLAIM))) {
                markUncertain(r, "La llamada al almacén quedó a medias (la réplica que la hizo no terminó)");
            }
        }
    }

    private List<String> notReadyReasons(UUID orderId) {
        List<String> reasons = exportService.plan().issues().stream().filter(i -> orderId.equals(i.orderId()))
                .map(PackOrderExportService.PackOrderIssue::reason).toList();
        if (!reasons.isEmpty()) {
            return reasons;
        }
        List<SupplierPurchaseEntity> purchases = purchaseService.forOrder(orderId);
        return List.of(purchases.isEmpty()
                ? "El pedido no tiene compras a proveedor"
                : "Sin compras pendientes de registrar (ya volcadas a un .xls o con orden de re-empaquetado)");
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= MAX_ERROR_LENGTH ? s : s.substring(0, MAX_ERROR_LENGTH);
    }
}
