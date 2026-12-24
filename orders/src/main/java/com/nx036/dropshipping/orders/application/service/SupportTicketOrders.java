package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.messaging.application.port.TicketOrders;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@RequiredArgsConstructor
class SupportTicketOrders implements TicketOrders {

    private final OrderRepository orders;

    @Override
    public boolean belongsTo(UUID orderId, UUID userId) {
        return orders.existsByIdAndUserId(orderId, userId);
    }
}
