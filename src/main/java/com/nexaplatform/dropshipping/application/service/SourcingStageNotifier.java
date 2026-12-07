package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.NotificationUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.SourcingStage;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderStageNoticeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Avisa al comprador de que su pedido va camino del almacén o ha llegado a él: <b>un aviso por (pedido,
 * etapa)</b>, por correo y por el buzón de la aplicación (que además sale como push).
 *
 * <p>La etapa del pedido es la de su compra más atrasada: con dos proveedores, no se avisa de que
 * «va camino» hasta que el último ha enviado. La idempotencia está en la base ({@code order_stage_notice},
 * clave primaria {@code (order_id, stage)}) porque marcar «enviado» o «recibido» se puede repetir y hay
 * dos réplicas. La etapa se RESERVA antes de avisar: si un canal falla no se reintenta, es preferible
 * perder un aviso a mandar dos.
 *
 * <p>Nunca lanza: lo llama el panel justo después de guardar el cambio de la compra, y un fallo del aviso
 * no puede deshacer ni romper lo que el admin acaba de hacer.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SourcingStageNotifier {

    /** Un pedido que ya salió de nuestro almacén (o murió) no tiene sentido anunciarlo «camino del almacén». */
    private static final Set<OrderStatus> SIN_AVISO = EnumSet.of(OrderStatus.SHIPPED, OrderStatus.DELIVERED,
            OrderStatus.CANCELLED, OrderStatus.REFUNDED);

    private final SupplierPurchaseService purchaseService;
    private final OrderStageNoticeRepository notices;
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final OrderEmailService orderEmailService;
    private final NotificationUseCase notificationUseCase;
    private final TransactionTemplate transactionTemplate;

    /**
     * @return {@code true} si este pedido acaba de reservar el aviso de su etapa y se ha intentado enviarlo
     */
    public boolean avisaSiAvanza(UUID orderId) {
        try {
            // Transacción propia y no @Transactional en el método: el fallo (incluido el del commit) se
            // captura aquí y no sube al controlador del panel.
            return Boolean.TRUE.equals(transactionTemplate.execute(status -> avisa(orderId)));
        } catch (RuntimeException e) {
            log.warn("No se pudo avisar de la etapa del pedido {}: {}", orderId, e.getMessage());
            return false;
        }
    }

    private boolean avisa(UUID orderId) {
        if (orderId == null) {
            return false;
        }
        Optional<SourcingStage> stage = purchaseService.sourcingStageOf(orderId);
        if (stage.isEmpty() || !stage.get().avisaAlComprador()) {
            return false;
        }
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getUserId() == null || SIN_AVISO.contains(order.getStatus())) {
            return false;
        }
        if (notices.reserve(orderId, stage.get().name()) == 0) {
            return false;
        }
        User user = userRepository.getById(order.getUserId());
        if (user == null) {
            return false;
        }
        try {
            orderEmailService.sourcingStage(order, user.getEmail(), user.getLanguage(), stage.get());
        } catch (RuntimeException e) {
            log.warn("No se pudo mandar el correo de {} del pedido {}: {}", stage.get(), order.getOrderNumber(),
                    e.getMessage());
        }
        try {
            notificationUseCase.orderSourcingStage(order.getUserId(), order.getId(), order.getOrderNumber(),
                    stage.get(), user.getLanguage());
        } catch (RuntimeException e) {
            log.warn("No se pudo dejar el aviso {} del pedido {} en el buzón: {}", stage.get().eventType(),
                    order.getOrderNumber(), e.getMessage());
        }
        return true;
    }
}
