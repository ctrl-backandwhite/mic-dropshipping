package com.nx036.dropshipping.orders.api.controller;

import com.nx036.dropshipping.orders.api.MeOrderApi;
import com.nx036.dropshipping.orders.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.orders.api.dto.out.MeOrderDetailDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.MeOrderPageDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.MeOrderRowDtoOut;
import com.nx036.dropshipping.orders.api.mapper.AdminOrderMapper;
import com.nx036.dropshipping.orders.api.mapper.MeOrderDtoMapper;
import com.nx036.dropshipping.orders.application.port.OrderCompanions;
import com.nx036.dropshipping.orders.application.port.SupplierPurchases;
import com.nx036.dropshipping.orders.application.service.OrderChargeService;
import com.nx036.dropshipping.orders.application.usecase.OrderUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethod;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.PaymentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.PaymentJpaRepositoryAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Authenticated user's orders controller. Pure implementation of {@link MeOrderApi}:
 * injects the use case and DtoMappers; no business logic and no manual mapping.
 */
@RestController
@RequestMapping("/api/me/orders")
@RequiredArgsConstructor
public class MeOrderController implements MeOrderApi {

    private final OrderUseCase orderUseCase;
    private final MeOrderDtoMapper meOrderDtoMapper;
    private final AdminOrderMapper adminOrderMapper;
    private final PaymentJpaRepositoryAdapter paymentRepository;
    private final SupplierPurchases supplierPurchases;
    private final OrderChargeService orderChargeService;
    /** Con qué pedidos viaja uno. Sin ese servicio, cada pedido viaja solo. */
    private OrderCompanions companions = OrderCompanions.NONE;

    @Autowired(required = false)
    void setCompanions(OrderCompanions companions) {
        this.companions = companions;
    }

    @Override
    public ResponseEntity<MeOrderDetailDtoOut> checkout(Authentication auth, MeCheckoutDtoIn req, String idem) {
        UUID userId = UUID.fromString(auth.getName());
        return new ResponseEntity<>(meOrderDtoMapper.toDetailDtoOut(orderUseCase.checkout(userId, req, idem)),
                HttpStatus.CREATED);
    }

    @Override
    public ResponseEntity<List<MeOrderRowDtoOut>> list(Authentication auth) {
        UUID userId = UUID.fromString(auth.getName());
        return ResponseEntity.ok(rowsOf(orderUseCase.listMyOrders(userId)));
    }

    /** Tope de {@code size}: una página de «Mis pedidos» no puede volver a ser la lista entera. */
    static final int MAX_PAGE_SIZE = 100;

    @Override
    public ResponseEntity<MeOrderPageDtoOut> page(Authentication auth, int page, int size, String status, String q,
            String from, String to, Integer year, Integer month, Integer day, String tz) {
        UUID userId = UUID.fromString(auth.getName());
        int currentPage = Math.max(0, page);
        int pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        OrderUseCase.AdminOrderDateFilter dates = new OrderUseCase.AdminOrderDateFilter(parseDate(from), parseDate(to),
                year, month, day);
        OrderUseCase.MyOrderPage p = orderUseCase.pageMyOrders(userId, status, q, dates, parseZone(tz), currentPage,
                pageSize);
        int totalPages = (int) ((p.total() + pageSize - 1) / pageSize);
        return ResponseEntity
                .ok(new MeOrderPageDtoOut(rowsOf(p.items()), currentPage, pageSize, p.total(), totalPages, p.years()));
    }

    /** Fecha ISO {@code yyyy-MM-dd}; en blanco o malformada no acota (se ignora, no es un 400), como en el panel. */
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

