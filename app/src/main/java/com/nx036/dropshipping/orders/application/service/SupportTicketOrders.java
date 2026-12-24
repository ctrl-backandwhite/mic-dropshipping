package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.infrastructure.persistence.repository.OrderRepository;
import com.nx036.dropshipping.messaging.application.port.TicketOrders;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@RequiredArgsConstructor
class SupportTicketOrders implements TicketOrders {

    private final OrderRepository orders;

    @Override
    public boolean exists(UUID orderId) {
        return orders.existsById(orderId);
    }
}
