package com.nx036.dropshipping.fulfillment.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.BaseException;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ConflictException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.fulfillment.api.AdminSupplierPurchaseApi;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminJointShipmentDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPackOrderCancelDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchaseBoughtDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchasePackedDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchaseShippedDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.out.AdminJointShipmentsDtoOut;
import com.nx036.dropshipping.fulfillment.api.dto.out.AdminSupplierPurchaseDtoOut;
import com.nx036.dropshipping.fulfillment.api.dto.out.PackOrderRegistrationDtoOut;
import com.nx036.dropshipping.fulfillment.application.service.JointShipmentService;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService;
import com.nx036.dropshipping.fulfillment.application.service.PackOrderExportService.PackOrderPlan;
import com.nx036.dropshipping.fulfillment.application.service.PurchaseEconomics;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService.Buyer;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService.PurchaseView;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentErrorCode;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.PackServiceType;
import com.nx036.dropshipping.fulfillment.domain.enums.PackWarehouse;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipment;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipmentRefused;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * La mesa de trabajo del admin para el tramo chino: qué comprar en 1688, en qué punto va cada bulto y
 * el fichero listo para subir al OMS de Yunfulfillment.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/purchases")
@RequiredArgsConstructor
public class AdminSupplierPurchaseController implements AdminSupplierPurchaseApi {

    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    /** Los importes se compran y se pagan en yuanes; la comparación se enseña en su moneda. */
    private static final String CNY = "CNY";
    private static final String EUR = "EUR";
    /** Como mucho, los pedidos de una página del tablero. */
    private static final int MAX_ORDERS = 200;

    private final SupplierPurchaseService purchaseService;
    private final PackOrderExportService packOrderExportService;
    private final CurrencyRateService currencyRateService;
    private final OrderUseCase orderUseCase;
    private final YunfulfillmentPackOrderService packOrderRegistrationService;
    private JointShipmentService jointShipmentService;

    @Autowired
    void setJointShipmentService(JointShipmentService jointShipmentService) {
        this.jointShipmentService = jointShipmentService;
    }

    /** Código de cliente en Yunfulfillment: va en el destinatario y pegado al final de la dirección. */
    @Value("${nexadrop.fulfillment.customer-code:CNHC459832}")
    private String customerCode;

    @Override
    public ResponseEntity<PageResponse<AdminSupplierPurchaseDtoOut>> queue(String status, String search, int page,
            int size) {
        Page<PurchaseView> result = purchaseService.openQueueView(parseStatus(status), search, page, size);
        Map<UUID, PackOrderRegistrationEntity> registrations = registrationsOf(result.getContent());
        return ResponseEntity.ok(PageResponse.map(result, v -> toDto(v, registrations)));
    }

    /**
     * Traduce el filtro de estado del tablero. En blanco o desconocido = sin filtro (toda la cola), para
     * no romper la pantalla por un valor raro; la UI solo manda estados válidos.
     */
    private SupplierPurchaseStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return SupplierPurchaseStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @Override
    public ResponseEntity<List<AdminSupplierPurchaseDtoOut>> forOrder(UUID orderId) {
        return ResponseEntity.ok(toDtos(purchaseService.viewsForOrder(orderId)));
    }

    @Override
    public ResponseEntity<List<AdminSupplierPurchaseDtoOut>> plan(UUID orderId) {
        return ResponseEntity.ok(toDtos(purchaseService.planForExistingOrder(orderId)));
    }

