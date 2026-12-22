package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.WalletUseCase;
import com.nexaplatform.dropshipping.domain.enums.InvoiceStatus;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.PaymentStatus;
import com.nexaplatform.dropshipping.domain.model.Payment;
import com.nexaplatform.dropshipping.domain.repository.PaymentRepository;
import com.nexaplatform.dropshipping.domain.repository.WalletTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Responde, con certeza, a «¿se llegó a cobrar este pedido?». Hace falta porque un pedido CANCELADO o
 * REFUNDED ya no dice por su estado si hubo cobro, y la factura solo existe si lo hubo.
 *
 * <p>La señal es el DINERO, no el estado: un pago de pedido en {@code SUCCEEDED} o {@code REFUNDED}
 * (tarjeta/PayPal, y también el pago con saldo desde «pagar un pedido existente»), o el apunte de cargo
 * en el libro de la billetera con la clave {@link WalletUseCase#claveDeCargoDePedido}. Esta segunda hace
 * falta porque el checkout con método WALLET cobra el saldo en el acto SIN crear ninguna fila en
 * {@code payment}.
 *
 * <p>Transaccional a propósito: lo llaman controladores, fuera de cualquier transacción, y el pago se
 * convierte a dominio tocando su usuario, que es LAZY. Sin sesión abierta eso es una
 * {@code LazyInitializationException}: el pedido se cancelaba y se reembolsaba, y la respuesta era un 500.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrderChargeService {

    private final PaymentRepository paymentRepository;
    private final WalletTransactionRepository walletTransactionRepository;

    /**
     * Lo que se sabe de un cobro: a dónde vuelve el dinero ({@code CARD}, {@code PAYPAL} o
     * {@code WALLET}, igual que decide la devolución) y cuándo se reembolsó el pago, si consta.
     */
    public record Charge(String refundDestination, Instant refundedAt) {
    }

    /** El cobro del pedido; vacío si NUNCA se cobró. */
    public Optional<Charge> findCharge(UUID orderId) {
        if (orderId == null) {
            return Optional.empty();
        }
        List<Payment> charged = paymentRepository.findByOrderIdOrderByCreatedAtDesc(orderId).stream()
                .filter(p -> p.getStatus() == PaymentStatus.SUCCEEDED || p.getStatus() == PaymentStatus.REFUNDED)
                .toList();
        if (!charged.isEmpty()) {
            Payment p = charged.get(0);
            Instant refundedAt = p.getStatus() == PaymentStatus.REFUNDED ? p.getUpdatedAt() : null;
            return Optional.of(new Charge(destinationOf(p), refundedAt));
        }
        if (cobradoConSaldo(orderId)) {
            return Optional.of(new Charge("WALLET", null));
        }
        return Optional.empty();
    }

    /** ¿Salió de la billetera el dinero de este pedido? Lo dice el libro, no el estado del pedido. */
    public boolean cobradoConSaldo(UUID orderId) {
        return walletTransactionRepository.findByIdempotencyKey(WalletUseCase.claveDeCargoDePedido(orderId))
                .isPresent();
    }

    /**
     * ¿Hay factura? Los estados cobrados la tienen siempre (sin consultar nada); los anulados, solo si el
     * pedido se llegó a cobrar; un pedido sin cobrar no tiene factura.
     */
    public boolean invoiceAvailable(UUID orderId, OrderStatus status) {
        InvoiceStatus invoice = InvoiceStatus.of(status);
        if (invoice == InvoiceStatus.PAID) {
            return true;
        }
        return invoice.voided() && findCharge(orderId).isPresent();
    }

    /** Mismo criterio que la devolución: Stripe y PayPal vuelven al proveedor; el resto, a la billetera. */
    private static String destinationOf(Payment p) {
        if ("stripe".equals(p.getProvider())) {
            return "CARD";
        }
        return "paypal".equals(p.getProvider()) ? "PAYPAL" : "WALLET";
    }
}
