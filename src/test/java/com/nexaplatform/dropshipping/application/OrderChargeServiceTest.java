package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.OrderChargeService;
import com.nexaplatform.dropshipping.application.usecase.WalletUseCase;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.PaymentStatus;
import com.nexaplatform.dropshipping.domain.model.Payment;
import com.nexaplatform.dropshipping.domain.model.WalletTransaction;
import com.nexaplatform.dropshipping.domain.repository.PaymentRepository;
import com.nexaplatform.dropshipping.domain.repository.WalletTransactionRepository;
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

    private static Payment pago(String provider, PaymentStatus status, Instant updatedAt) {
        return Payment.builder().provider(provider).status(status).updatedAt(updatedAt).build();
    }

    @Test
    void unCanceladoSinCobroNoTieneFactura() {
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER)).thenReturn(
                List.of(pago("stripe", PaymentStatus.PENDING, null), pago("stripe", PaymentStatus.FAILED, null)));
        when(walletTransactionRepository.findByIdempotencyKey(WalletUseCase.claveDeCargoDePedido(ORDER)))
                .thenReturn(Optional.empty());

        assertThat(service.invoiceAvailable(ORDER, OrderStatus.CANCELLED)).isFalse();
        assertThat(service.invoiceAvailable(ORDER, OrderStatus.REFUNDED)).isFalse();
    }

    @Test
    void unCanceladoCobradoConTarjetaConservaLaFacturaYSuDestinoEsLaTarjeta() {
        Instant reembolso = Instant.parse("2026-11-19T10:00:00Z");
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER))
                .thenReturn(List.of(pago("stripe", PaymentStatus.REFUNDED, reembolso)));

        assertThat(service.invoiceAvailable(ORDER, OrderStatus.CANCELLED)).isTrue();
        OrderChargeService.Charge cobro = service.findCharge(ORDER).orElseThrow();
        assertThat(cobro.refundDestination()).isEqualTo("CARD");
        assertThat(cobro.refundedAt()).isEqualTo(reembolso);
    }

    @Test
    void paypalVuelveAPaypal() {
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER))
                .thenReturn(List.of(pago("paypal", PaymentStatus.SUCCEEDED, null)));

        assertThat(service.findCharge(ORDER).orElseThrow().refundDestination()).isEqualTo("PAYPAL");
    }

    @Test
    void unPagoConSaldoDesdePagarElPedidoVuelveALaBilletera() {
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER))
                .thenReturn(List.of(pago("wallet", PaymentStatus.SUCCEEDED, null)));

        assertThat(service.findCharge(ORDER).orElseThrow().refundDestination()).isEqualTo("WALLET");
    }

    @Test
    void elCheckoutConBilleteraNoDejaPagoPeroSiElCargoEnElLibro() {
        // OrderUseCaseImpl.checkout con método WALLET cobra el saldo en el acto sin crear fila en payment.
        when(paymentRepository.findByOrderIdOrderByCreatedAtDesc(ORDER)).thenReturn(List.of());
        when(walletTransactionRepository.findByIdempotencyKey(WalletUseCase.claveDeCargoDePedido(ORDER)))
                .thenReturn(Optional.of(WalletTransaction.builder().kind("PAYMENT").build()));

        assertThat(service.invoiceAvailable(ORDER, OrderStatus.CANCELLED)).isTrue();
        assertThat(service.findCharge(ORDER).orElseThrow().refundDestination()).isEqualTo("WALLET");
    }

    @Test
    void losEstadosCobradosTienenFacturaSinConsultarNada() {
        for (OrderStatus estado : List.of(OrderStatus.PAID, OrderStatus.FORWARDED, OrderStatus.SHIPPED,
                OrderStatus.DELIVERED)) {
            assertThat(service.invoiceAvailable(ORDER, estado)).isTrue();
        }
        verifyNoInteractions(paymentRepository, walletTransactionRepository);
    }

    @Test
    void unPedidoSinCobrarNoTieneFacturaAunqueNoEsteCancelado() {
        assertThat(service.invoiceAvailable(ORDER, OrderStatus.PENDING)).isFalse();
        assertThat(service.invoiceAvailable(ORDER, OrderStatus.AWAITING_PAYMENT)).isFalse();
        assertThat(service.invoiceAvailable(ORDER, null)).isFalse();
        verifyNoInteractions(paymentRepository, walletTransactionRepository);
    }
}