    @Override
    public ResponseEntity<List<AdminSupplierPurchaseDtoOut>> atRisk() {
        return ResponseEntity.ok(toDtos(purchaseService.atRiskViews()));
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> bought(UUID id, AdminPurchaseBoughtDtoIn body) {
        SupplierPurchaseEntity purchase = purchaseService.markPurchased(id, body.getPurchaseRef(),
                toCents(body.getCostCny()), toCents(body.getShippingCny()));
        forwardIfFullyPurchased(purchase.getOrderId());
        return ResponseEntity.ok(reload(purchase));
    }

    /**
     * Con toda la mercancía comprada, el pedido pasa a «enviado a proveedor» por su cuenta.
     *
     * <p>Ese salto era manual y en otra pantalla, y saltárselo tenía dos consecuencias que no parecían
     * relacionadas: el cliente seguía viendo «pagado» aunque su pedido estuviera comprado y de camino,
     * y el fichero de re-empaquetado no se activaba nunca, porque la guía internacional solo se emite
     * sobre pedidos despachados.
     *
     * <p>No adelanta la guía: esa tiene su propia condición —que TODOS los bultos vayan ya camino del
     * almacén—, así que comprar no basta para emitirla.
     *
     * <p>Un fallo aquí no puede tumbar el registro de la compra, que es lo que el admin acaba de hacer
     * y ya está guardado: se deja anotado y se sigue.
     */
    private void forwardIfFullyPurchased(UUID orderId) {
        if (orderId == null || !purchaseService.allPurchased(orderId)) {
            return;
        }
        try {
            orderUseCase.forwardOrder(orderId);
        } catch (RuntimeException e) {
            log.warn("No se pudo dar por enviado al proveedor el pedido {}: {}", orderId, e.getMessage());
        }
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> shipped(UUID id, AdminPurchaseShippedDtoIn body) {
        SupplierPurchaseEntity purchase = purchaseService.markShipped(id, body.getDomesticTracking(),
                body.getDomesticCarrier());
        // También aquí, y no solo al comprar: un pedido que se quedara atrás —porque sus compras se
        // registraron antes de que esto existiera— se pone al día en el siguiente avance en lugar de
        // quedarse colgado para siempre.
        forwardIfFullyPurchased(purchase.getOrderId());
        return ResponseEntity.ok(reload(purchase));
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> received(UUID id) {
        SupplierPurchaseEntity purchase = purchaseService.markReceived(id);
        forwardIfFullyPurchased(purchase.getOrderId());
        return ResponseEntity.ok(reload(purchase));
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> packed(UUID id, AdminPurchasePackedDtoIn body) {
        return ResponseEntity.ok(reload(purchaseService.markPacked(id, body.getPackOrderNo(), body.getServiceType())));
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> cancel(UUID id, String reason) {
        // Cancelar la compra es cancelar el PEDIDO, con su reembolso (regla del titular, 5-dic-2026).
        Order order = orderUseCase.cancelOrderFromPurchase(id, reason);
        return ResponseEntity.ok(reload(id, order.getId(), SupplierPurchaseStatus.CANCELLED));
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> reopen(UUID id) {
        return ResponseEntity.ok(reload(purchaseService.reopen(id)));
    }

    @Override
    public ResponseEntity<Map<String, Object>> packSheetPreview() {
        PackOrderPlan plan = packOrderExportService.plan();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exportable", plan.rows().size());
        out.put("orderIds", plan.orderIds());
        out.put("rows", plan.rows());
        out.put("issues", plan.issues());
        out.put("apiRegistrationEnabled", packOrderRegistrationService.isEnabled());
        return ResponseEntity.ok(out);
    }

    @Override
    public ResponseEntity<byte[]> packSheet() {
        PackOrderPlan plan = packOrderExportService.plan();
        byte[] xls = packOrderExportService.toXls(plan.rows());
        // Marcadas como exportadas: salen de la cola de exportación para no repetir el YT en el
        // siguiente fichero. NO es marcar reempaquetado (eso es confirmPacked, tras subir al OMS).
        purchaseService.markExported(plan.purchaseIds());
        // Nombre con fecha y hora para distinguir descargas y saber cuál es la última. El front pone su
        // propia hora (la del navegador); este es el respaldo para quien llame la API directamente.
        String filename = "yunfulfillment-packorder_" + FILE_STAMP.format(Instant.now().atZone(ZoneId.systemDefault()))
                + ".xls";
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).body(xls);
    }

    @Override
    public ResponseEntity<AdminSupplierPurchaseDtoOut> reexport(UUID id) {
        return ResponseEntity.ok(reload(purchaseService.requestReexport(id)));
    }

    /**
     * Cierra el ciclo tras subir el fichero al OMS.
     *
     * <p>No se marca al descargar: entre la descarga y la subida puede pasar cualquier cosa, y dar por
     * reempaquetado un bulto cuyo fichero nunca se subió es exactamente lo que lleva a los 30 días y la
     * destrucción.
     */
    @Override
    public ResponseEntity<Map<String, Object>> confirmPacked(List<UUID> purchaseIds) {
        int ok = 0;
        List<String> failed = new ArrayList<>();
        for (UUID id : purchaseIds) {
            try {
                purchaseService.markPacked(id, null, null);
                ok++;
            } catch (RuntimeException e) {
                failed.add(id.toString());
                log.warn("No se pudo marcar como reempaquetada la compra {}: {}", id, e.getMessage());
            }
        }
        Map<String, Object> out = new HashMap<>();
        out.put("marked", ok);
        out.put("failed", failed);
        return ResponseEntity.ok(out);
    }

    private List<AdminSupplierPurchaseDtoOut> toDtos(List<PurchaseView> views) {
        Map<UUID, PackOrderRegistrationEntity> registrations = registrationsOf(views);
        return views.stream().map(v -> toDto(v, registrations)).toList();
    }

    /** Los registros de la API de todos los pedidos de la página, en una sola consulta. */
    private Map<UUID, PackOrderRegistrationEntity> registrationsOf(List<PurchaseView> views) {
        return packOrderRegistrationService
                .findAll(views.stream().map(v -> v.purchase().getOrderId()).distinct().toList());
    }

    @Override
    public ResponseEntity<PackOrderRegistrationDtoOut> packOrder(UUID orderId) {
        return packOrderRegistrationService.find(orderId).map(r -> ResponseEntity.ok(toRegistrationDto(r, null)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @Override
    public ResponseEntity<PackOrderRegistrationDtoOut> sendPackOrder(UUID orderId) {
        return ResponseEntity.ok(toRegistrationDto(packOrderRegistrationService.send(orderId), null));
    }

    @Override
    public ResponseEntity<PackOrderRegistrationDtoOut> cancelPackOrder(UUID orderId, AdminPackOrderCancelDtoIn body) {
        return ResponseEntity
                .ok(toRegistrationDto(packOrderRegistrationService.cancel(orderId, body.getReason()), null));
    }

    @Override
    public ResponseEntity<PageResponse<PackOrderRegistrationDtoOut>> packOrders(List<String> status, int page,
            int size) {
        List<PackOrderRegistrationStatus> filter = new ArrayList<>();
        if (status != null) {
            for (String s : status) {
                try {
                    filter.add(PackOrderRegistrationStatus.valueOf(s.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                    // Un estado desconocido se ignora, como en el filtro del tablero.
                }
            }
        }
        return ResponseEntity.ok(PageResponse.map(packOrderRegistrationService.list(filter, page, size),
                item -> toRegistrationDto(item.registration(), item.orderNumber())));
    }

    @Override
    public ResponseEntity<Void> resetPackOrder(UUID orderId) {
        packOrderRegistrationService.reset(orderId);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<AdminJointShipmentsDtoOut> jointShipments(List<UUID> orderIds) {
        JointShipmentService.Overview o = jointShipmentService.overviewOf(orderIds.stream().limit(MAX_ORDERS).toList());
        return ResponseEntity.ok(AdminJointShipmentsDtoOut.builder().enabled(jointShipmentService.isEnabled())
                .proposals(o.proposals().stream().map(this::toGroup).toList())
                .joined(o.joined().stream().map(this::toGroup).toList())
                .splits(o.splits().stream()
                        .map(s -> AdminJointShipmentsDtoOut.Split.builder().orderId(s.order().getId())
                                .orderNumber(s.order().getOrderNumber()).reason(s.reason().name()).build())
                        .toList())
                .build());
    }

    @Override
    public ResponseEntity<AdminJointShipmentsDtoOut.Group> joinShipments(AdminJointShipmentDtoIn body) {
        try {
            return ResponseEntity.ok(toGroup(jointShipmentService.join(body.getOrderIds())));
        } catch (JointShipmentRefused refused) {
            throw toApi(refused);
        }
    }

    @Override
    public ResponseEntity<Void> separateShipments(AdminJointShipmentDtoIn body) {
        try {
            jointShipmentService.separate(body.getOrderIds());
        } catch (JointShipmentRefused refused) {
            throw toApi(refused);
        }
        return ResponseEntity.noContent().build();
    }

    private static BaseException toApi(JointShipmentRefused refused) {
        return switch (refused.getReason()) {
            case DISABLED -> new BusinessException(FulfillmentErrorCode.JOINT_DISABLED);
            case NOT_POSSIBLE -> new ConflictException(FulfillmentErrorCode.JOINT_NOT_POSSIBLE);
            case ALREADY_ISSUED -> new ConflictException(FulfillmentErrorCode.JOINT_ALREADY_ISSUED);
            case ORDER_NOT_FOUND -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND);
        };
    }

    private AdminJointShipmentsDtoOut.Group toGroup(JointShipmentService.Proposal p) {
        return group(p.orders(), "PROPOSED", p.channelCode(), p.plan().billableGrams(), p.plan().largestValueCents(),
                p.separateCostCents(), p.jointCostCents(), p.deadline());
    }

    private AdminJointShipmentsDtoOut.Group toGroup(JointShipmentService.Joined j) {
        JointShipment joint = j.joint();
        return group(j.orders(), joint.status().name(), joint.channelCode(), joint.weightGrams(),
                joint.declaredValueCents(), joint.separateCostCents(), joint.jointCostCents(), joint.deadlineAt());
    }

    private AdminJointShipmentsDtoOut.Group group(List<Order> orders, String status, String channel, int weightGrams,
            int declaredCents, int separateCents, int jointCents, Instant deadline) {
        return AdminJointShipmentsDtoOut.Group.builder()
                .orders(orders.stream()
                        .map(o -> AdminJointShipmentsDtoOut.Member.builder().orderId(o.getId())
                                .orderNumber(o.getOrderNumber()).build())
                        .toList())
                .status(status).channelCode(channel).weightGrams(weightGrams).declaredValueFormatted(eur(declaredCents))
                .separateCostFormatted(eur(separateCents)).jointCostFormatted(eur(jointCents))
                .savingsFormatted(eur(separateCents - jointCents)).deadlineAt(deadline).build();
    }

    /** Los costes se calculan en dólares; el panel los enseña en euros, como el resto de sus cuentas de envío. */
    private String eur(int usdCents) {
        return currencyRateService.formatDisplay(
                currencyRateService.usdTo(BigDecimal.valueOf(usdCents, 2), EUR).setScale(2, RoundingMode.HALF_UP), EUR);
    }

    private PackOrderRegistrationDtoOut toRegistrationDto(PackOrderRegistrationEntity r, String orderNumber) {
        return PackOrderRegistrationDtoOut.builder().orderId(r.getOrderId()).orderNumber(orderNumber)
                .status(r.getStatus().name()).orderCode(r.getOrderCode()).serviceType(r.getServiceType())
                .grupo(r.getDispatchGroup()).ytNumber(r.getYtNumber()).domesticNumbers(r.getDomesticNumbers())
                .draft(r.isDraft()).attempts(r.getAttempts()).error(r.getLastError())
                .nextAttemptAt(r.getNextAttemptAt()).pendingSince(r.getPendingSince())
                .daysPending(packOrderRegistrationService.daysPending(r)).cancelReason(r.getCancelReason())
                .registeredAt(r.getRegisteredAt()).updatedAt(r.getUpdatedAt())
                .needsAttention(packOrderRegistrationService.needsAttention(r))
                .warehouseStatus(r.getWarehouseStatus() == null ? null : r.getWarehouseStatus().name())
                .arrivedCount(r.getArrivedCount()).expectedCount(r.getExpectedCount()).packedAt(r.getPackedAt())
                .outboundAt(r.getOutboundAt()).exceptionInfo(r.getExceptionInfo())
                .warehouseFeeCnyCents(r.getWarehouseFeeCnyCents()).checkedAt(r.getCheckedAt())
                .checkFailingSince(r.getCheckFailingSince()).checkError(r.getCheckError()).build();
    }

    /** Proyección tras una acción suelta: recarga la vista para devolver la fila completa, no un trozo. */
    private AdminSupplierPurchaseDtoOut reload(SupplierPurchaseEntity p) {
        return reload(p.getId(), p.getOrderId(), p.getStatus());
    }

    private AdminSupplierPurchaseDtoOut reload(UUID purchaseId, UUID orderId, SupplierPurchaseStatus status) {
        return purchaseService.viewsForOrder(orderId).stream().filter(v -> v.purchase().getId().equals(purchaseId))
                .findFirst().map(v -> toDto(v, registrationsOf(List.of(v)))).orElseGet(() -> AdminSupplierPurchaseDtoOut
                        .builder().id(purchaseId).orderId(orderId).status(status.name()).build());
    }

    /**
     * Proyecta la compra con todo lo que hace falta para comprarla sin salir de la pantalla.
     *
     * <p>Las líneas llegan ya resueltas desde el servicio: {@code OrderItem} viene enriquecido por el
     * adaptador con el título chino, la variante y la URL de la ficha de 1688, pero es una colección
     * perezosa que hay que leer dentro de la transacción.
     */
    private AdminSupplierPurchaseDtoOut toDto(PurchaseView view, Map<UUID, PackOrderRegistrationEntity> registrations) {
        SupplierPurchaseEntity p = view.purchase();
        List<AdminSupplierPurchaseDtoOut.Line> lines = new ArrayList<>();
        for (int i = 0; i < view.lines().size(); i++) {
            OrderItem item = view.lines().get(i);
            lines.add(AdminSupplierPurchaseDtoOut.Line.builder().orderItemId(item.getId())
                    .title(item.getTitleSnapshot()).titleZh(item.getProductTitleZh()).variantName(item.getVariantName())
                    .variantNameZh(item.getVariantNameZh()).supplierSkuId(item.getSupplierSkuId())
                    .imageUrl(item.getVariantImageUrl() != null ? item.getVariantImageUrl() : item.getProductImageUrl())
                    .sourceUrl(item.getProductSourceUrl()).quantity(view.quantities().get(i)).build());
        }
        PackWarehouse warehouse = PackWarehouse.fromCode(p.getWarehouseCode());
        int parcels = Math.max(1, view.parcelsInOrder());
        String supplierName = view.supplierName();
        // Lo que el catálogo decía frente a lo que costó. Sin esto, el coste y el envío que el admin
        // teclea al comprar se guardaban y no los leía nadie.
        PurchaseEconomics economics = PurchaseEconomics.of(view.lines(), view.quantities(), p.getCostCnyCents(),
                p.getShippingCnyCents());
        String currency = view.orderCurrency();
        Buyer buyer = view.buyer();
        return AdminSupplierPurchaseDtoOut.builder().id(p.getId()).orderId(p.getOrderId())
                .orderNumber(view.orderNumber()).orderStatus(view.orderStatus())
                .buyerId(buyer == null ? null : buyer.id()).buyerName(buyer == null ? null : buyer.name())
                .buyerEmail(buyer == null ? null : buyer.email())
                .buyerPurchases(buyer == null ? null : buyer.purchasesInQueue()).status(p.getStatus().name())
                .supplierId(p.getSupplierId()).supplierName(supplierName).warehouseCode(p.getWarehouseCode())
                .warehouseAddress(warehouse.fullAddress(customerCode)).purchaseRef(p.getPurchaseRef())
                .costCny(fromCents(p.getCostCnyCents())).shippingCny(fromCents(p.getShippingCnyCents()))
                .expectedCostCnyFormatted(cny(economics.expectedCostCnyCents()))
                .costCnyFormatted(cny(p.getCostCnyCents())).shippingCnyFormatted(cny(p.getShippingCnyCents()))
                .realCostCnyFormatted(cny(economics.realCostCnyCents()))
                .costVarianceCnyFormatted(signed(economics.varianceCnyCents(), CNY)).overBudget(economics.overBudget())
                .expectedMarginFormatted(money(economics.expectedMarginCents(), currency))
                .realMarginFormatted(money(economics.realMarginCents(), currency))
                .realMarginPct(economics.realMarginPct()).purchasedAt(p.getPurchasedAt())
                .domesticTracking(p.getDomesticTracking()).domesticCarrier(p.getDomesticCarrier())
                .shippedAt(p.getShippedAt()).receivedAt(p.getReceivedAt()).packOrderNo(p.getPackOrderNo())
                .packServiceType(p.getPackServiceType()).packSubmittedAt(p.getPackSubmittedAt())
                .exportedAt(p.getExportedAt()).daysInWarehouse(daysInWarehouse(p.getReceivedAt()))
                .suggestedServiceType(PackServiceType.forIncomingParcels(parcels).name()).notes(p.getNotes())
                .createdAt(p.getCreatedAt()).items(lines)
                .yunfulfillment(registrations.containsKey(p.getOrderId())
                        ? toRegistrationDto(registrations.get(p.getOrderId()), view.orderNumber())
                        : null)
                .build();
    }

    /** Días que el bulto lleva en el almacén; a los 30 se destruye sin compensación. */
    private static Integer daysInWarehouse(Instant receivedAt) {
        return receivedAt == null ? null : (int) Duration.between(receivedAt, Instant.now()).toDays();
    }

    /** Importe en la divisa del pedido; null si no hay cantidad o no se sabe en qué moneda se cobró. */
    private String money(Long cents, String currency) {
        if (cents == null || currency == null) {
            return null;
        }
        return currencyRateService.formatDisplay(fromCents(cents), currency);
    }

    private String cny(Long cents) {
        return money(cents, CNY);
    }

    /**
     * Como {@link #money}, pero deja ver el signo del desvío.
     *
     * <p>El formato de moneda escribe los negativos con paréntesis o con el signo pegado según el
     * idioma, y aquí lo que importa de un vistazo es si se pagó de más o de menos.
     */
    private String signed(Long cents, String currency) {
        if (cents == null) {
            return null;
        }
        String text = money(Math.abs(cents), currency);
        return text == null ? null : (cents < 0 ? "−" : "+") + text;
    }

    /** El dinero se guarda en céntimos para no arrastrar errores de coma flotante. */
    private static Long toCents(BigDecimal amount) {
        return amount == null ? null : amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static BigDecimal fromCents(Long cents) {
        return cents == null ? null : BigDecimal.valueOf(cents).movePointLeft(2);
    }
}
