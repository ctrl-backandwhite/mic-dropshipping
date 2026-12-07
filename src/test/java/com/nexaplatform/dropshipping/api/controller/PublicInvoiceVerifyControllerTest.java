package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.api.dto.out.InvoiceVerifyDtoOut;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PublicInvoiceVerifyControllerTest {

    @Mock
    OrderRepository orderRepository;
    @InjectMocks
    PublicInvoiceVerifyController controller;

    @Test
    void verify_returnsValidForExistingOrder() {
        Order o = Order.builder().orderNumber("NX-100").status(OrderStatus.PAID).placedAt(Instant.now()).build();
        when(orderRepository.findByOrderNumber("NX-100")).thenReturn(Optional.of(o));

        ResponseEntity<InvoiceVerifyDtoOut> resp = controller.verify("NX-100");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().isValid()).isTrue();
        assertThat(resp.getBody().getOrderNumber()).isEqualTo("NX-100");
        assertThat(resp.getBody().getStatus()).isEqualTo("PAID");
        assertThat(resp.getBody().getInvoiceStatus()).isEqualTo("PAID");
        assertThat(resp.getBody().getVoidedAt()).isNull();
    }

    @Test
    void verify_aCancelledOrderKeepsItsInvoiceButVoided() {
        Instant cancelada = Instant.parse("2026-11-19T10:00:00Z");
        Order o = Order.builder().orderNumber("NX-101").status(OrderStatus.CANCELLED).placedAt(Instant.now())
                .cancelledAt(cancelada).build();
        when(orderRepository.findByOrderNumber("NX-101")).thenReturn(Optional.of(o));

        InvoiceVerifyDtoOut body = controller.verify("NX-101").getBody();

        assertThat(body.isValid()).isTrue();
        assertThat(body.getStatus()).isEqualTo("CANCELLED");
        assertThat(body.getInvoiceStatus()).isEqualTo("CANCELLED");
        assertThat(body.getVoidedAt()).isEqualTo(cancelada);
    }

    @Test
    void verify_aRefundedOrderIsReportedAsRefunded() {
        Order o = Order.builder().orderNumber("NX-102").status(OrderStatus.REFUNDED).placedAt(Instant.now()).build();
        when(orderRepository.findByOrderNumber("NX-102")).thenReturn(Optional.of(o));

        assertThat(controller.verify("NX-102").getBody().getInvoiceStatus()).isEqualTo("REFUNDED");
    }

    @Test
    void verify_anUnpaidOrderIsPendingAndAForwardedOneIsPaid() {
        Order pendiente = Order.builder().orderNumber("NX-103").status(OrderStatus.AWAITING_PAYMENT).build();
        Order enviado = Order.builder().orderNumber("NX-104").status(OrderStatus.FORWARDED).build();
        when(orderRepository.findByOrderNumber("NX-103")).thenReturn(Optional.of(pendiente));
        when(orderRepository.findByOrderNumber("NX-104")).thenReturn(Optional.of(enviado));

        assertThat(controller.verify("NX-103").getBody().getInvoiceStatus()).isEqualTo("PENDING");
        assertThat(controller.verify("NX-104").getBody().getInvoiceStatus()).isEqualTo("PAID");
    }

    @Test
    void verify_returns404WhenNotFound() {
        when(orderRepository.findByOrderNumber("NX-UNKNOWN")).thenReturn(Optional.empty());

        ResponseEntity<InvoiceVerifyDtoOut> resp = controller.verify("NX-UNKNOWN");

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().isValid()).isFalse();
    }
}