    /** Zona IANA de quien mira; ausente o desconocida = UTC, que es como filtra el panel. */
    private static ZoneId parseZone(String tz) {
        if (tz == null || tz.isBlank()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(tz.trim());
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    /**
     * Las filas tal como las ve el comprador. Se calcula SOLO para los pedidos que se devuelven: con la
     * página, el método de pago y «¿se puede cancelar?» se consultan para 50 pedidos, no para todos.
     */
    private List<MeOrderRowDtoOut> rowsOf(List<Order> orders) {
        List<MeOrderRowDtoOut> rows = adminOrderMapper.toMeRows(orders);
        // El total de la fila se formatea en la moneda activa EXACTAMENTE como en el detalle (mismo
        // método del mapper), para que lista y detalle muestren el mismo importe. toMeRows preserva el orden.
        // De una sola consulta: qué pedidos tienen ya género comprado en 1688. Uno por uno serían tantas
        // consultas como pedidos en pantalla.
        Set<UUID> withGoodsPurchased = supplierPurchases
                .ordersAlreadyBought(orders.stream().map(Order::getId).toList());
        Map<UUID, List<PaymentEntity>> charges = paymentRepository
                .findByOrderIdInOrderByCreatedAtDesc(orders.stream().map(Order::getId).toList()).stream()
                .collect(Collectors.groupingBy(PaymentEntity::getOrderId));
        List<MeOrderRowDtoOut> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Order order = orders.get(i);
            List<PaymentEntity> itsOwnOnes = charges.getOrDefault(order.getId(), List.of());
            out.add(rows.get(i).toBuilder().totalFormatted(meOrderDtoMapper.formatOrderTotal(order, itsOwnOnes))
                    .paymentMethod(resolvePaymentMethod(itsOwnOnes)) // para el botón de cancelar de la lista
                    .cancellable(order.getStatus() == OrderStatus.PAID && !withGoodsPurchased.contains(order.getId()))
                    .build());
        }
        return out;
    }

    @Override
    public ResponseEntity<MeOrderDetailDtoOut> detail(Authentication auth, UUID id, String lang) {
        UUID userId = UUID.fromString(auth.getName());
        return ResponseEntity.ok(withPaymentMethod(
                meOrderDtoMapper.toDetailDtoOut(orderUseCase.getMyOrderDetail(userId, id, lang)), id));
    }

    @Override
    public ResponseEntity<MeOrderDetailDtoOut> cancel(Authentication auth, UUID id, String lang) {
        UUID userId = UUID.fromString(auth.getName());
        orderUseCase.cancelMyOrder(userId, id);
        return ResponseEntity.ok(withPaymentMethod(
                meOrderDtoMapper.toDetailDtoOut(orderUseCase.getMyOrderDetail(userId, id, lang)), id));
    }

    /**
     * Añade al detalle el método de pago ORIGINAL (CARD/PAYPAL/USDT) del pago satisfactorio; si no hubo
     * pago externo (se pagó con saldo), es WALLET. El front lo usa para decidir a dónde ofrecer el reembolso.
     */
    private MeOrderDetailDtoOut withPaymentMethod(MeOrderDetailDtoOut dto, UUID orderId) {
        // «Cancelable» NO se deduce del estado: un pedido PAGADO deja de serlo en cuanto se compra el
        // género en 1688, y esa compra avanza en su propio tablero sin mover el estado del pedido. La
        // regla que manda es la de OrderUseCaseImpl.cancelMyOrder; esto solo la publica para que la
        // pantalla no ofrezca un botón que el servidor va a rechazar.
        boolean cancelable = OrderStatus.PAID.name().equals(dto.getStatus()) && !supplierPurchases.anyBought(orderId);
        OrderStatus status = dto.getStatus() == null ? null : OrderStatus.valueOf(dto.getStatus());
        boolean invoiceAvailable = orderChargeService.invoiceAvailable(orderId, status);
        return dto.toBuilder()
                .paymentMethod(resolvePaymentMethod(paymentRepository.findByOrderIdOrderByCreatedAtDesc(orderId)))
                .cancellable(cancelable).invoiceAvailable(invoiceAvailable)
                .sourcingStage(supplierPurchases.buyerStageOf(orderId).orElse(null))
                .travelsWith(companions.of(orderId).orderNumbers()).build();
    }

    /**
     * Método de pago ORIGINAL (CARD/PAYPAL/USDT) del pago cobrado; WALLET si no hubo pago externo. Cuenta
     * también el ya REEMBOLSADO: es el mismo cobro, devuelto, y sigue diciendo con qué se pagó.
     */
    private String resolvePaymentMethod(List<PaymentEntity> charges) {
        return charges.stream()
                .filter(p -> p.getStatus() == PaymentStatus.SUCCEEDED || p.getStatus() == PaymentStatus.REFUNDED)
                .map(PaymentEntity::getMethod).filter(Objects::nonNull).map(PaymentMethod::name).findFirst()
                .orElse("WALLET");
    }
}
