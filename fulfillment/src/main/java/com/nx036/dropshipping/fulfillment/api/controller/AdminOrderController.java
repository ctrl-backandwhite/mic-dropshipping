package com.nx036.dropshipping.fulfillment.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.api.exception.ErrorMessages;
import com.nx036.dropshipping.common.application.service.PageSizeLimit;
import com.nx036.dropshipping.common.domain.enums.ReportMessage;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.fulfillment.api.AdminOrderApi;
import com.nx036.dropshipping.fulfillment.application.service.AdminOrderChannelService;
import com.nx036.dropshipping.orders.api.controller.ShippingQuoteController;
import com.nx036.dropshipping.orders.api.dto.in.AdminCreateOrderDtoIn;
import com.nx036.dropshipping.orders.api.dto.in.AdminImportOrdersDtoIn;
import com.nx036.dropshipping.orders.api.dto.out.AdminImportResultDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.AdminOrderDetailDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.AdminOrderRowDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.AdminOrderShipmentDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.PartnerOrderDtoOut;
import com.nx036.dropshipping.orders.api.mapper.AdminOrderMapper;
import com.nx036.dropshipping.orders.api.mapper.PartnerOrderDtoMapper;
import com.nx036.dropshipping.orders.application.service.OrderChargeService;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderIndexer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Admin orders controller. Pure implementation of {@link AdminOrderApi}: injects the
 * use case and the DtoMappers; no business logic and no manual field mapping — it only
 * paginates the enriched models and projects them to the transport DtoOut.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/orders")
@RequiredArgsConstructor
public class AdminOrderController implements AdminOrderApi {

    private static final Pattern SHIPMENT_NUMBER = Pattern.compile("^(NX-\\d+-\\d+)-\\d+$", Pattern.CASE_INSENSITIVE);

    private final OrderUseCase orderUseCase;
    private final AdminOrderMapper adminOrderMapper;
    private final PartnerOrderDtoMapper partnerOrderDtoMapper;
    private final OrderIndexer orderIndexer;
    /** El canal de cada pedido, calculado con la misma función que cotiza y emite. */
    private final AdminOrderChannelService orderChannel;
    /** Si el pedido se llegó a cobrar: sin cobro no hay factura. */
    private final OrderChargeService orderChargeService;

    @Override
    public ResponseEntity<PageResponse<AdminOrderRowDtoOut>> list(String status, String q, String from, String to,
            Integer year, Integer month, Integer day, Boolean canalProblema, int page, int size) {
        OrderUseCase.AdminOrderDateFilter dates = new OrderUseCase.AdminOrderDateFilter(parseDate(from), parseDate(to),
                year, month, day);
        String query = withoutShipmentNumber(q);
        // Ausente = no filtres; true = solo los pedidos con el canal sin anotar o no admisible; false = solo
        // los que sí lo tienen en regla. Los dos últimos se resuelven en el servidor.
        OrderUseCase.OrderPage p = canalProblema == null
                ? orderUseCase.pageAdminOrders(status, query, dates, page, PageSizeLimit.clamp(size))
                : orderUseCase.pageAdminOrders(status, query, dates,
                        order -> orderChannel.hasChannelProblem(order) == canalProblema, page,
                        PageSizeLimit.clamp(size));
        List<AdminOrderRowDtoOut> items = withItsChannel(p.items(), adminOrderMapper.toRows(p.items()));
        PageRequest pageable = PageRequest.of(Math.max(0, p.page()), Math.max(1, p.size()));
        return ResponseEntity.ok(PageResponse.from(new PageImpl<>(items, pageable, p.total())));
    }

    /** «NX-…-…-2» es el envío 2 de un pedido: se busca el pedido, que es lo que está en el índice. */
    private static String withoutShipmentNumber(String q) {
        return q == null ? null : SHIPMENT_NUMBER.matcher(q.trim()).replaceFirst("$1");
    }

    /** Fecha ISO {@code yyyy-MM-dd} del filtro; en blanco o malformada no acota (se ignora, no es un 400). */
    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Reindexa todas las órdenes en OpenSearch (botón "Reindexar" del admin). */
    @PostMapping("/reindex")
    public ResponseEntity<Map<String, Object>> reindex() {
        return ResponseEntity.ok(Map.of("indexed", orderIndexer.reindexAll()));
    }

