package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.fulfillment.application.port.JointShipments;
import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups.Group;
import com.nx036.dropshipping.fulfillment.application.service.DispatchGroups.Parcel;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.PackWarehouse;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseItemEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentItemRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Construye el fichero de importación masiva de órdenes de re-empaquetado de Yunfulfillment.
 *
 * <p>Es el RESPALDO MANUAL del registro por API ({@link YunfulfillmentPackOrderService}): el OMS admite
 * subir hasta 1000 órdenes de una vez en un .xls con un formato fijo. Genera ese fichero a partir de las
 * compras ya despachadas por el proveedor y que la API no haya registrado ya.
 *
 * <p>Lo importante no es escribir el Excel sino <b>no escribir filas malas</b>: el OMS rechaza la orden
 * y el bulto se queda en el almacén corriendo hacia los 30 días que acaban en destrucción. Por eso cada
 * pedido pasa antes por {@link #validate}, que reproduce las causas de excepción que el propio OMS
 * enumera en su filtro de anomalías.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PackOrderExportService {

    /** Tope del OMS: «A maximum of 1000 data entries can be imported simultaneously». */
    public static final int MAX_ROWS = 1000;

    /**
     * Encabezado EXACTO de la plantilla oficial. La instrucción del OMS es literal: «Please do not
     * change the template content». Se replica carácter a carácter, incluidos los paréntesis bilingües.
     */
    private static final String[] HEADERS = {"服务类型/Service Type", "仓库/Warehouse",
            "国内单号/Domestic No.(多个单号请在单元格内换行 Multiple tracking numbers, please line break within the cell)",
            "YT单号/Tracking No.(多个单号请在单元格内换行 Multiple tracking numbers, please line break within the cell)",
            "产品拍照（填写内容默认需要此服务，无法填写内容时，请填写1或0，1：需要，0：不需要）/Product photography (this service is required by default when filling in the content. If unable to fill in the content, please fill in 1 or 0, 1: required, 0: not required)",
            "开箱质检（填写内容默认需要此服务，无法填写内容时，请填写1或0，1：需要，0：不需要）/Open box quality inspection (this service is required by default when filling in the content. If unable to fill in the content, please fill in 1 or 0, 1: required, 0: not required)",
            "取出内件（填写内容默认需要此服务，无法填写内容时，请填写1或0，1：需要，0：不需要）/Retrieve the contents (this service is required by default when filling in the content, please fill in 1 or 0 when unable to fill in the content, 1: required, 0: not required)",
            "订单备注/Order Remarks",};

    private static final String SHEET_NAME = "订单批量上传";

    /** Los números YT del transportista empiezan siempre por «YT». Sirve para detectar campos cruzados. */
    private static final String YT_PREFIX = "YT";

    /**
     * ¿El pedido viaja con YunExpress?
     *
     * <p>Un pedido sin transportista anotado es anterior a que hubiera más de uno, así que se da por
     * suyo: era el único que despachaba. Con dos transportistas, en cambio, el valor está siempre.
     */
    private static boolean isYunExpress(Order order) {
        String carrier = order.getShippingCarrier();
        return isBlank(carrier) || YunExpressFulfillmentService.NAME.equalsIgnoreCase(carrier.trim());
    }

    private final SupplierPurchaseService supplierPurchaseService;
    private final OrderRepository orderRepository;
    private final PackOrderRegistrationRepository registrationRepository;
    private final OrderShipmentRepository shipmentRepository;
    private final OrderShipmentItemRepository shipmentItemRepository;

    /** Los pedidos que comparten paquete. Sin ese servicio, cada pedido viaja solo. */
    private JointShipments jointShipments = JointShipments.NONE;

    @Autowired(required = false)
    void setJointShipments(JointShipments jointShipments) {
        this.jointShipments = jointShipments;
    }

    /** Una fila del fichero: exactamente lo que el OMS espera en cada columna. */
    public record PackOrderRow(PackServiceType service, String warehouse, List<String> domesticNumbers,
            List<String> ytNumbers, boolean photography, boolean qualityInspection, boolean removeInnerItems,
            String remarks) {
    }

    /** Un pedido que NO puede exportarse todavía, con el motivo en claro para que el admin lo arregle. */
    public record PackOrderIssue(UUID orderId, String orderNumber, String reason) {
    }

    /** Lo exportable y lo que se queda fuera. Nunca se descarta en silencio. */
    public record PackOrderPlan(List<PackOrderRow> rows, List<UUID> orderIds, List<UUID> purchaseIds,
            List<PackOrderIssue> issues) {
    }

    /**
     * Un grupo de salida listo para registrar: un pedido de almacén. {@code grupo} es su posición en el
     * pedido (1 en adelante) y con el pedido forma la clave del registro; {@code purchases} son las compras
     * (paquetes de entrada) que lo componen.
     */
    public record ReadyGroup(int group, List<SupplierPurchaseEntity> purchases, PackOrderRow row) {
    }

    /**
     * Un pedido con algo listo para registrar: él, sus bultos vigentes y una fila por grupo de salida listo
     * (la que se mandaría al almacén). Un pedido de un solo bulto tiene un único grupo, el 1.
     */
    public record ReadyOrder(Order order, List<SupplierPurchaseEntity> purchases, List<ReadyGroup> groups) {

        /** Las filas del fichero, una por grupo. */
        public List<PackOrderRow> rows() {
            return groups.stream().map(ReadyGroup::row).toList();
        }
    }

    /** Lo que se puede registrar ya y lo que no, con el motivo. Base común del .xls y de la API. */
    public record Readiness(List<ReadyOrder> ready, List<PackOrderIssue> issues) {
    }

    /**
     * Planifica el fichero con todo lo que está listo para reempaquetar.
     *
     * <p>Un pedido está listo cuando todos sus bultos han salido del proveedor (hay seguimiento
     * nacional) y la guía internacional ya existe (hay número YT). Lo que no cumple se devuelve en
     * {@code issues} con el motivo: un pedido excluido sin explicación es un bulto que nadie va a
     * reclamar hasta que lo destruyan.
     *
     * <p>Un pedido ya registrado por API (o con el registro en curso) NO entra: el almacén rechaza un YT
     * duplicado y el fichero entero se perdería por esa fila.
     */
    @Transactional(readOnly = true)
    public PackOrderPlan plan() {
        Readiness readiness = evaluate(true);
        List<PackOrderRow> rows = new ArrayList<>();
        Set<UUID> orderIds = new LinkedHashSet<>();
        List<UUID> purchaseIds = new ArrayList<>();
        List<PackOrderIssue> issues = new ArrayList<>(readiness.issues());
        for (ReadyOrder r : readiness.ready()) {
            for (ReadyGroup g : r.groups()) {
                if (rows.size() >= MAX_ROWS) {
                    // No se recorta en silencio: el resto queda anotado para la siguiente tanda.
                    issues.add(new PackOrderIssue(r.order().getId(), r.order().getOrderNumber(),
                            FulfillmentMessage.EXPORT_LIMIT_EXCEEDED.of(LocaleHolder.get(), MAX_ROWS)));
                    continue;
                }
                rows.add(g.row());
                orderIds.add(r.order().getId());
                g.purchases().forEach(p -> purchaseIds.add(p.getId()));
            }
        }
        log.info("Plan de re-empaquetado: {} fila(s) exportables, {} pendiente(s) de arreglar", rows.size(),
                issues.size());
        return new PackOrderPlan(rows, new ArrayList<>(orderIds), purchaseIds, issues);
    }

    /**
     * Los pedidos listos para registrar por API, sin tope de filas y sin tocar nada.
     *
     * <p>Es lo mismo que ve el .xls: una sola definición de «listo», para que las dos vías no discrepen.
     */
    @Transactional(readOnly = true)
    public Readiness readiness() {
        return evaluate(false);
    }

    /** La clave de un pedido de almacén: el pedido de cliente y su grupo de salida. */
    private record GroupKey(UUID orderId, int group) {
    }

    private Readiness evaluate(boolean skipBlockedByRegistration) {
        Map<UUID, List<SupplierPurchaseEntity>> byOrder = new LinkedHashMap<>();
        Map<UUID, UUID> owners = new HashMap<>();
        for (SupplierPurchaseEntity p : supplierPurchaseService.exportQueue()) {
            // Los pedidos que comparten paquete son UN pedido de almacén, a nombre del principal: todos sus paquetes
            // de entrada salen en la misma guía.
            UUID owner = owners.computeIfAbsent(p.getOrderId(), id -> jointShipments.hostOf(id).orElse(id));
            byOrder.computeIfAbsent(owner, k -> new ArrayList<>()).add(p);
        }
        Map<GroupKey, PackOrderRegistrationEntity> registrations = new HashMap<>();
        for (PackOrderRegistrationEntity r : registrationRepository.findByOrderIdIn(byOrder.keySet())) {
            registrations.put(new GroupKey(r.getOrderId(), r.getDispatchGroup()), r);
        }
        List<ReadyOrder> ready = new ArrayList<>();
        List<PackOrderIssue> issues = new ArrayList<>();
        for (Map.Entry<UUID, List<SupplierPurchaseEntity>> e : byOrder.entrySet()) {
            Order order = orderRepository.findById(e.getKey()).orElse(null);
            if (order == null) {
                continue;
            }
            List<OrderShipmentEntity> shipments = shipmentRepository.findByOrderIdOrderBySequenceNoAsc(e.getKey());
            // Sin bultos guardados (pedido antiguo) o con uno solo, todo el pedido es UN pedido de almacén y
            // la guía es la del pedido: exactamente lo de siempre.
            ReadyOrder result = shipments.size() <= 1
                    ? evaluateSingleParcelOrder(order, e.getValue(), registrations, skipBlockedByRegistration, issues)
                    : evaluateSplitOrder(order, e.getValue(), shipments, registrations, skipBlockedByRegistration,
                            issues);
            if (result != null) {
                ready.add(result);
            }
        }
        return new Readiness(ready, issues);
    }

    private ReadyOrder evaluateSingleParcelOrder(Order order, List<SupplierPurchaseEntity> purchases,
            Map<GroupKey, PackOrderRegistrationEntity> registrations, boolean skipBlockedByRegistration,
            List<PackOrderIssue> issues) {
        if (blockedByRegistration(order, registrations.get(new GroupKey(order.getId(), 1)), skipBlockedByRegistration,
                issues)) {
            return null;
        }
        List<String> problems = validate(order, purchases);
        if (!problems.isEmpty()) {
            problems.forEach(r -> issues.add(new PackOrderIssue(order.getId(), order.getOrderNumber(), r)));
            return null;
        }
        return new ReadyOrder(order, purchases, List.of(new ReadyGroup(1, purchases, toRow(order, purchases))));
    }

    /**
     * Un pedido repartido en varios bultos: se parte en grupos de salida ({@link DispatchGroups}) y cada uno
     * es un pedido de almacén con sus propias compras, guías y servicio.
     *
     * <p>El grupo se forma con TODAS las compras vigentes del pedido y no solo con las de la cola: si una
     * parte ya se registró (o se volcó a mano), mirar solo el resto cambiaría la composición de los grupos
     * y, con ella, su numeración.
     */
    private ReadyOrder evaluateSplitOrder(Order order, List<SupplierPurchaseEntity> queue,
            List<OrderShipmentEntity> shipments, Map<GroupKey, PackOrderRegistrationEntity> registrations,
            boolean skipBlockedByRegistration, List<PackOrderIssue> issues) {
        if (!isYunExpress(order)) {
            issues.add(new PackOrderIssue(order.getId(), order.getOrderNumber(), isNotYunExpress(order)));
            return null;
        }
        List<SupplierPurchaseEntity> inForceOnes = supplierPurchaseService.forOrder(order.getId()).stream()
                .filter(p -> p.getStatus() != SupplierPurchaseStatus.CANCELLED)
                .sorted(Comparator.comparing(SupplierPurchaseEntity::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (inForceOnes.isEmpty()) {
            issues.add(new PackOrderIssue(order.getId(), order.getOrderNumber(),
                    FulfillmentMessage.ALL_PURCHASES_CANCELLED.of(LocaleHolder.get())));
            return null;
        }
        Map<UUID, UUID> linePurchase = new HashMap<>();
        Map<UUID, Integer> purchasedUnits = new HashMap<>();
        for (SupplierPurchaseEntity p : inForceOnes) {
            for (SupplierPurchaseItemEntity link : supplierPurchaseService.itemsOf(p.getId())) {
                linePurchase.put(link.getOrderItemId(), p.getId());
                purchasedUnits.merge(link.getOrderItemId(), link.getQuantity(), Integer::sum);
            }
        }
        List<Parcel> parcels = parcelsOf(shipments);
        String mismatch = splitMismatch(purchasedUnits, parcels);
        if (mismatch != null) {
            issues.add(new PackOrderIssue(order.getId(), order.getOrderNumber(), mismatch));
            return null;
        }
        Set<UUID> queued = new LinkedHashSet<>();
        queue.forEach(p -> queued.add(p.getId()));
        Map<UUID, String> labels = lineLabels(order);
        List<ReadyGroup> groups = new ArrayList<>();
        for (Group g : DispatchGroups.group(inForceOnes, linePurchase, parcels)) {
            if (g.purchases().stream().noneMatch(p -> queued.contains(p.getId()))) {
                // Nada pendiente en este grupo: ya se registró o se volcó, y no hay nada que decir.
                continue;
            }
            if (blockedByRegistration(order, registrations.get(new GroupKey(order.getId(), g.number())),
                    skipBlockedByRegistration, issues)) {
                continue;
            }
            List<String> problems = validateGroup(g, queued);
            if (!problems.isEmpty()) {
                problems.forEach(r -> issues.add(new PackOrderIssue(order.getId(), order.getOrderNumber(), r)));
                continue;
            }
            groups.add(new ReadyGroup(g.number(), g.purchases(), toRow(g, labels)));
        }
        return groups.isEmpty() ? null : new ReadyOrder(order, queue, groups);
    }

    /** Ya está en el almacén (o lo estará en cuanto se aclare): se avisa, no se calla. */
    private static boolean blockedByRegistration(Order order, PackOrderRegistrationEntity registration,
            boolean skipBlockedByRegistration, List<PackOrderIssue> issues) {
        if (skipBlockedByRegistration && registration != null && registration.getStatus().blocksManualExport()) {
            issues.add(new PackOrderIssue(order.getId(), order.getOrderNumber(),
                    FulfillmentMessage.ALREADY_REGISTERED_BY_API.of(LocaleHolder.get(), registration.getStatus())));
            return true;
        }
        return false;
    }

    private List<Parcel> parcelsOf(List<OrderShipmentEntity> shipments) {
        Map<UUID, Map<UUID, Integer>> content = new HashMap<>();
        for (OrderShipmentItemEntity item : shipmentItemRepository
                .findByShipmentIdIn(shipments.stream().map(OrderShipmentEntity::getId).toList())) {
            content.computeIfAbsent(item.getShipmentId(), k -> new HashMap<>()).merge(item.getOrderItemId(),
                    item.getQuantity(), Integer::sum);
        }
        List<Parcel> out = new ArrayList<>();
        for (OrderShipmentEntity s : shipments) {
            out.add(new Parcel(s.getSequenceNo(), s.getTrackingNumber(), content.getOrDefault(s.getId(), Map.of())));
        }
        return out;
    }

    /**
     * Comprueba que los bultos guardados cubren todo lo comprado. Si falta algo (un bulto sin emitir tras
     * un fallo a mitad, o un pedido antiguo cuyos bultos no guardaron su contenido) no se sabe a qué grupo
     * pertenece cada guía, y registrar a ciegas mandaría al almacén un reparto inventado.
     *
     * @return el motivo, o {@code null} si todo cuadra
     */
    private static String splitMismatch(Map<UUID, Integer> purchasedUnits, List<Parcel> parcels) {
        Map<UUID, Integer> allocated = new HashMap<>();
        for (Parcel b : parcels) {
            b.unitsPerLine().forEach((line, units) -> allocated.merge(line, units, Integer::sum));
        }
        for (Map.Entry<UUID, Integer> e : purchasedUnits.entrySet()) {
            if (allocated.getOrDefault(e.getKey(), 0) < e.getValue()) {
                return FulfillmentMessage.PARCELS_DO_NOT_COVER_PURCHASE.of(LocaleHolder.get());
            }
        }
        return null;
    }

    private static Map<UUID, String> lineLabels(Order order) {
        Map<UUID, String> out = new HashMap<>();
        if (order.getItems() == null) {
            return out;
        }
        for (OrderItem i : order.getItems()) {
            String label = !isBlank(i.getSkuSnapshot())
                    ? i.getSkuSnapshot()
                    : (!isBlank(i.getSupplierSkuId()) ? i.getSupplierSkuId() : i.getTitleSnapshot());
            out.put(i.getId(), isBlank(label) ? FulfillmentMessage.LINE.of(LocaleHolder.get()) : label);
        }
        return out;
    }

    /** Lo que el almacén rechazaría de UN grupo de salida, todo junto para que el admin lo arregle de una vez. */
    private List<String> validateGroup(Group g, Set<UUID> queued) {
        List<String> problems = new ArrayList<>();
        String purchases = g.purchases().stream().map(p -> p.getId().toString()).reduce((a, b) -> a + ", " + b)
                .orElse("");
        if (g.parcels().isEmpty()) {
            problems.add(FulfillmentMessage.NO_WAYBILL_FOR_PURCHASE.of(LocaleHolder.get(), purchases));
            return problems;
        }
        if (g.mixed()) {
            problems.add(FulfillmentMessage.MIXED_SUPPLIERS.of(LocaleHolder.get(), String.join(", ", g.waybills()),
                    g.purchases().size(), purchases));
            return problems;
        }
        for (SupplierPurchaseEntity p : g.purchases()) {
            if (!queued.contains(p.getId())) {
                problems.add(FulfillmentMessage.GROUP_HALF_REGISTERED.of(LocaleHolder.get(), p.getId()));
            }
        }
        problems.addAll(purchaseProblems(g.purchases()));
        for (Parcel b : g.parcels()) {
            if (isBlank(b.waybill())) {
                problems.add(FulfillmentMessage.PARCEL_WITHOUT_YT.of(LocaleHolder.get(), b.sequenceNo()));
            } else if (!b.waybill().startsWith(YT_PREFIX)) {
                problems.add(FulfillmentMessage.NOT_A_YT_NUMBER.of(LocaleHolder.get(), b.waybill()));
            }
        }
        problems.addAll(warehouseProblems(g.purchases()));
        return problems;
    }

    /**
     * Comprueba lo que el OMS rechazaría, antes de mandárselo.
     *
     * <p>Cada regla corresponde a una causa real de su listado de anomalías. Devolver una lista y no
     * lanzar excepción es deliberado: interesa ver TODOS los problemas del pedido de una vez, no el
     * primero.
     */
    public List<String> validate(Order order, List<SupplierPurchaseEntity> purchases) {
        List<String> problems = new ArrayList<>();
        // Esta plantilla es la del OMS de YunExpress, y el re-empaquetado es SU servicio de almacén. Un
        // pedido que viaja con otro transportista no tiene nada que hacer en este fichero: su mercancía
        // va a otro almacén. Se dice así y no se deja caer en la comprobación del prefijo YT de abajo,
        // que acusaría a su guía de «no parecer un YT» — cierto, y completamente irrelevante.
        if (!isYunExpress(order)) {
            problems.add(isNotYunExpress(order));
            return problems;
        }
        List<SupplierPurchaseEntity> pending = purchases.stream()
                .filter(p -> p.getStatus() != SupplierPurchaseStatus.CANCELLED).toList();
        if (pending.isEmpty()) {
            problems.add(FulfillmentMessage.ALL_PURCHASES_CANCELLED.of(LocaleHolder.get()));
            return problems;
        }
        problems.addAll(purchaseProblems(pending));
        if (isBlank(order.getTrackingNumber())) {
            // Decir solo «falta la guía» dejaba al admin sin saber qué hacer: la guía no se emite al
            // registrar el seguimiento chino, sino al despachar el pedido, y eso ocurre en otra
            // pantalla. Sin esta indicación el fichero no se activaba nunca y no había forma de
            // averiguar por qué.
            problems.add(FulfillmentMessage.ORDER_WITHOUT_YT.of(LocaleHolder.get()));
        } else if (!order.getTrackingNumber().startsWith(YT_PREFIX)) {
            problems.add(FulfillmentMessage.NOT_A_YT_NUMBER.of(LocaleHolder.get(), order.getTrackingNumber()));
        }
        problems.addAll(warehouseProblems(pending));
        return problems;
    }

    private static String isNotYunExpress(Order order) {
        return FulfillmentMessage.OTHER_CARRIER_WAREHOUSE.of(LocaleHolder.get(), order.getShippingCarrier());
    }

    /** Lo que el OMS rechazaría de los paquetes de entrada: seguimiento nacional ausente, cruzado o ya con orden. */
    private static List<String> purchaseProblems(List<SupplierPurchaseEntity> pending) {
        List<String> problems = new ArrayList<>();
        for (SupplierPurchaseEntity p : pending) {
            if (isBlank(p.getDomesticTracking())) {
                problems.add(FulfillmentMessage.DOMESTIC_TRACKING_MISSING.of(LocaleHolder.get(), p.getId()));
            } else if (p.getDomesticTracking().startsWith(YT_PREFIX)) {
                // Causa literal del OMS: «The domestic tracking number and the YT tracking number are
                // registered in the wrong positions».
                problems.add(
                        FulfillmentMessage.DOMESTIC_TRACKING_IS_YT.of(LocaleHolder.get(), p.getDomesticTracking()));
            }
            if (p.getPackOrderNo() != null) {
                problems.add(FulfillmentMessage.ALREADY_HAS_PACK_ORDER.of(LocaleHolder.get(), p.getId(),
                        p.getPackOrderNo()));
            }
        }
        return problems;
    }

    /**
     * El OMS rechaza el fichero ENTERO si una fila trae un almacén no operativo («Warehouse does not exist»),
     * así que la fila mala tiene que quedarse fuera antes de generarlo.
     */
    private static List<String> warehouseProblems(List<SupplierPurchaseEntity> pending) {
        PackWarehouse warehouse = PackWarehouse.fromCode(pending.get(0).getWarehouseCode());
        if (warehouse.usableForImport()) {
            return List.of();
        }
        return List.of(FulfillmentMessage.WAREHOUSE_DOES_NOT_REPACK.of(LocaleHolder.get(),
                pending.get(0).getWarehouseCode(), PackWarehouse.CNCHASHAN + " / " + PackWarehouse.CNJIASHAN));
    }

    private PackOrderRow toRow(Order order, List<SupplierPurchaseEntity> purchases) {
        List<String> domestic = purchases.stream().filter(p -> p.getStatus() != SupplierPurchaseStatus.CANCELLED)
                .map(SupplierPurchaseEntity::getDomesticTracking).toList();
        PackServiceType service = PackServiceType.forIncomingParcels(domestic.size());
        String warehouse = purchases.get(0).getWarehouseCode();
        // El re-empaquetado NO admite nota («只更换包装发货»): mandarla invalidaría la fila. Con varios
        // bultos sí se acepta, y ahí conviene decir que van juntos.
        String remarks = service.allowsRemarks() ? DispatchGroups.CONSOLIDATE_NOTE : "";
        return new PackOrderRow(service, warehouse, domestic, List.of(order.getTrackingNumber()), false, false, true,
                remarks);
    }

    /** La fila de un grupo de salida: sus paquetes de entrada, SUS guías, el servicio que le toca y la nota. */
    private PackOrderRow toRow(Group g, Map<UUID, String> labels) {
        List<String> domestic = g.purchases().stream().map(SupplierPurchaseEntity::getDomesticTracking).toList();
        PackServiceType service = DispatchGroups.service(g);
        return new PackOrderRow(service, g.purchases().get(0).getWarehouseCode(), domestic, g.waybills(), false, false,
                true, DispatchGroups.note(g, labels));
    }

    /**
     * Escribe el .xls en memoria.
     *
     * <p>Formato BIFF8 (HSSF) y no XLSX: el OMS solo acepta la extensión {@code .xls} y rechaza el
     * formato nuevo aunque se le cambie el nombre al fichero.
     */
    public byte[] toXls(List<PackOrderRow> rows) {
        try (Workbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet(SHEET_NAME);
            Row header = sheet.createRow(0);
            for (int c = 0; c < HEADERS.length; c++) {
                header.createCell(c).setCellValue(HEADERS[c]);
            }
            // Varios números van en UNA celda separados por salto de línea, tal y como pide la plantilla
            // («请在单元格内换行»). Sin ajuste de línea el valor se guarda igual, pero es ilegible al
            // revisarlo antes de subirlo.
            CellStyle wrapped = wb.createCellStyle();
            wrapped.setWrapText(true);
            for (int i = 0; i < rows.size(); i++) {
                PackOrderRow r = rows.get(i);
                Row row = sheet.createRow(i + 1);
                row.createCell(0).setCellValue(r.service().code());
                row.createCell(1).setCellValue(r.warehouse());
                multiline(row.createCell(2), r.domesticNumbers(), wrapped);
                multiline(row.createCell(3), r.ytNumbers(), wrapped);
                row.createCell(4).setCellValue(flag(r.photography()));
                row.createCell(5).setCellValue(flag(r.qualityInspection()));
                row.createCell(6).setCellValue(flag(r.removeInnerItems()));
                row.createCell(7).setCellValue(r.remarks() == null ? "" : r.remarks());
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("No se pudo generar el fichero de re-empaquetado", e);
        }
    }

    private static void multiline(Cell cell, List<String> values, CellStyle style) {
        cell.setCellValue(String.join("\n", values));
        cell.setCellStyle(style);
    }

    /**
     * Marca un servicio de valor añadido.
     *
     * <p>«1» para pedirlo y celda VACÍA para no pedirlo, que es como lo escribe la propia plantilla en
     * su hoja de ejemplos: donde no quieren el servicio dejan el hueco en blanco, nunca un cero. La
     * primera importación real fue con «0» y la orden salió listando los tres servicios, así que el
     * cero no se comporta como un «no» — y cada uno cuesta 0,5 CNY por pieza.
     */
    private static String flag(boolean on) {
        return on ? "1" : "";
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
