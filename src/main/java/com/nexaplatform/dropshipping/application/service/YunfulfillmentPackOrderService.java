package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.PackOrderRow;
import com.nexaplatform.dropshipping.application.service.PackOrderExportService.ReadyOrder;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.domain.enums.PackWarehouse;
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
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Registra por API, en el almacén de Yunfulfillment (Dongguan), el pedido de consolidación o
 * reempaquetado de cada pedido de cliente. Sustituye a subir a mano el .xls de
 * {@link PackOrderExportService}, que queda como respaldo.
 *
 * <p><b>Por qué hay que automatizarlo.</b> Un bulto que llega al almacén sin orden registrada se destruye
 * a los 30 días sin compensación.
 *
 * <p><b>Disparador.</b> Un pedido se registra cuando TODOS sus bultos vigentes tienen seguimiento nacional
 * Y el pedido ya tiene su YT (la guía internacional, que se emite al despachar con todos los bultos de
 * camino). Es la misma definición de «listo» que usa el .xls ({@link PackOrderExportService#readiness}).
 * Lo evalúa un cron que reintenta; no hace falta un evento, porque cada paso previo (seguimiento nacional,
 * guía) ocurre en un sitio distinto y el cron converge igual.
 *
 * <p><b>Idempotencia.</b> Una fila por pedido con {@code order_id} único: el {@code INSERT} reserva el
 * pedido, y para reintentar hay que ganar un {@code UPDATE} condicional. Solo quien reserva llama al
 * almacén, así que ni dos réplicas ni el cron y el botón del admin duplican la orden. Si la llamada se
 * corta sin saber si el almacén llegó a crearla ({@code UNCERTAIN}), NO se vuelve a crear a ciegas: se
 * consulta su lista de órdenes buscando el YT y solo se recrea si no está.
 *
 * <p><b>Fallo.</b> Nunca rompe el pedido: el motivo queda en la fila ({@code last_error}) para el admin y
 * se reintenta con espera creciente hasta {@value #MAX_ATTEMPTS} intentos, tras los cuales queda en
 * {@code GAVE_UP} a la espera de que alguien lo fuerce. Mientras no esté bien registrado, el .xls sigue
 * pudiendo incluir el pedido.
 *
 * <p>Apagado por defecto ({@code nexadrop.yunfulfillment.enabled}). Sin el interruptor no hay ninguna
 * llamada al almacén, ni siquiera desde el endpoint de forzar.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class YunfulfillmentPackOrderService {

    /** Intentos automáticos antes de rendirse y pedir ayuda. */
    static final int MAX_ATTEMPTS = 8;
    private static final Duration BACKOFF_BASE = Duration.ofMinutes(5);
    private static final Duration BACKOFF_MAX = Duration.ofHours(6);
    /** Una reserva con la llamada «en vuelo» más vieja que esto es de una réplica que murió a medias. */
    private static final Duration STALE_CLAIM = Duration.ofMinutes(10);
    /** Cada cuánto se reintenta aclarar una creación dudosa. */
    private static final Duration RECONCILE_EVERY = Duration.ofMinutes(2);
    /** Margen hacia atrás al buscar la orden dudosa, por si los relojes no coinciden. */
    private static final Duration RECONCILE_MARGIN = Duration.ofHours(1);
    private static final int MAX_ERROR_LENGTH = 1000;

    /** Desde estos estados se puede (re)intentar crear la orden. */
    private static final Set<PackOrderRegistrationStatus> RETRYABLE = EnumSet.of(PackOrderRegistrationStatus.FAILED,
            PackOrderRegistrationStatus.GAVE_UP);

    private final YunFulfillmentClient client;
    private final PackOrderExportService exportService;
    private final SupplierPurchaseService purchaseService;
    private final PackOrderRegistrationRepository repository;

    @Value("${nexadrop.yunfulfillment.enabled:false}")
    private boolean enabled;

    /** {@code verify=1} manda la orden a revisión; {@code false} la deja en borrador (para certificar). */
    @Value("${nexadrop.yunfulfillment.verify:true}")
    private boolean verify;

    public boolean isEnabled() {
        return enabled;
    }

    /** Resumen de una pasada, para el log y las pruebas. */
    public record RunSummary(int registered, int failed, int reconciled, int skipped) {
    }

    /**
     * Una pasada del cron: aclara lo dudoso y registra lo que esté listo. Un pedido que falla no frena a
     * los demás.
     */
    public RunSummary runPending() {
        if (!enabled) {
            return new RunSummary(0, 0, 0, 0);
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
        int registered = 0;
        int failed = 0;
        int skipped = 0;
        for (ReadyOrder ready : exportService.readiness().ready()) {
            try {
                PackOrderRegistrationEntity result = attempt(ready, false);
                if (result == null) {
                    skipped++;
                } else if (isRegistered(result)) {
                    registered++;
                } else {
                    failed++;
                }
            } catch (RuntimeException e) {
                // Un fallo inesperado con un pedido no puede dejar sin registrar a los demás.
                failed++;
                log.error("Yunfulfillment: error inesperado registrando el pedido {}", ready.order().getId(), e);
            }
        }
        if (registered + failed + reconciled > 0) {
            log.info("Yunfulfillment: {} registrado(s), {} con fallo, {} aclarado(s), {} en espera", registered, failed,
                    reconciled, skipped);
        }
        return new RunSummary(registered, failed, reconciled, skipped);
    }

    /**
     * Fuerza el registro de UN pedido (botón del admin): salta la espera de reintento y reabre un
     * {@code GAVE_UP}. No salta las comprobaciones de «listo» ni registra dos veces lo ya registrado.
     */
    public PackOrderRegistrationEntity registerNow(UUID orderId) {
        if (!enabled) {
            throw new BusinessException(ErrorCode.PACK_ORDER_API_DISABLED.name(),
                    "nexadrop.yunfulfillment.enabled está en false");
        }
        Optional<PackOrderRegistrationEntity> existing = repository.findByOrderId(orderId);
        if (existing.isPresent()) {
            PackOrderRegistrationEntity r = existing.get();
            switch (r.getStatus()) {
                case DRAFT, REGISTERED -> throw new BusinessException(ErrorCode.PACK_ORDER_ALREADY_REGISTERED.name(),
                        "El pedido ya tiene la orden " + r.getOrderCode());
                case SUBMITTING -> throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS.name(),
                        "Hay una llamada al almacén en curso");
                case UNCERTAIN -> {
                    // Antes de crear nada se averigua si la orden dudosa existe.
                    reconcile(r);
                    PackOrderRegistrationEntity after = repository.findByOrderId(orderId).orElse(r);
                    if (after.getStatus() != PackOrderRegistrationStatus.FAILED) {
                        return after;
                    }
                }
                default -> {
                    // FAILED / GAVE_UP: se reintenta abajo.
                }
            }
        }
        ReadyOrder ready = exportService.readiness().ready().stream().filter(o -> o.order().getId().equals(orderId))
                .findFirst().orElse(null);
        if (ready == null) {
            throw new BusinessException(ErrorCode.PACK_ORDER_NOT_READY.name(),
                    "El pedido no está listo para el almacén", notReadyReasons(orderId));
        }
        PackOrderRegistrationEntity result = attempt(ready, true);
        if (result == null) {
            throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS.name(),
                    "Otra llamada se ha adelantado con este pedido");
        }
        return result;
    }

    /**
     * Borra el registro de un pedido para poder repetirlo desde cero. Es lo que hace falta cuando la
     * orden se anuló en el portal del almacén. No vale con una llamada en vuelo.
     */
    public void reset(UUID orderId) {
        PackOrderRegistrationEntity r = repository.findByOrderId(orderId)
                .orElseThrow(() -> new NotFoundException("Este pedido no tiene registro en Yunfulfillment"));
        if (r.getStatus() == PackOrderRegistrationStatus.SUBMITTING) {
            throw new BusinessException(ErrorCode.PACK_ORDER_IN_PROGRESS.name(), "Hay una llamada al almacén en curso");
        }
        repository.delete(r);
        log.warn("Yunfulfillment: borrado el registro {} del pedido {} (estaba {})", r.getOrderCode(), orderId,
                r.getStatus());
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
     * Reserva el pedido y llama al almacén. {@code null} si no toca (otro lo tiene, ya está registrado o
     * aún no hay que reintentar).
     */
    private PackOrderRegistrationEntity attempt(ReadyOrder ready, boolean ignoreBackoff) {
        UUID orderId = ready.order().getId();
        PackOrderRegistrationEntity reg = repository.findByOrderId(orderId).orElse(null);
        Instant now = Instant.now();
        if (reg == null) {
            reg = reserveNew(ready, now);
            if (reg == null) {
                return null;
            }
        } else {
            if (!RETRYABLE.contains(reg.getStatus())) {
                return null;
            }
            boolean gaveUpOnAuto = reg.getStatus() == PackOrderRegistrationStatus.GAVE_UP && !ignoreBackoff;
            boolean notYet = !ignoreBackoff && reg.getNextAttemptAt() != null && reg.getNextAttemptAt().isAfter(now);
            if (gaveUpOnAuto || notYet) {
                return null;
            }
            if (repository.claim(reg.getId(), RETRYABLE, now) != 1) {
                return null; // otra réplica (o el botón) se adelantó
            }
            reg = repository.findById(reg.getId()).orElseThrow();
        }
        return submit(reg, ready);
    }

    /** Crea la fila y la deja reservada. {@code null} si otro la creó antes (índice único). */
    private PackOrderRegistrationEntity reserveNew(ReadyOrder ready, Instant now) {
        PackOrderRow row = ready.row();
        PackOrderRegistrationEntity fresh = PackOrderRegistrationEntity.builder().orderId(ready.order().getId())
                .status(PackOrderRegistrationStatus.SUBMITTING).serviceType(row.service().name())
                .ytNumber(String.join(",", row.ytNumbers())).domesticNumbers(String.join(",", row.domesticNumbers()))
                .draft(!verify).attempts(1).claimedAt(now).createdAt(now).updatedAt(now).build();
        try {
            return repository.saveAndFlush(fresh);
        } catch (DataIntegrityViolationException e) {
            log.debug("Yunfulfillment: el pedido {} ya lo está registrando otro", ready.order().getId());
            return null;
        }
    }

    private PackOrderRegistrationEntity submit(PackOrderRegistrationEntity reg, ReadyOrder ready) {
        PackOrderRow row = ready.row();
        CreateRequest request = new CreateRequest(PackWarehouse.fromCode(row.warehouse()).name(), row.service().code(),
                row.domesticNumbers(), row.ytNumbers(), row.remarks(), verify);
        // Lo que se manda queda anotado tal cual: es lo que se compara si luego hay que aclarar un fallo.
        reg.setServiceType(row.service().name());
        reg.setYtNumber(String.join(",", row.ytNumbers()));
        reg.setDomesticNumbers(String.join(",", row.domesticNumbers()));
        reg.setDraft(!verify);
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
        Instant now = Instant.now();
        boolean giveUp = reg.getAttempts() >= MAX_ATTEMPTS;
        reg.setStatus(giveUp ? PackOrderRegistrationStatus.GAVE_UP : PackOrderRegistrationStatus.FAILED);
        reg.setLastError(truncate(error));
        reg.setNextAttemptAt(giveUp ? null : now.plus(backoff(reg.getAttempts())));
        reg.setUpdatedAt(now);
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
     * Averigua si una creación dudosa llegó a existir, mirando la lista de órdenes del almacén. Si está,
     * se adopta su {@code order_code}; si no, se devuelve a {@code FAILED} para reintentar. Si la propia
     * consulta falla se queda como estaba: no se decide nada a ciegas.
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
        reg.setLastError(truncate("La orden no llegó a crearse en el almacén; se reintenta. Último aviso: "
                + (reg.getLastError() == null ? "-" : reg.getLastError())));
        reg.setNextAttemptAt(Instant.now());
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

    private static boolean isRegistered(PackOrderRegistrationEntity r) {
        return r.getStatus() == PackOrderRegistrationStatus.REGISTERED
                || r.getStatus() == PackOrderRegistrationStatus.DRAFT;
    }

    /** 5 min, 10, 20, 40... con tope: un fallo de la API no se martillea cada minuto. */
    public static Duration backoff(int attempts) {
        long factor = 1L << Math.min(Math.max(attempts - 1, 0), 10);
        Duration d = BACKOFF_BASE.multipliedBy(factor);
        return d.compareTo(BACKOFF_MAX) > 0 ? BACKOFF_MAX : d;
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= MAX_ERROR_LENGTH ? s : s.substring(0, MAX_ERROR_LENGTH);
    }
}
