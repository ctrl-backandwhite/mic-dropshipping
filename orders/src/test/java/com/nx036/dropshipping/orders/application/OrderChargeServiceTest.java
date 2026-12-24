package com.nx036.dropshipping.orders.application;

import com.nx036.dropshipping.orders.application.service.OrderChargeService;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.orders.domain.model.WalletTransaction;
import com.nx036.dropshipping.orders.domain.repository.PaymentRepository;
import com.nx036.dropshipping.orders.domain.repository.WalletTransactionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * «Solo hay factura si el pedido se llegó a cobrar». La señal es el dinero (un pago SUCCEEDED/REFUNDED o el
 * cargo en el libro de la billetera), no el estado: un pedido cancelado ya no dice si hubo cobro.
 */
@ExtendWith(MockitoExtension.class)
class OrderChargeServiceTest {

    private static final UUID ORDER = UUID.randomUUID();

    @Mock
    PaymentRepository paymentRepository;
    @Mock
    WalletTransactionRepository walletTransactionRepository;
    @InjectMocks
    OrderChargeService service;

    private static Payment payment(String provider, PaymentStatus status, Instant updatedAt) {
        return Payment.builder().provider(provider).status(status).updatedAt(updatedAt).build();
    }

    @Test
    void aCancelledUnchargedOrderHasNoInvoice() {
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER)).thenReturn(
                List.of(payment("stripe", PaymentStatus.PENDING, null), payment("stripe", PaymentStatus.FAILED, null)));
        when(walletTransactionRepository.findByIdempotencyKey(WalletUseCase.orderChargeKey(ORDER)))
                .thenReturn(Optional.empty());

        assertThat(service.invoiceAvailable(ORDER, OrderStatus.CANCELLED)).isFalse();
        assertThat(service.invoiceAvailable(ORDER, OrderStatus.REFUNDED)).isFalse();
    }

    @Test
    void aCancelledCardPaidOrderKeepsTheInvoiceAndRefundsToTheCard() {
        Instant refund = Instant.parse("2026-11-19T10:00:00Z");
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER))
                .thenReturn(List.of(payment("stripe", PaymentStatus.REFUNDED, refund)));

        assertThat(service.invoiceAvailable(ORDER, OrderStatus.CANCELLED)).isTrue();
        OrderChargeService.Charge charge = service.findCharge(ORDER).orElseThrow();
        assertThat(charge.refundDestination()).isEqualTo("CARD");
        assertThat(charge.refundedAt()).isEqualTo(refund);
    }

    @Test
    void paypalGoesBackToPaypal() {
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER))
                .thenReturn(List.of(payment("paypal", PaymentStatus.SUCCEEDED, null)));

        assertThat(service.findCharge(ORDER).orElseThrow().refundDestination()).isEqualTo("PAYPAL");
    }

    @Test
    void aBalancePaymentFromPayOrderGoesBackToTheWallet() {
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER))
                .thenReturn(List.of(payment("wallet", PaymentStatus.SUCCEEDED, null)));

        assertThat(service.findCharge(ORDER).orElseThrow().refundDestination()).isEqualTo("WALLET");
    }

    @Test
    void walletCheckoutLeavesNoPaymentButDoesLeaveTheLedgerCharge() {
        // OrderUseCaseImpl.checkout con método WALLET cobra el saldo en el acto sin crear fila en payment.
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER)).thenReturn(List.of());
        when(walletTransactionRepository.findByIdempotencyKey(WalletUseCase.orderChargeKey(ORDER)))
                .thenReturn(Optional.of(WalletTransaction.builder().kind("PAYMENT").build()));

        assertThat(service.invoiceAvailable(ORDER, OrderStatus.CANCELLED)).isTrue();
        assertThat(service.findCharge(ORDER).orElseThrow().refundDestination()).isEqualTo("WALLET");
    }

    @Test
    void chargedStatusesHaveAnInvoiceWithoutQueryingAnything() {
        for (OrderStatus status : List.of(OrderStatus.PAID, OrderStatus.FORWARDED, OrderStatus.SHIPPED,
                OrderStatus.DELIVERED)) {
            assertThat(service.invoiceAvailable(ORDER, status)).isTrue();
        }
        verifyNoInteractions(paymentRepository, walletTransactionRepository);
    }

    @Test
    void anUnchargedOrderHasNoInvoiceEvenIfNotCancelled() {
        assertThat(service.invoiceAvailable(ORDER, OrderStatus.PENDING)).isFalse();
        assertThat(service.invoiceAvailable(ORDER, OrderStatus.AWAITING_PAYMENT)).isFalse();
        assertThat(service.invoiceAvailable(ORDER, null)).isFalse();
        verifyNoInteractions(paymentRepository, walletTransactionRepository);
    }
}
