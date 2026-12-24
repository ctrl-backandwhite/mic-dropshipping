package com.nx036.dropshipping.orders.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.time.Instant;

/**
 * Resultado de la verificación pública de una factura (destino del QR). Datos no sensibles que confirman
 * la autenticidad del documento sin exponer información personal del cliente.
 */
@Value
@Builder
public class InvoiceVerifyDtoOut {

    boolean valid;
    String orderNumber;
    /** Estado del PEDIDO tal cual (PAID, CANCELLED, REFUNDED...). */
    String status;
    /**
     * Estado de la FACTURA: {@code PAID}, {@code PENDING}, {@code CANCELLED} o {@code REFUNDED}. Un pedido
     * cancelado o reembolsado conserva su factura (mismo número) pero anulada: el QR sigue verificando el
     * documento y dice que está anulado.
     */
    String invoiceStatus;
    /** Cuándo se anuló (cancelación); nulo si la factura no está anulada o no consta la fecha. */
    Instant voidedAt;
    Instant issuedAt;
    String issuer;
}
