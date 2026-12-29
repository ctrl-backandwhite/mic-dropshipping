package com.nx036.dropshipping.fulfillment.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ConflictException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.domain.enums.Languages;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.port.JointShipments;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentErrorCode;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.domain.enums.ShipmentPhaseLabel;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.FulfillmentResult;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingStep;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.PartialShipmentException;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressEventCipher;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderTrackingEventEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderTrackingEventRepository;
import com.nx036.dropshipping.shipping.domain.enums.ShippingErrorCode;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Orquesta el fulfillment con el proveedor activo (YunExpress) sobre el modelo de pedido: crea el envío
 * al despachar, mantiene el timeline de eventos de seguimiento y deriva el estado del envío. NO cambia el {@code OrderStatus} en el
 * sondeo (eso lo hace el scheduler vía las transiciones del use case, para mantener emails/webhooks);
 * aquí solo se persisten los eventos y se calcula el estado objetivo.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FulfillmentService {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.

    /**
     * Origen que se graba cuando NO se sabe de qué transportista vino el hito.
     *
     * <p>Antes aquí había la constante {@code "YUNEXPRESS"} y se grababa en TODOS los hitos del sondeo,
     * de cualquier transportista. Con uno solo era redundante; con dos es una mentira sobre el origen del
     * dato, y deja imposible averiguar después por qué un pedido avanzó cuando avanzó. Lo normal es que
     * el origen sea el {@code nombre()} del transportista que lleva el pedido —ver
     * {@link #milestoneOrigin(Order)}—; este valor es solo para cuando ni el pedido lo dice ni el
     * transportista está disponible, y es neutro a propósito: antes de inventarse un nombre, mejor no
     * decir ninguno.
     */
    private static final String UNKNOWN_ORIGIN = "CARRIER";

    /**
     * Origen de los hitos que llegan por el PUSH de YunExpress.
     *
     * <p>Aquí sí es constante y sí es correcto: lo escribe el manejador de su webhook, así que por
     * definición el hito viene de YunExpress. 4PX no tiene webhook —lo que lo parece, su
     * {@code ds.xms.g2g.push.track}, va en el otro sentido—, así que no hay equivalente.
     */
    private static final String ORIGIN_PUSH_YUNEXPRESS = "YUNEXPRESS";

    /**
     * Intentos de creación del envío antes de dejarlo en manos del admin. Tres intentos separados por
     * {@link #RETRY_DELAY_MINUTES} cubren media hora de indisponibilidad del transportista; más allá de
     * eso ya no es un bache pasajero y hace falta que alguien lo mire.
     */
    private static final int MAX_FULFILLMENT_ATTEMPTS = 3;
    /** Espera fija entre intentos. */
    private static final long RETRY_DELAY_MINUTES = 10L;

    private final OrderRepository orderRepository;
    private final OrderTrackingEventRepository trackingRepository;
    /**
     * A quién se le pide la guía y el seguimiento de cada pedido.
     *
     * <p>Antes aquí había un {@code FulfillmentProvider} suelto, y con varios transportistas eso
     * significaba usar siempre el primario: un pedido cobrado por uno se despachaba por otro y se seguía
     * preguntándole al equivocado por una guía que no era suya.
     */
    private final FulfillmentProviderSelector carriers;
    private final UserRepository userRepository;
    private final OrderEmailService orderEmailService;
    private final ObjectMapper objectMapper;
    /** Verificación de firma y descifrado de los pushes de YunExpress (事件管理). */
    private final YunExpressEventCipher eventCipher;
    /** Avisos por correo cuando el transportista deja de aceptar envíos. */
    private final OpsAlertService opsAlertService;
    /** Bandeja de entrada del panel, para que la incidencia no dependa de que alguien lea el correo. */
    /** Bultos del pedido: un pedido puede viajar en varias guías. */
    private final OrderShipmentRepository shipmentRepository;
    private final OrderShipmentItemRepository shipmentItemRepository;
    /** Proyección de entidades de seguimiento a las vistas de la API (MapStruct). */
    private final TrackingViewMapper trackingViewMapper;
    /** Compras al proveedor: sin mercancía comprada y en camino no se emite guía internacional. */
    private final SupplierPurchaseService supplierPurchaseService;
    /** Aviso al comprador por fase del bulto (correo + buzón + push), uno por (bulto, fase). */
    private final ShipmentPhaseNotifier phaseNotifier;
    /** Incidencias que descubre el seguimiento, para la bandeja del panel. */
    private final ShipmentIncidentService incidentService;

    /** Los pedidos que comparten paquete. Sin ese servicio, cada pedido viaja solo. */
    private JointShipments jointShipments = JointShipments.NONE;

    @Autowired(required = false)
    void setJointShipments(JointShipments jointShipments) {
        this.jointShipments = jointShipments;
    }

    /** Estado actual del pedido + estado objetivo del envío tras sondear el tracking. */
    public record TrackingProgress(OrderStatus current, OrderStatus target, List<PendingNotice> notices) {

        public TrackingProgress(OrderStatus current, OrderStatus target) {
            this(current, target, List.of());
        }
    }

    /**
     * Un aviso al comprador que el sondeo ha decidido y todavía no ha mandado: la fase nueva de un bulto, o
     * ({@code bultoEntregado}) que uno de varios paquetes ya está en casa.
     *
     * <p>Existe por el ORDEN: con el pedido aún sin salir, el «va en camino» lo manda {@code shipOrder} DESPUÉS del
     * sondeo, y un primer sondeo que ya trae la aduana contaba «está en la aduana» antes que «ha salido».
     */
    public record PendingNotice(UUID shipmentId, ShipmentPhase phase, int totalParcels, boolean ddu,
            boolean deliveredParcel) {
    }

    /** Ids de pedidos con envío activo (FORWARDED/SHIPPED) — leído en transacción para no perder la sesión. */
    @Transactional(readOnly = true)
    public List<UUID> activeOrderIds() {
        return orderRepository.findIdsByStatusIn(List.of(OrderStatus.FORWARDED, OrderStatus.SHIPPED));
    }

    /**
     * Los pedidos anteriores a la direccion con email llevan el destinatario sin correo. Se rellena EN MEMORIA con
     * el de la cuenta del comprador antes de pedir la guia; no se persiste.
     */
    private void completeRecipientEmail(Order o) {
        if (o.getShippingEmail() != null && !o.getShippingEmail().isBlank()) {
            return;
        }
        if (o.getUserId() == null) {
            return;
        }
        User account = userRepository.getById(o.getUserId());
        if (account != null && account.getEmail() != null && !account.getEmail().isBlank()) {
            o.setShippingEmail(account.getEmail());
        }
    }

    /**
     * Al despachar el pedido: crea el envío en el carrier y registra el primer evento del timeline.
     *
     * <p>Si el transportista falla, el pedido NO se queda reintentando en silencio: el motivo se guarda
     * en el propio pedido y el siguiente intento se espacia. Un fallo permanente —el bulto no cabe en el
     * canal, la declaración es inválida— se abandona al primer intento, porque reintentarlo cada minuto
     * no lo arregla y solo retrasa que alguien lo mire.
     */
    @Transactional
    public void createShipment(UUID orderId) {
        Order o = orderRepository.findById(orderId).orElse(null);
        if (o == null || o.getTrackingNumber() != null || o.getStatus() != OrderStatus.FORWARDED) {
            return; // sin pedido, ya tiene envío, o aún no despachado
        }
        // La guía se paga y arranca el reloj del seguimiento del cliente. Hasta aquí bastaba con que
        // alguien pulsara «despachar» para emitirla, y con bulk-forward se podían emitir decenas de
        // golpe: guías reales para mercancía que todavía no se había comprado en 1688. Ahora se exige
        // que TODOS los bultos del pedido vayan camino del almacén chino.
        if (!supplierPurchaseService.readyForInternationalShipment(orderId)) {
            log.debug("Fulfillment: pedido {} aún sin mercancía en camino; no se crea la guía", o.getOrderNumber());
            return;
        }
        if (!readyForAttempt(o)) {
            return; // rendido, o aún dentro de la espera del backoff
        }
        // La guía se le pide a quien cobró el porte. Si ese transportista no está —apagado, o un valor
        // que ya no existe—, NO se despacha por el otro: sería pagar un porte distinto del cobrado y
        // enviar por quien el cliente no eligió. Se deja en la bandeja para que alguien lo mire.
        FulfillmentProvider carrier = carriers.forTarget(o).orElse(null);
        if (carrier == null) {
            boolean unrecorded = o.getShippingCarrier() == null || o.getShippingCarrier().isBlank();
            // Sin transportista no se emite NADA, ni siquiera por el primario con el canal de
            // configuración: ninguno de los dos mira qué lleva el pedido.
            recordFailure(o,
                    FulfillmentFailure.inadmissibleChannel(o.getOrderNumber(), unrecorded
                            ? FulfillmentMessage.CARRIER_MISSING.of(LocaleHolder.get())
                            : FulfillmentMessage.CARRIER_UNAVAILABLE.of(LocaleHolder.get(), o.getShippingCarrier())));
            return;
        }
        // Lo que solo el transportista sabe: no puede emitir la guía mientras no tenga la mercancía
        // dada de alta en su inventario. Es «todavía no», no un fallo, así que se espera al siguiente
        // intento sin ensuciar la bandeja de incidencias. Va detrás del backoff a propósito: la API
        // admite una petición por segundo y así el ritmo lo marca la espera que ya existe.
        if (!carrier.readyToShip(o)) {
            log.debug("Fulfillment: {} aún no puede emitir la guía del pedido {}; se reintentará", carrier.name(),
                    o.getOrderNumber());
            return;
        }
        JointShipments.Turn turn = jointShipments.turnOf(o);
        if (turn.kind() == JointShipments.Kind.WAIT) {
            log.debug("Fulfillment: el pedido {} espera a otro con el que puede compartir paquete", o.getOrderNumber());
            return;
        }
        // Lo que se manda al transportista: el pedido, o el compuesto con los que viajan en su paquete. El compuesto
        // NUNCA se guarda; el pedido que se guarda se relee, porque pudo cambiar mientras se esperaba su cerrojo.
        Order sent = o;
        if (turn.kind() == JointShipments.Kind.TOGETHER) {
            sent = turn.order();
            o = orderRepository.findById(orderId).orElseThrow();
        }
        completeRecipientEmail(sent);
        // Los bultos que YA tienen guía (de un intento anterior que falló a mitad) no se vuelven a pedir:
        // esas guías están emitidas y pagadas, y pedirlas otra vez las duplicaría (13-dic-2026).
        List<OrderShipmentEntity> previousOnes = shipmentRepository.findByOrderIdOrderBySequenceNoAsc(o.getId())
                .stream().filter(s -> s.getWaybillNumber() != null || s.getTrackingNumber() != null).toList();
        java.util.Set<Integer> alreadyIssued = previousOnes.stream().map(OrderShipmentEntity::getSequenceNo)
                .collect(java.util.stream.Collectors.toSet());
        List<FulfillmentResult> results;
        try {
            results = alreadyIssued.isEmpty()
                    ? carrier.createShipments(sent)
                    : carrier.createShipments(sent, alreadyIssued);
        } catch (PartialShipmentException e) {
            // Falló a mitad: se guardan las guías que SÍ se emitieron antes de anotar el fallo. El pedido
            // no queda despachado —le falta un bulto— pero las etiquetas ya pagadas quedan a la vista de
            // quien tenga que anularlas.
            persistShipments(sent, e.alreadyCreated());
            recordFailure(o, FulfillmentFailure.of((RuntimeException) e.getCause()));
            return;
        } catch (RuntimeException e) {
            recordFailure(o, FulfillmentFailure.of(e));
            return;
        }
        if (results.isEmpty() && previousOnes.isEmpty()) {
            recordFailure(o, new FulfillmentFailure(FulfillmentFailure.Kind.TRANSIENT,
                    FulfillmentMessage.NO_SHIPMENT_RETURNED.of(LocaleHolder.get(), o.getOrderNumber())));
            return;
        }
        persistShipments(sent, results);
        // El pedido conserva los datos del PRIMER bulto por compatibilidad (listados, correos, factura);
        // el detalle paquete a paquete vive en order_shipment. Si el primero ya existía, manda ese.
        FulfillmentResult r = results.isEmpty() ? null : results.get(0);
        OrderShipmentEntity firstPrevious = previousOnes.isEmpty() ? null : previousOnes.get(0);
        boolean previousPrevails = firstPrevious != null
                && (r == null || firstPrevious.getSequenceNo() < r.sequenceNo());
        o.setCarrier(previousPrevails ? firstPrevious.getCarrier() : r.carrier());
        o.setTrackingNumber(previousPrevails ? firstPrevious.getTrackingNumber() : r.trackingNumber());
        o.setFulfillmentRef(previousPrevails ? firstPrevious.getWaybillNumber() : r.fulfillmentRef());
        // El plazo del pedido es el del bulto MÁS LENTO: en un pedido dividido cada clase viaja por una línea con su
        // plazo, y prometer el del primero sería prometer menos de lo que tarda el último.
        int etaMax = results.isEmpty() ? 20 : results.stream().mapToInt(FulfillmentResult::etaMaxDays).max().orElse(20);
        o.setTrackingStatus(OrderStatus.FORWARDED.name());
        o.setEstimatedDeliveryAt(Instant.now().plus(Duration.ofDays(etaMax)));
        o.setLastTrackedAt(Instant.now());
        // La guía existe: se borra el rastro de los intentos fallidos para no dejar un error caducado
        // a la vista del admin.
        o.setFulfillmentAttempts(0);
        o.setFulfillmentError(null);
        o.setFulfillmentFailedAt(null);
        o.setFulfillmentNextAttemptAt(null);
        orderRepository.save(o);
        registerShipment(o);
        if (turn.kind() == JointShipments.Kind.TOGETHER) {
            jointShipments.issued(o.getId());
            shareWaybill(o);
        }
        log.info("Fulfillment: envío {} creado para pedido {}", o.getTrackingNumber(), o.getOrderNumber());
    }

    /** El resto de pedidos del paquete recibe la misma guía: su comprador la ve y la sigue desde cualquiera. */
    private void shareWaybill(Order host) {
        for (UUID id : jointShipments.sharingParcelWith(host.getId())) {
            if (id.equals(host.getId())) {
                continue;
            }
            Order other = orderRepository.findById(id).orElseThrow();
            other.setCarrier(host.getCarrier());
            other.setTrackingNumber(host.getTrackingNumber());
            other.setFulfillmentRef(host.getFulfillmentRef());
            other.setTrackingStatus(host.getTrackingStatus());
            other.setEstimatedDeliveryAt(host.getEstimatedDeliveryAt());
            other.setLastTrackedAt(host.getLastTrackedAt());
            other.setFulfillmentAttempts(0);
            other.setFulfillmentError(null);
            other.setFulfillmentFailedAt(null);
            other.setFulfillmentNextAttemptAt(null);
            orderRepository.save(other);
            registerShipment(other);
            log.info("Fulfillment: el pedido {} viaja en el paquete de {}", other.getOrderNumber(),
                    host.getOrderNumber());
        }
    }

    /** El primer paso del seguimiento: la guía ya existe. */
    private void registerShipment(Order o) {
        // El origen es el almacén donde se reempaqueta, no la sede del transportista: Yunfulfillment
        // opera en Dongguan (CNCHASHAN). Decía Shenzhen desde antes de que existiera el almacén, cuando
        // el punto de salida era una suposición.
        appendEvent(o.getId(), OrderStatus.FORWARDED.name(),
                FulfillmentMessage.SHIPMENT_REGISTERED.of(buyerLanguage(o)), "Dongguan, CN", "SYSTEM",
                o.getForwardedAt() != null ? o.getForwardedAt() : Instant.now(), ShipmentPhase.EN_ALMACEN);
    }

    /**
     * Guarda qué líneas del pedido —y cuántas unidades— van dentro del bulto.
     *
     * <p>El transportista devuelve el reparto por índice de línea, que es como lo calculó el repartidor;
     * aquí se traduce al identificador real de la línea para que el seguimiento pueda pintar su foto.
     *
     * <p>Un índice fuera de rango se descarta en lugar de reventar: dejar el bulto sin detalle es un
     * seguimiento menos rico, pero perder la guía por eso sería perder el envío entero.
     */
    private void persistShipmentContents(Order o, OrderShipmentEntity shipment, FulfillmentResult r) {
        List<OrderItem> items = o.getItems();
        if (items == null || r.contents() == null) {
            return;
        }
        for (FulfillmentProvider.ParcelContent content : r.contents()) {
            if (content.lineIndex() < 0 || content.lineIndex() >= items.size()) {
                log.warn("Fulfillment: el bulto {} referencia una línea inexistente ({}) del pedido {}",
                        shipment.getSequenceNo(), content.lineIndex(), o.getOrderNumber());
                continue;
            }
            shipmentItemRepository.save(OrderShipmentItemEntity.builder().shipmentId(shipment.getId())
                    .orderItemId(items.get(content.lineIndex()).getId()).quantity(content.quantity()).build());
        }
    }

    /** Da de alta en {@code order_shipment} cada bulto creado en el transportista, con su contenido. */
    private void persistShipments(Order o, List<FulfillmentResult> results) {
        for (FulfillmentResult r : results) {
            OrderShipmentEntity shipment = shipmentRepository.save(OrderShipmentEntity.builder().orderId(o.getId())
                    .sequenceNo(r.sequenceNo()).carrier(r.carrier()).productCode(r.productCode())
                    .waybillNumber(r.fulfillmentRef()).trackingNumber(r.trackingNumber())
                    .status(OrderStatus.FORWARDED.name()).weightGrams(r.weightGrams())
                    .declaredValueCents(r.declaredValueCents()).declaration(declarationJson(r))
                    .estimatedDeliveryAt(Instant.now().plus(Duration.ofDays(r.etaMaxDays()))).createdAt(Instant.now())
                    .build());
            persistShipmentContents(o, shipment, r);
        }
        if (results.size() > 1) {
            log.info("::> [FULFILLMENT] Pedido {} despachado en {} bultos", o.getOrderNumber(), results.size());
        }
    }

    /**
     * La declaración transmitida al transportista, lista para archivarse como jsonb.
     *
     * <p>Es lo único que deja constancia de QUÉ se declaró: destinatario y líneas con su partida
     * arancelaria. Si aduana rechaza el envío, sin esto habría que ir al panel del transportista.
     *
     * <p>Un fallo al convertirla NO tumba el despacho: la guía ya existe en el transportista y perder el
     * envío por no poder archivar una copia sería mucho peor que quedarse sin la copia.
     */
    private Map<String, Object> declarationJson(FulfillmentResult r) {
        if (r.declaration() == null) {
            return null;
        }
        try {
            return objectMapper.convertValue(r.declaration(), new TypeReference<Map<String, Object>>() {
            });
        } catch (IllegalArgumentException e) {
            log.warn("Fulfillment: no se pudo archivar la declaración del bulto {}: {}", r.sequenceNo(),
                    e.getMessage());
            return null;
        }
    }

    /** Bultos del pedido, en orden; si viaja en el paquete de otro, los de ese otro. */
    @Transactional(readOnly = true)
    public List<OrderShipmentEntity> shipmentsOf(UUID orderId) {
        return shipmentRepository.findByOrderIdOrderBySequenceNoAsc(jointShipments.hostOf(orderId).orElse(orderId));
    }

    /** Deshace las uniones de pedidos que ya no pueden salir juntas. */
    public void reviewJointShipments() {
        jointShipments.sweep();
    }

    /** ¿Toca intentarlo? No si ya se dio por perdido ni si aún no ha vencido la espera del backoff. */
    private boolean readyForAttempt(Order o) {
        if (o.getFulfillmentFailedAt() != null) {
            return false;
        }
        return o.getFulfillmentNextAttemptAt() == null || !Instant.now().isBefore(o.getFulfillmentNextAttemptAt());
    }

    /**
     * Anota el fallo en el pedido y decide si habrá otro intento. La espera crece exponencialmente
     * ({@code 2^intentos} minutos, con techo) para no martillear al transportista cuando está caído, y
     * tras {@link #MAX_FULFILLMENT_ATTEMPTS} intentos se abandona: a esas alturas ya no es un problema
     * pasajero y hace falta que alguien intervenga.
     */
    private void recordFailure(Order o, FulfillmentFailure failure) {
        int attempts = o.getFulfillmentAttempts() + 1;
        o.setFulfillmentAttempts(attempts);
        o.setFulfillmentError(failure.getMessage());
        boolean giveUp = failure.isPermanent() || attempts >= MAX_FULFILLMENT_ATTEMPTS;
        if (giveUp) {
            o.setFulfillmentFailedAt(Instant.now());
            o.setFulfillmentNextAttemptAt(null);
            log.error("::> [FULFILLMENT] Envío abandonado pedido={} intentos={} motivo={} causa={}", o.getOrderNumber(),
                    attempts, failure.kind(), failure.getMessage());
            alertFulfillmentGiveUp(o, attempts, failure);
        } else {
            o.setFulfillmentNextAttemptAt(Instant.now().plus(Duration.ofMinutes(RETRY_DELAY_MINUTES)));
            log.warn("::> [FULFILLMENT] Envío falló pedido={} intento={}/{} reintento en {} min causa={}",
                    o.getOrderNumber(), attempts, MAX_FULFILLMENT_ATTEMPTS, RETRY_DELAY_MINUTES, failure.getMessage());
        }
        orderRepository.save(o);
    }

    /**
     * Avisa al responsable de que el envío se ha dado por perdido, por correo al equipo.
     *
     * <p>Antes también dejaba un aviso en el buzón con {@code sendAdminNotification(null, …)}, y un destino
     * nulo significa «a todos»: el «Envío no creado: pedido X» le llegaba a CADA usuario de la tienda.
     * El pedido ya queda en la bandeja de envíos fallidos del panel, que es donde se atiende.
     * Nunca deja que un problema al notificar tumbe el flujo — el fallo del envío ya está persistido.
     */
    private void alertFulfillmentGiveUp(Order o, int attempts, FulfillmentFailure failure) {
        try {
            opsAlertService.fulfillmentFailed(o.getOrderNumber(), o.getShippingCountry(), attempts,
                    failure.getMessage());
        } catch (RuntimeException e) {
            log.error("::> [FULFILLMENT] No se pudo avisar del envío abandonado pedido={} causa={}", o.getOrderNumber(),
                    e.getMessage());
        }
    }

    /**
     * Página de la bandeja de incidencias de envío (envío abandonado y aún sin guía), el más reciente
     * primero. Pagina EN SERVIDOR: antes traía la tabla ENTERA de pedidos y la filtraba en memoria, que a
     * volumen cargaba todos los pedidos para quedarse con un puñado.
     */
    @Transactional(readOnly = true)
    public Page<Order> failedFulfillments(int page, int size) {
        int safeSize = size < 1 ? 25 : Math.min(size, 200);
        return orderRepository.findFailedFulfillments(PageRequest.of(Math.max(page, 0), safeSize));
    }

    /**
     * Rehabilita el envío de un pedido abandonado para que el scheduler vuelva a intentarlo. Se usa desde
     * el admin después de corregir lo que lo bloqueaba (canal, peso, declaración).
     */
    @Transactional
    public void retryFulfillment(UUID orderId) {
        Order o = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        o.setFulfillmentFailedAt(null);
        o.setFulfillmentNextAttemptAt(null);
        o.setFulfillmentAttempts(0);
        orderRepository.save(o);
        log.info("::> [FULFILLMENT] Reintento manual habilitado pedido={}", o.getOrderNumber());
    }

    /**
     * Sondea el tracking en el carrier, añade los eventos nuevos al timeline, actualiza el último estado y
     * devuelve el estado actual + objetivo del envío (FORWARDED/SHIPPED/DELIVERED). No cambia
     * {@code OrderStatus} (lo hace el scheduler vía las transiciones del use case).
     */
    @Transactional
    public TrackingProgress pollEvents(UUID orderId) {
        return pollEvents(orderId, false);
    }

    /**
     * Como {@link #pollEvents(UUID)}; con {@code sinFreno} un administrador salta el freno de ritmo del
     * transportista (el botón «sincronizar» no puede contestar «sin novedad» por una consulta de hace dos
     * minutos).
     *
     * <p><b>Si el transportista no contesta nada útil no se toca nada</b>: ni el bulto, ni el pedido, ni la
     * fecha de última consulta. Antes un freno de ritmo devolvía FORWARDED, se escribía en el bulto y este
     * retrocedía.
     */
    @Transactional
    public TrackingProgress pollEvents(UUID orderId, boolean unthrottled) {
        Order o = orderRepository.findById(orderId).orElse(null);
        if (o == null) {
            return new TrackingProgress(null, null);
        }
        if (o.getTrackingNumber() == null) {
            return new TrackingProgress(o.getStatus(), o.getStatus());
        }
        Optional<UUID> host = jointShipments.hostOf(orderId);
        if (host.isPresent()) {
            return followHost(o, host.get(), unthrottled);
        }
        List<OrderShipmentEntity> shipments = shipmentRepository.findByOrderIdOrderBySequenceNoAsc(o.getId());
        List<PendingNotice> notices = new ArrayList<>();
        TrackingSnapshot snap = pollShipments(o, shipments, unthrottled, notices);
        // Pedido que aún no ha salido: sus avisos esperan al «va en camino» (los manda el programador tras
        // shipOrder). Si ya había salido, se mandan ya.
        List<PendingNotice> pendingOnes = List.of();
        if (o.getStatus() == OrderStatus.FORWARDED) {
            pendingOnes = List.copyOf(notices);
        } else {
            prevails(o, shipments, notices);
        }
        if (snap.withoutData()) {
            return new TrackingProgress(o.getStatus(), o.getStatus(), pendingOnes);
        }
        // Con bultos, los eventos ya se guardaron etiquetados por guía en pollShipments. Sin bultos
        // (pedidos anteriores al reparto) hay que guardarlos aquí.
        if (shipments.isEmpty()) {
            saveOrderEvents(o, snap);
        }
        o.setLastTrackedAt(Instant.now());
        advanceTrackingStatus(o, snap.currentStatus());
        OrderStatus current = o.getStatus();
        orderRepository.save(o);
        return new TrackingProgress(current, snap.currentStatus(), pendingOnes);
    }

    /**
     * El avance de un pedido que viaja en el paquete de otro. Al transportista le pregunta el principal, que es de quien
     * cuelga la guía; aquí se copia lo que ya se sabe. Solo si el principal se canceló —y por eso nadie lo sondea— lo
     * pregunta este, para que su paquete no se quede sin seguimiento.
     */
    private TrackingProgress followHost(Order o, UUID hostId, boolean unthrottled) {
        List<OrderShipmentEntity> shipments = shipmentRepository.findByOrderIdOrderBySequenceNoAsc(hostId);
        List<PendingNotice> notices = new ArrayList<>();
        boolean hostActive = orderRepository.findById(hostId).map(h -> h.getStatus().progress() >= 0).orElse(false);
        if (!hostActive) {
            pollShipments(o, shipments, unthrottled, notices);
        }
        OrderStatus aggregated = shipments.stream().map(s -> parseTrackingStatus(s.getStatus()))
                .map(s -> s == null ? OrderStatus.FORWARDED : s).min(Comparator.comparingInt(OrderStatus::progress))
                .orElse(OrderStatus.FORWARDED);
        Set<String> known = new HashSet<>();
        trackingRepository.findByOrderIdOrderByOccurredAtAsc(o.getId())
                .forEach(e -> known.add(e.getStatus() + "|" + e.getDescription()));
        for (OrderShipmentEntity shipment : shipments) {
            for (OrderTrackingEventEntity e : trackingRepository
                    .findByShipmentIdOrderByOccurredAtAsc(shipment.getId())) {
                if (known.add(e.getStatus() + "|" + e.getDescription())) {
                    trackingRepository.save(OrderTrackingEventEntity.builder().orderId(o.getId())
                            .shipmentId(shipment.getId()).status(e.getStatus()).description(e.getDescription())
                            .location(e.getLocation()).source(e.getSource()).phase(e.getPhase())
                            .occurredAt(e.getOccurredAt()).createdAt(Instant.now()).build());
                }
            }
            o.setLastTrackedAt(
                    shipment.getLastTrackedAt() != null ? shipment.getLastTrackedAt() : o.getLastTrackedAt());
        }
        advanceTrackingStatus(o, aggregated);
        OrderStatus current = o.getStatus();
        orderRepository.save(o);
        if (current != OrderStatus.FORWARDED) {
            prevails(o, shipments, notices);
            return new TrackingProgress(current, aggregated);
        }
        return new TrackingProgress(current, aggregated, List.copyOf(notices));
    }

    /**
     * Manda los avisos que un sondeo dejó pendientes (ver {@link AvisoPendiente}). Lo llama el programador
     * después de {@code shipOrder}; la reserva de cada aviso en la base impide que salga dos veces.
     */
    @Transactional
    public void notifyPending(UUID orderId, List<PendingNotice> notices) {
        if (notices == null || notices.isEmpty()) {
            return;
        }
        orderRepository.findById(orderId).ifPresent(o -> prevails(o, shipmentsOf(o.getId()), notices));
    }

    private void prevails(Order o, List<OrderShipmentEntity> shipments, List<PendingNotice> notices) {
        for (PendingNotice notice : notices) {
            OrderShipmentEntity shipment = shipments.stream().filter(s -> notice.shipmentId().equals(s.getId()))
                    .findFirst().orElse(null);
            if (shipment == null) {
                continue;
            }
            if (notice.deliveredParcel()) {
                phaseNotifier.notifyParcelDelivered(o, shipment, notice.totalParcels());
            } else {
                phaseNotifier.notifyBuyer(o, shipment, notice.phase(), notice.totalParcels(), notice.ddu());
            }
        }
    }

    /** Guarda los pasos nuevos de un pedido sin bultos. Ya no avisa por cada uno: avisa la fase del bulto. */
    private void saveOrderEvents(Order o, TrackingSnapshot snap) {
        Set<String> seen = new HashSet<>();
        for (OrderTrackingEventEntity e : trackingRepository.findByOrderIdOrderByOccurredAtAsc(o.getId())) {
            seen.add(e.getStatus() + "|" + e.getDescription());
        }
        for (TrackingStep step : snap.steps()) {
            if (seen.add(step.status().name() + "|" + step.description())) {
                appendEvent(o.getId(), step.status().name(), step.description(), step.location(), milestoneOrigin(o),
                        step.occurredAt(), step.phase());
            }
        }
    }

    /**
     * Sondea la trazabilidad de cada bulto y devuelve el estado AGREGADO del pedido.
     *
     * <p>El pedido solo está entregado cuando lo están todos sus bultos: si uno sigue en tránsito, el
     * cliente aún espera algo. Los eventos de cada guía se etiquetan con su bulto para poder enseñarlos
     * por separado.
     */
    private TrackingSnapshot pollShipments(Order o, List<OrderShipmentEntity> shipments, boolean unthrottled,
            List<PendingNotice> notices) {
        // Al transportista del pedido, no al primario: preguntarle a YunExpress por una guía de otro no da
        // error, devuelve «no sé nada» —y el cliente se queda mirando un seguimiento que nunca avanza—.
        FulfillmentProvider carrier = carriers.forTarget(o).orElse(null);
        if (carrier == null) {
            // Sin transportista no se inventa nada: un hito falso en el timeline es peor que ninguno.
            log.warn("Seguimiento: el pedido {} se cobró por {}, que no está disponible; no se sondea",
                    o.getOrderNumber(), o.getShippingCarrier());
            return TrackingSnapshot.withoutReply();
        }
        if (shipments.isEmpty()) {
            // Pedido anterior al reparto en guías: se sondea con el número del pedido, como siempre.
            return query(carrier, o.getTrackingNumber(), o, unthrottled);
        }
        List<TrackingStep> all = new ArrayList<>();
        OrderStatus aggregated = OrderStatus.DELIVERED;
        boolean withData = false;
        boolean ddu = carrier.taxModeFor(o.getShippingCountry()) == TaxMode.DDU;
        List<OrderShipmentEntity> justDelivered = new ArrayList<>();
        for (OrderShipmentEntity shipment : shipments) {
            String reference = shipment.getWaybillNumber() != null
                    ? shipment.getWaybillNumber()
                    : shipment.getTrackingNumber();
            if (reference == null) {
                continue;
            }
            completeTrackingNumber(o, shipment, carrier, shipments.size(), unthrottled);
            TrackingSnapshot own = query(carrier, reference, o, unthrottled);
            OrderStatus previous = parseTrackingStatus(shipment.getStatus());
            OrderStatus effective = previous != null ? previous : OrderStatus.FORWARDED;
            if (!own.withoutData()) {
                withData = true;
                effective = appliesToParcel(o, shipment, own, previous, shipments.size(), ddu, notices);
                all.addAll(own.steps());
                if (effective == OrderStatus.DELIVERED && previous != OrderStatus.DELIVERED) {
                    justDelivered.add(shipment);
                }
            }
            // El pedido va tan atrasado como su bulto más atrasado. Se compara por progress() y no por
            // ordinal(): CANCELLED y REFUNDED están declarados DETRÁS de DELIVERED, así que por posición
            // un bulto devuelto contaba como el más avanzado y dejaba el pedido entero como entregado.
            if (effective.progress() < aggregated.progress()) {
                aggregated = effective;
            }
        }
        // «Paquete 2 de 3 entregado» solo mientras quede alguno en camino: con el último sale el «entregado» del
        // pedido, y este aviso diría que el resto aún viaja.
        if (shipments.size() > 1 && aggregated != OrderStatus.DELIVERED) {
            for (OrderShipmentEntity shipment : justDelivered) {
                notices.add(new PendingNotice(shipment.getId(), ShipmentPhase.ENTREGADO, shipments.size(), ddu, true));
            }
        }
        return withData ? new TrackingSnapshot(aggregated, all) : TrackingSnapshot.withoutReply();
    }

    private TrackingSnapshot query(FulfillmentProvider carrier, String reference, Order o, boolean unthrottled) {
        return unthrottled
                ? carrier.trackUnthrottled(reference, o.getForwardedAt(), o.getShippingCountry())
                : carrier.track(reference, o.getForwardedAt(), o.getShippingCountry());
    }

    /**
     * Aplica al bulto lo que dice el transportista y devuelve su estado resultante. <b>Solo avanza</b>: el
     * estado y la fase del bulto no retroceden por un sondeo con datos rezagados. Guarda los hitos con su
     * fase, abre las incidencias nuevas y avisa al comprador de la fase a la que acaba de llegar.
     *
     * <p>Un bulto anterior a las fases (sin fase pero con hitos guardados) adopta la suya SIN avisar: de
     * esos ya salió, hito a hito, el correo antiguo, y avisar ahora sería repetirse al desplegar.
     */
    private OrderStatus appliesToParcel(Order o, OrderShipmentEntity shipment, TrackingSnapshot own,
            OrderStatus previous, int totalParcels, boolean ddu, List<PendingNotice> notices) {
        OrderStatus newOne = advanceStatus(previous, own.currentStatus());
        ShipmentPhase previousPhase = ShipmentPhase.fromName(shipment.getPhase());
        ShipmentPhase newPhase = ShipmentPhase.advances(previousPhase, own.phase());
        List<OrderTrackingEventEntity> existingOnes = trackingRepository
                .findByShipmentIdOrderByOccurredAtAsc(shipment.getId());
        boolean beforePhases = previousPhase == null && existingOnes.stream().anyMatch(e -> e.getPhase() == null);
        shipment.setStatus(newOne.name());
        shipment.setPhase(newPhase != null ? newPhase.name() : null);
        shipment.setLastTrackedAt(Instant.now());
        shipment.setUpdatedAt(Instant.now());
        shipmentRepository.save(shipment);
        appendShipmentEvents(o, shipment, own, existingOnes);
        if (!own.incidents().isEmpty()) {
            incidentService.register(o.getOrderNumber(), shipment, milestoneOrigin(o), own.incidents());
        }
        if (newPhase != null && newPhase != previousPhase && !beforePhases) {
            notices.add(new PendingNotice(shipment.getId(), newPhase, totalParcels, ddu, false));
        }
        return newOne;
    }

    /** El estado solo avanza (por {@code progress()}); los que están fuera de la escala sí se aplican siempre. */
    private static OrderStatus advanceStatus(OrderStatus actual, OrderStatus candidate) {
        if (actual == null || candidate.progress() < 0 || candidate.progress() > actual.progress()) {
            return candidate;
        }
        return actual;
    }

    /**
     * Completa el número de seguimiento del bulto cuando el transportista lo asigna después de crear la guía
     * (4PX toma el de última milla de forma asíncrona y al principio solo hay el suyo). Solo mientras el bulto
     * sigue en el almacén de origen, que es cuando falta.
     */
    private void completeTrackingNumber(Order o, OrderShipmentEntity shipment, FulfillmentProvider carrier,
            int totalParcels, boolean unthrottled) {
        ShipmentPhase phase = ShipmentPhase.fromName(shipment.getPhase());
        if (!unthrottled && phase != null && phase != ShipmentPhase.EN_ALMACEN) {
            return;
        }
        carrier.definitiveTrackingNumber(parcelRefNo(o, shipment), unthrottled)
                .filter(n -> !n.equals(shipment.getTrackingNumber())).ifPresent(number -> {
                    String oldOne = shipment.getTrackingNumber();
                    shipment.setTrackingNumber(number);
                    shipmentRepository.save(shipment);
                    if (Objects.equals(o.getTrackingNumber(), oldOne)) {
                        o.setTrackingNumber(number);
                    }
                    log.info("Seguimiento: el bulto {} del pedido {} ya tiene su número definitivo", totalParcels,
                            o.getOrderNumber());
                });
    }

    /**
     * De quién es el hito que se está guardando: el {@code nombre()} del transportista que lleva el
     * pedido.
     *
     * <p>Se pregunta al selector y no al pedido porque el selector es quien sabe si ese transportista
     * sigue disponible. Si no lo está, se usa lo que el propio pedido dice —que es un dato, aunque sea
     * de un transportista apagado— y solo si tampoco hay nada se cae a un valor neutro.
     */
    private String milestoneOrigin(Order o) {
        return carriers.forTarget(o).map(FulfillmentProvider::name).filter(n -> !n.isBlank())
                .orElseGet(() -> o.getShippingCarrier() != null && !o.getShippingCarrier().isBlank()
                        ? o.getShippingCarrier().trim().toUpperCase(Locale.ROOT)
                        : UNKNOWN_ORIGIN);
    }

    /** Guarda los eventos NUEVOS de un bulto, etiquetados con su guía y con la fase que declara cada hito. */
    private void appendShipmentEvents(Order o, OrderShipmentEntity shipment, TrackingSnapshot snap,
            List<OrderTrackingEventEntity> own) {
        Set<String> seen = new HashSet<>();
        for (OrderTrackingEventEntity e : own) {
            seen.add(e.getStatus() + "|" + e.getDescription());
        }
        for (TrackingStep step : snap.steps()) {
            if (seen.add(step.status().name() + "|" + step.description())) {
                trackingRepository
                        .save(OrderTrackingEventEntity.builder().orderId(o.getId()).shipmentId(shipment.getId())
                                .status(step.status().name()).description(step.description()).location(step.location())
                                .source(milestoneOrigin(o)).phase(step.phase() != null ? step.phase().name() : null)
                                .occurredAt(step.occurredAt() != null ? step.occurredAt() : Instant.now())
                                .createdAt(Instant.now()).build());
            }
        }
    }

    /** Timeline de eventos de un pedido (orden cronológico). */
    @Transactional(readOnly = true)
    public List<OrderTrackingEventEntity> timeline(UUID orderId) {
        return trackingRepository.findByOrderIdOrderByOccurredAtAsc(orderId);
    }

    /** Vista de seguimiento (resumen del envío + timeline). Solo lee columnas simples, nunca items. */
    public record TrackingEventView(String status, String description, String location, String source,
            Instant occurredAt, String phase) {
    }

    /**
     * Un bulto del pedido con su propia trazabilidad: "Paquete i de N", su guía y sus eventos.
     *
     * <p>Los bultos de un mismo pedido avanzan a ritmos distintos —uno puede estar en aduana y otro ya
     * en reparto—, así que el seguimiento se enseña por paquete y no todo mezclado en una sola lista.
     *
     * <p>{@code phase} y {@code trackingUrl} son de todos; {@code lastTrackedAt}, {@code labelUrl} y
     * {@code openIncidents} solo van en la vista del admin (nulos para el comprador). Todos son opcionales
     * para quien consume.
     */
    public record ShipmentTrackingView(int sequenceNo, String carrier, String trackingNumber, String status,
            int weightGrams, Instant estimatedDeliveryAt, List<TrackingEventView> events, List<ParcelItemView> items,
            String phase, String trackingUrl, Instant lastTrackedAt, String labelUrl, Integer openIncidents) {
    }

    /**
     * Un artículo dentro de un bulto: lo justo para reconocerlo de un vistazo.
     *
     * <p>Sin esto el seguimiento decía «Paquete 1/2» y nada más, y quien recibía uno no sabía a qué le
     * estaba siguiendo la pista.
     */
    public record ParcelItemView(String title, String imageUrl, String variantName, int quantity) {
    }

    /**
     * Lo que se le declaró al transportista para UN bulto, con la guía a la que corresponde.
     *
     * <p>Solo se devuelve en la vista del admin: lleva partidas arancelarias, valores declarados y la
     * referencia del proveedor, que no son datos del comprador.
     */
    public record ShipmentDeclarationView(int sequenceNo, String trackingNumber, String waybillNumber,
            FulfillmentProvider.ShipmentDeclaration declaration) {
    }

    /**
     * Seguimiento del pedido. {@code events} mantiene la lista completa —lo que ya consumía la interfaz—
     * y {@code shipments} añade el desglose por bulto para los pedidos repartidos en varias guías.
     *
     * <p>{@code declarations} es lo que se transmitió al transportista por cada bulto y va SIEMPRE vacío
     * fuera del panel de administración.
     *
     * <p>{@code phase} es la del bulto MENOS avanzado ({@link ShipmentPhase#fromOrder}); {@code trackingUrl}
     * el enlace público del transportista; {@code taxesOnDelivery} que el envío va DDU y el impuesto se paga
     * al recibir.
     */
    public record TrackingView(String status, String carrier, String trackingNumber, Instant estimatedDeliveryAt,
            Instant lastTrackedAt, List<TrackingEventView> events, List<ShipmentTrackingView> shipments,
            List<ShipmentDeclarationView> declarations, String phase, String trackingUrl, boolean taxesOnDelivery) {
    }

    /** Vista de tracking del pedido del usuario (valida propiedad). */
    @Transactional(readOnly = true)
    public TrackingView myTrackingView(UUID userId, UUID orderId) {
        Order o = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        if (o.getUserId() == null || !o.getUserId().equals(userId)) {
            throw new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return view(o, false);
    }

    /** Vista de tracking para el admin: la única que incluye la declaración enviada al transportista. */
    @Transactional(readOnly = true)
    public TrackingView adminTrackingView(UUID orderId) {
        Order o = orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        return view(o, true);
    }

    private TrackingView view(Order o, boolean forAdmin) {
        List<OrderTrackingEventEntity> all = trackingRepository.findByOrderIdOrderByOccurredAtAsc(o.getId());
        // Los bultos se leen una sola vez y se reparten entre el desglose y las declaraciones: son la
        // misma pantalla, y pedirlos dos veces sería una consulta de más por cada visita a la ficha.
        List<OrderShipmentEntity> shipments = shipmentsOf(o.getId());
        FulfillmentProvider carrier = carriers.forTarget(o).orElse(null);
        ShipmentPhase phase = ShipmentPhase
                .fromOrder(shipments.stream().map(sh -> ShipmentPhase.fromName(sh.getPhase())).toList());
        // Con dos paquetes, que uno haya llegado no es «entregado» para el pedido: ese paso se ve en su paquete.
        List<TrackingEventView> events = steps(all, forAdmin).stream().filter(e -> forAdmin || phase == null
                || phase == ShipmentPhase.ENTREGADO || !ShipmentPhase.ENTREGADO.name().equals(e.phase())).toList();
        boolean ddu = carrier != null && carrier.taxModeFor(o.getShippingCountry()) == TaxMode.DDU;
        return new TrackingView(o.getStatus() != null ? o.getStatus().name() : null, o.getCarrier(),
                o.getTrackingNumber(), o.getEstimatedDeliveryAt(), o.getLastTrackedAt(), events,
                shipmentViews(o, all, shipments, carrier, forAdmin), forAdmin ? declarationViews(shipments) : List.of(),
                phase != null ? phase.name() : null, urlOf(carrier, o.getTrackingNumber()), ddu);
    }

    /**
     * Los pasos del viaje. El panel los ve todos, como los manda el transportista; el comprador, uno por fase —cuándo
     * empezó— con el nombre de la fase en su idioma y sin el texto ni la ubicación del transportista, que llegan en
     * inglés o en chino y cuentan movimientos internos. El nombre va en {@code description} porque la app y la web
     * juntan en uno los pasos del mismo estado que llegan sin ella.
     */
    private List<TrackingEventView> steps(List<OrderTrackingEventEntity> milestones, boolean forAdmin) {
        if (forAdmin) {
            return trackingViewMapper.toEventViews(milestones);
        }
        String lang = LocaleHolder.get();
        Map<ShipmentPhase, TrackingEventView> byPhase = new EnumMap<>(ShipmentPhase.class);
        for (OrderTrackingEventEntity milestone : milestones) {
            ShipmentPhase phase = ShipmentPhase.fromName(milestone.getPhase());
            if (phase != null && phase != ShipmentPhase.EN_ALMACEN) {
                byPhase.putIfAbsent(phase, new TrackingEventView(milestone.getStatus(),
                        ShipmentPhaseLabel.de(phase, lang), null, null, milestone.getOccurredAt(), phase.name()));
            }
        }
        return byPhase.values().stream().sorted(
                Comparator.comparing(TrackingEventView::occurredAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
    }

    private static String urlOf(FulfillmentProvider carrier, String trackingNumber) {
        return carrier != null ? carrier.trackingUrl(trackingNumber) : null;
    }

    /**
     * Lo declarado al transportista, bulto a bulto, para que el admin pueda comprobar desde la ficha del
     * pedido que la guía salió completa y a la dirección correcta.
     *
     * <p>Los envíos anteriores a que esto se archivara no aportan entrada: la ficha no pinta el bloque y
     * ya está, igual que hace el contenido del bulto.
     */
    private List<ShipmentDeclarationView> declarationViews(List<OrderShipmentEntity> shipments) {
        List<ShipmentDeclarationView> out = new ArrayList<>();
        for (OrderShipmentEntity shipment : shipments) {
            FulfillmentProvider.ShipmentDeclaration declared = readDeclaration(shipment);
            if (declared != null) {
                out.add(new ShipmentDeclarationView(shipment.getSequenceNo(), shipment.getTrackingNumber(),
                        shipment.getWaybillNumber(), declared));
            }
        }
        return out;
    }

    /**
     * Relee la declaración archivada. Un json que ya no encaje con el modelo se ignora en lugar de tumbar
     * la ficha del pedido: el admin necesita poder abrirla sobre todo cuando algo ha ido mal.
     */
    private FulfillmentProvider.ShipmentDeclaration readDeclaration(OrderShipmentEntity shipment) {
        Map<String, Object> stored = shipment.getDeclaration();
        if (stored == null || stored.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.convertValue(stored, FulfillmentProvider.ShipmentDeclaration.class);
        } catch (IllegalArgumentException e) {
            log.warn("Fulfillment: declaración archivada ilegible en el bulto {}: {}", shipment.getSequenceNo(),
                    e.getMessage());
            return null;
        }
    }

    /**
     * Desglose por bulto. Al comprador se le devuelve vacío cuando el pedido viaja en un solo paquete: en ese
     * caso la lista global y los campos de la raíz ya lo dicen todo y añadir un "Paquete 1 de 1" solo sería
     * ruido. El admin lo recibe SIEMPRE: es donde están la etiqueta, la anulación y las incidencias de cada
     * guía, también cuando solo hay una.
     */
    private List<ShipmentTrackingView> shipmentViews(Order o, List<OrderTrackingEventEntity> allEvents,
            List<OrderShipmentEntity> shipments, FulfillmentProvider carrier, boolean forAdmin) {
        if (shipments.isEmpty() || (shipments.size() <= 1 && !forAdmin)) {
            return List.of();
        }
        // Contenido de todos los bultos de una vez: pedirlo dentro del bucle sería una consulta por
        // paquete para pintar una sola pantalla.
        Map<UUID, List<OrderShipmentItemEntity>> contents = shipmentItemRepository
                .findByShipmentIdIn(shipments.stream().map(OrderShipmentEntity::getId).toList()).stream()
                .collect(Collectors.groupingBy(OrderShipmentItemEntity::getShipmentId));
        Map<UUID, Integer> open = forAdmin
                ? incidentService.openByParcel(shipments.stream().map(OrderShipmentEntity::getId).toList())
                : Map.of();
        Map<UUID, OrderItem> lines = new HashMap<>();
        for (UUID id : jointShipments.sharingParcelWith(o.getId())) {
            Order inParcel = id.equals(o.getId()) ? o : orderRepository.findById(id).orElse(null);
            // Al comprador solo le llega lo suyo por la guardia de arriba; el panel ve lo que lleva el paquete entero.
            if (inParcel != null && inParcel.getItems() != null) {
                inParcel.getItems().forEach(i -> lines.put(i.getId(), i));
            }
        }
        List<ShipmentTrackingView> views = new ArrayList<>();
        for (OrderShipmentEntity shipment : shipments) {
            List<TrackingEventView> own = steps(
                    allEvents.stream().filter(e -> shipment.getId().equals(e.getShipmentId())).toList(), forAdmin);
            views.add(trackingViewMapper.toShipmentView(shipment, own,
                    parcelItems(contents.getOrDefault(shipment.getId(), List.of()), lines),
                    urlOf(carrier, shipment.getTrackingNumber()), forAdmin ? shipment.getLastTrackedAt() : null,
                    forAdmin ? shipment.getLabelUrl() : null,
                    forAdmin ? Integer.valueOf(open.getOrDefault(shipment.getId(), 0)) : null));
        }
        return views;
    }

    /**
     * Traduce el contenido guardado del bulto a lo que se pinta.
     *
     * <p>Los envíos creados antes de que esto existiera no tienen contenido registrado: devuelven lista
     * vacía y el seguimiento se pinta como siempre, sin fotos, en vez de fallar.
     */
    private List<ParcelItemView> parcelItems(List<OrderShipmentItemEntity> content, Map<UUID, OrderItem> lines) {
        List<ParcelItemView> out = new ArrayList<>();
        for (OrderShipmentItemEntity item : content) {
            OrderItem line = lines.get(item.getOrderItemId());
            if (line == null) {
                continue;
            }
            out.add(new ParcelItemView(line.getTitleSnapshot(), line.getImageUrlSnapshot(), line.getVariantName(),
                    item.getQuantity()));
        }
        return out;
    }

    /** El idioma de quien compró, que es quien lee los pasos del seguimiento. */
    private String buyerLanguage(Order o) {
        User buyer = o.getUserId() == null ? null : userRepository.getById(o.getUserId());
        return Languages.shortened(buyer == null ? null : buyer.getLanguage());
    }

    /**
     * La etiqueta del bulto, pedida al transportista y guardada en {@code label_url}. Sirve para reimprimir
     * una guía ya emitida; si el transportista del pedido no ofrece etiqueta por API, es un 422 y no un
     * silencio.
     */
    @Transactional
    public String shipmentLabel(UUID orderId, int sequenceNo) {
        // La guía se dio de alta con el número del pedido principal.
        Order o = orderRepository.findById(jointShipments.hostOf(orderId).orElse(orderId))
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        OrderShipmentEntity shipment = shipmentOf(orderId, sequenceNo);
        FulfillmentProvider carrier = carriers.forTarget(o)
                .orElseThrow(() -> new BusinessException(ShippingErrorCode.CARRIER_UNAVAILABLE));
        String url = carrier.shippingLabel(parcelRefNo(o, shipment))
                .orElseThrow(() -> new BusinessException(ShippingErrorCode.LABEL_UNAVAILABLE, carrier.name()));
        shipment.setLabelUrl(url);
        shipment.setUpdatedAt(Instant.now());
        shipmentRepository.save(shipment);
        return url;
    }

    /**
     * Anula la guía de un bulto. Solo se puede mientras el paquete no ha salido del almacén del
     * transportista; después responde que no y hay que gestionarlo como devolución. Una anulación fallida
     * es un 409 y no toca nada: el bulto sigue como estaba.
     */
    @Transactional
    public void cancelShipmentGuide(UUID orderId, int sequenceNo) {
        Order o = orderRepository.findById(jointShipments.hostOf(orderId).orElse(orderId))
                .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        OrderShipmentEntity shipment = shipmentOf(orderId, sequenceNo);
        FulfillmentProvider carrier = carriers.forTarget(o)
                .orElseThrow(() -> new BusinessException(ShippingErrorCode.CARRIER_UNAVAILABLE));
        if (!carrier.cancelAtCarrier(parcelRefNo(o, shipment), FulfillmentMessage.CANCELLED_BY_ADMIN.forTeam())) {
            throw new ConflictException(ShippingErrorCode.LABEL_NOT_CANCELLED, sequenceNo);
        }
        shipment.setLabelUrl(null);
        shipment.setUpdatedAt(Instant.now());
        shipmentRepository.save(shipment);
        log.info("::> [FULFILLMENT] Guía anulada pedido={} bulto={}", o.getOrderNumber(), sequenceNo);
    }

    private OrderShipmentEntity shipmentOf(UUID orderId, int sequenceNo) {
        return shipmentsOf(orderId).stream().filter(sh -> sh.getSequenceNo() == sequenceNo).findFirst()
                .orElseThrow(() -> new NotFoundException(FulfillmentErrorCode.SHIPMENT_NOT_FOUND));
    }

    /** La referencia con la que se dio de alta el bulto: número de pedido y posición. */
    private static String parcelRefNo(Order o, OrderShipmentEntity shipment) {
        return o.getOrderNumber() + "-" + shipment.getSequenceNo();
    }

    /** Registra un evento del timeline a mano (p.ej. desde el admin). */
    // Sin @Transactional propia: sólo se llama desde métodos de esta clase que ya la abren, y por
    // autoinvocación la anotación no llegaba a aplicarse. Participa en la transacción del llamador.
    public void appendEvent(UUID orderId, String status, String description, String location, String source,
            Instant occurredAt, ShipmentPhase phase) {
        trackingRepository.save(OrderTrackingEventEntity.builder().orderId(orderId).status(status)
                .description(description).location(location).source(source).phase(phase != null ? phase.name() : null)
                .occurredAt(occurredAt != null ? occurredAt : Instant.now()).createdAt(Instant.now()).build());
    }

    // ─────────────────────── Push entrante de YunExpress (事件管理) ───────────────────────

    /**
     * Aplica un push de YunExpress al timeline del pedido. El controller ya verificó la firma; aquí se
     * descifra el contenido (si viene cifrado), se resuelve el pedido por guía / número de cliente y se
     * añaden los eventos NUEVOS con el mismo dedup que el sondeo.
     *
     * <p>El sobre del push trae el contenido en {@code encrypt} (AES) o directamente en claro según la
     * política de cifrado de la aplicación; se admiten ambos para no depender de esa configuración.
     */
    @Transactional
    public void applyYunExpressPush(String rawBody) {
        JsonNode payload = parseYunExpressPayload(rawBody);
        if (payload == null) {
            return;
        }
        Order o = resolveYunExpressOrder(payload);
        if (o == null) {
            log.warn("YunExpress push: pedido no encontrado para el evento recibido");
            return;
        }
        JsonNode nested = payload.path("track_Info").path("track_events");
        JsonNode events = nested.isArray() && !nested.isEmpty() ? nested : payload.path("track_events");
        YunExpressFulfillmentService provider = yunExpressProvider().orElse(null);
        if (provider == null) {
            log.warn("YunExpress push: el proveedor activo no es YunExpress — evento ignorado");
            return;
        }
        TrackingSnapshot snap = provider.toSnapshot(events, o.getShippingCountry());
        applyPush(o, snap, events);
        for (UUID id : jointShipments.sharingParcelWith(o.getId())) {
            if (!id.equals(o.getId())) {
                orderRepository.findById(id).ifPresent(other -> applyPush(other, snap, events));
            }
        }
    }

    private void applyPush(Order o, TrackingSnapshot snap, JsonNode events) {
        // El timeline se lee UNA vez para todo el push. Antes se releía entero por cada paso —N consultas
        // por notificación— y, peor, los pasos añadidos en este mismo push no se veían entre sí salvo que
        // la sesión hiciera flush, así que un push con el mismo evento repetido lo insertaba dos veces.
        Set<String> known = new HashSet<>();
        for (OrderTrackingEventEntity e : trackingRepository.findByOrderIdOrderByOccurredAtAsc(o.getId())) {
            known.add(e.getStatus() + "|" + e.getDescription());
        }
        boolean changed = false;
        // Ya no se avisa por cada paso: el aviso es por FASE del bulto y lo da el sondeo (uno por bulto y
        // fase). El push solo completa el timeline y adelanta el estado.
        for (TrackingStep step : snap.steps()) {
            changed |= appendIfNew(o, known, step, ORIGIN_PUSH_YUNEXPRESS);
        }
        if (changed) {
            o.setLastTrackedAt(Instant.now());
            orderRepository.save(o);
            log.info("YunExpress push: timeline actualizado para pedido {}", o.getOrderNumber());
        } else if (!snap.steps().isEmpty()) {
            // Todos los pasos venían repetidos: normal, el transportista reenvía.
            log.debug("YunExpress push: pedido {} sin novedades ({} pasos ya conocidos)", o.getOrderNumber(),
                    snap.steps().size());
        } else if (events.isArray() && !events.isEmpty()) {
            // Esto NO es normal: el push trae eventos y no hemos sacado ni un paso de ellos. Pasa cuando
            // el transportista cambia el nombre de un campo o manda códigos que no reconocemos. Sin este
            // aviso el push se acepta con un 200, no se guarda nada y nadie se entera de que el
            // seguimiento se quedó congelado.
            log.warn("YunExpress push: pedido {} traía {} eventos y ninguno se ha podido interpretar"
                    + " — ¿ha cambiado el formato del proveedor?", o.getOrderNumber(), events.size());
        } else {
            log.warn("YunExpress push: pedido {} recibido sin eventos", o.getOrderNumber());
        }
    }

    /** Desenvuelve el push: descifra {@code encrypt} si viene cifrado, o usa el cuerpo tal cual. */
    private JsonNode parseYunExpressPayload(String rawBody) {
        try {
            JsonNode envelope = objectMapper.readTree(rawBody);
            String encrypted = envelope.path("encrypt").asText(null);
            if (encrypted == null || encrypted.isBlank()) {
                return envelope;
            }
            return objectMapper.readTree(eventCipher.decrypt(encrypted));
        } catch (JsonProcessingException e) {
            log.warn("YunExpress push: JSON inválido");
            return null;
        }
    }

    /** Resuelve el pedido del push por guía, tracking o nuestro número de pedido. */
    private Order resolveYunExpressOrder(JsonNode payload) {
        JsonNode info = payload.path("track_Info");
        for (String key : new String[]{"waybill_number", "order_number", "shipment_number", "tracking_number"}) {
            String value = firstNodeText(payload, key);
            if (value == null) {
                value = firstNodeText(info, key);
            }
            if (value != null) {
                // Copia final: la lambda de abajo no puede capturar la variable reasignada del bucle.
                final String waybill = value;
                // Primero por el bulto, que tiene una guía única: varios pedidos pueden llevar el mismo número si
                // comparten paquete. El número del pedido queda para los anteriores a los bultos.
                Order found = shipmentRepository.findByWaybillNumber(waybill)
                        .or(() -> shipmentRepository.findByTrackingNumber(waybill))
                        .flatMap(s -> orderRepository.findById(s.getOrderId()))
                        .or(() -> orderRepository.findByTrackingNumber(waybill)).orElse(null);
                if (found != null) {
                    return found;
                }
            }
        }
        String customerOrder = firstNodeText(payload, "customer_order_number");
        if (customerOrder == null) {
            customerOrder = firstNodeText(info, "customer_order_number");
        }
        if (customerOrder == null) {
            return null;
        }
        Order exact = orderRepository.findByOrderNumber(customerOrder).orElse(null);
        if (exact != null) {
            return exact;
        }
        // Cada bulto lleva «NX-…-n» (n = número de bulto). El número de pedido ya acaba en guion y cifras,
        // así que solo se quita el último tramo cuando el número exacto no existe.
        int dash = customerOrder.lastIndexOf('-');
        return dash > 0 && customerOrder.substring(dash + 1).matches("\\d{1,3}")
                ? orderRepository.findByOrderNumber(customerOrder.substring(0, dash)).orElse(null)
                : null;
    }

    /**
     * Añade el evento si no estaba ya (dedup por estado|descripción) y deja constancia de quién lo trajo.
     * Devuelve true si lo añadió, para saber si hay que tocar el pedido.
     */
    private boolean appendIfNew(Order o, Set<String> known, TrackingStep step, String source) {
        OrderStatus status = step.status();
        String desc = step.description();
        if (desc == null || desc.isBlank()) {
            return false;
        }
        // `known` se actualiza aquí mismo: así el dedup vale también entre los pasos de un mismo push,
        // sin depender de cuándo decida la sesión de JPA volcar los INSERT a la base de datos.
        if (!known.add(status.name() + "|" + desc)) {
            return false;
        }
        appendEvent(o.getId(), status.name(), desc, step.location(), source, step.occurredAt(), step.phase());
        advanceTrackingStatus(o, status);
        return true;
    }

    /**
     * Mueve el estado de seguimiento SOLO hacia adelante.
     *
     * <p>Sin esto el estado retrocedía por dos caminos distintos, y los dos se han visto de verdad. El
     * sondeo periódico escribía lo que dijera el carrier en ese momento, así que un pedido ya marcado
     * ENTREGADO por un push volvía a "en tránsito" en cuanto el proveedor tardaba en consolidar el
     * último evento en su API. Y en un push con varios eventos el estado quedaba en el ÚLTIMO del
     * array, que no tiene por qué ser el más avanzado: basta con que YunExpress los mande desordenados
     * —cosa que hace, porque los agrupa por nodo y no por hora— para que un pedido entregado se quede
     * anunciando la salida del almacén.
     *
     * <p>Ver a un pedido desandar el camino es de las cosas que más desconfianza generan en el
     * comprador, y además dispara avisos que ya se habían mandado.
     *
     * <p>Los estados fuera de la escala de avance ({@code progress() < 0}: cancelado, reembolsado) sí se
     * aplican siempre. No son un paso atrás sino un desenlace distinto, y perder esa información sería
     * peor que perder el orden.
     */
    private void advanceTrackingStatus(Order o, OrderStatus candidate) {
        if (candidate == null) {
            return;
        }
        OrderStatus actual = parseTrackingStatus(o.getTrackingStatus());
        if (actual == null || candidate.progress() < 0 || candidate.progress() > actual.progress()) {
            o.setTrackingStatus(candidate.name());
        }
    }

    /** El estado guardado, o null si está vacío o es un valor que ya no existe en el enum. */
    private static OrderStatus parseTrackingStatus(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        try {
            return OrderStatus.valueOf(stored);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * YunExpress, cuando hace falta su implementación concreta.
     *
     * <p>Lo piden sus propios mensajes —el webhook llega con su formato y su cifrado—, que no traen
     * pedido con el que decidir. Se le pregunta al selector por su nombre en vez de mirar «el» proveedor
     * inyectado: desde que hay dos, ese ya no es necesariamente él.
     */
    private Optional<YunExpressFulfillmentService> yunExpressProvider() {
        return carriers.ofType(YunExpressFulfillmentService.class);
    }

    private static String firstNodeText(JsonNode node, String... keys) {
        for (String k : keys) {
            String v = node.path(k).asText(null);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

}