    /** Cada fila del listado con el indicador de si su canal saldría hoy y, si son varios, sus envíos. */
    private List<AdminOrderRowDtoOut> withItsChannel(List<Order> orders, List<AdminOrderRowDtoOut> rows) {
        List<AdminOrderRowDtoOut> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            AdminOrderChannelService.OrderChannel channel = orderChannel.de(orders.get(i));
            out.add(rows.get(i).toBuilder().canalAdmisible(channel.admissible()).canalMotivo(channel.reason())
                    .shipments(severalOnly(shipmentsOf(orderChannel.parcelsOf(orders.get(i))))).build());
        }
        return out;
    }

    @Override
    public ResponseEntity<AdminOrderDetailDtoOut> detail(UUID id, String lang) {
        Order order = orderUseCase.getAdminOrderDetail(id, lang);
        AdminOrderChannelService.OrderChannel channel = orderChannel.de(order);
        // El reparto se calcula sobre el pedido tal cual se guardó: la ficha junta las líneas del mismo producto, y con
        // variantes de distinto peso el envío previsto no sería el que se emite.
        Order stored = orderUseCase.getStoredOrder(id, lang);
        return ResponseEntity.ok(adminOrderMapper.toDetail(order).toBuilder()
                .shippingCarrierName(order.getShippingCarrier() == null
                        ? null
                        : ShippingQuoteController.CarrierName.visibleOf(order.getShippingCarrier()))
                .shippingLineType(channel.lineType()).canalAdmisible(channel.admissible()).canalMotivo(channel.reason())
                .canalDetalle(channel.detail()).shipments(shipmentsOf(orderChannel.parcelsOf(stored)))
                .splitReason(orderChannel.splitReasonOf(stored).map(Enum::name).orElse(null))
                .invoiceAvailable(orderChargeService.invoiceAvailable(id, order.getStatus())).build());
    }

    private static List<AdminOrderShipmentDtoOut> severalOnly(List<AdminOrderShipmentDtoOut> shipments) {
        return shipments.size() > 1 ? shipments : List.of();
    }

    private static List<AdminOrderShipmentDtoOut> shipmentsOf(List<AdminOrderChannelService.OrderParcel> parcels) {
        return parcels
                .stream().map(
                        b -> AdminOrderShipmentDtoOut.builder().sequenceNo(b.sequenceNo()).carrier(b.carrier())
                                .productCode(b.productCode()).trackingNumber(b.trackingNumber())
                                .waybillNumber(b.waybillNumber()).status(b.status()).weightGrams(b.weightGrams())
                                .declaredValueCents(b.declaredValueCents()).coincideConElCanal(b.matchesChannel())
                                .planned(b.planned()).items(
                                        b.items().stream()
                                                .map(i -> new AdminOrderShipmentDtoOut.ShipmentItem(i.title(),
                                                        i.variantName(), i.imageUrl(), i.quantity()))
                                                .toList())
                                .build())
                .toList();
    }

    @Override
    public ResponseEntity<AdminOrderRowDtoOut> forward(UUID id) {
        return ResponseEntity.ok(adminOrderMapper.toRow(orderUseCase.forwardOrder(id)));
    }

    @Override
    public ResponseEntity<AdminOrderRowDtoOut> ship(UUID id) {
        return ResponseEntity.ok(adminOrderMapper.toRow(orderUseCase.shipOrder(id)));
    }

    @Override
    public ResponseEntity<AdminOrderRowDtoOut> deliver(UUID id) {
        return ResponseEntity.ok(adminOrderMapper.toRow(orderUseCase.deliverOrder(id)));
    }

    @Override
    public ResponseEntity<AdminOrderRowDtoOut> cancel(UUID id) {
        return ResponseEntity.ok(adminOrderMapper.toRow(orderUseCase.cancelOrder(id)));
    }

    @Override
    public ResponseEntity<AdminOrderRowDtoOut> refund(UUID id) {
        return ResponseEntity.ok(adminOrderMapper.toRow(orderUseCase.refundOrder(id)));
    }

    @Override
    public ResponseEntity<PartnerOrderDtoOut> createDemo() {
        return new ResponseEntity<>(partnerOrderDtoMapper.toDtoOut(orderUseCase.createDemoOrder()), HttpStatus.CREATED);
    }

    @Override
    public ResponseEntity<AdminOrderRowDtoOut> create(AdminCreateOrderDtoIn body) {
        Order order = orderUseCase.createManualOrder(body.customerEmail(), body.toCreateOrderRequest());
        return new ResponseEntity<>(adminOrderMapper.toRow(order), HttpStatus.CREATED);
    }

    @Override
    public ResponseEntity<AdminImportResultDtoOut> importOrders(AdminImportOrdersDtoIn body) {
        List<String> created = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int idx = 0;
        for (AdminCreateOrderDtoIn row : body.orders()) {
            idx++;
            try {
                Order order = orderUseCase.createManualOrder(row.customerEmail(), row.toCreateOrderRequest());
                created.add(order.getOrderNumber());
            } catch (RuntimeException ex) {
                // Per-row isolation: a bad row must not abort the batch (DROP-690).
                log.warn("Order import: row {} failed: {}", idx, ex.getMessage());
                errors.add(ReportMessage.ROW_FAILED.of(LocaleHolder.get(), idx, ErrorMessages.humanize(ex)));
            }
        }
        return ResponseEntity.ok(new AdminImportResultDtoOut(created.size(), errors.size(), created, errors));
    }

    @Override
    public ResponseEntity<Map<String, Object>> bulkForward(List<UUID> ids) {
        return bulkApply(ids, orderUseCase::forwardOrder);
    }

    @Override
    public ResponseEntity<Map<String, Object>> bulkShip(List<UUID> ids) {
        return bulkApply(ids, orderUseCase::shipOrder);
    }

    @Override
    public ResponseEntity<Map<String, Object>> bulkDeliver(List<UUID> ids) {
        return bulkApply(ids, orderUseCase::deliverOrder);
    }

    @Override
    public ResponseEntity<Map<String, Object>> bulkCancel(List<UUID> ids) {
        return bulkApply(ids, orderUseCase::cancelOrder);
    }

    @Override
    public ResponseEntity<Map<String, Object>> bulkRefund(List<UUID> ids) {
        return bulkApply(ids, orderUseCase::refundOrder);
    }

    /**
     * Applies a single-order transition to every id, isolating failures per id. An invalid
     * transition for an order's current state surfaces as that id's error, never aborting the batch.
     */
    private ResponseEntity<Map<String, Object>> bulkApply(List<UUID> ids, Consumer<UUID> action) {
        int succeeded = 0;
        List<String> errors = new ArrayList<>();
        for (UUID id : ids) {
            try {
                action.accept(id);
                succeeded++;
            } catch (RuntimeException ex) {
                errors.add(id + ": " + ErrorMessages.humanize(ex));
            }
        }
        return ResponseEntity.ok(Map.of("succeeded", succeeded, "failed", errors.size(), "errors", errors));
    }
}
