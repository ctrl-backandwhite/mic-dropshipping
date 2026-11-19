package com.nexaplatform.dropshipping.domain.enums;

/**
 * Estado de la FACTURA de un pedido. La factura no es una tabla: se pinta desde el pedido, y este estado
 * es lo que dice la insignia del documento y la verificación pública del QR. Un pedido cancelado o
 * reembolsado conserva su factura (mismo número), pero anulada.
 */
public enum InvoiceStatus {

    /** Cobrado: pagado o ya en marcha hacia el comprador. */
    PAID,
    /** Aún sin cobrar. */
    PENDING,
    /** Pedido cancelado. */
    CANCELLED,
    /** Pedido reembolsado. */
    REFUNDED;

    /**
     * Estado de factura de un pedido. Solo lo cobrado es PAID; un estado desconocido o nulo es PENDING,
     * que es el lado seguro: nunca decimos «pagada» sin serlo.
     */
    public static InvoiceStatus of(OrderStatus status) {
        if (status == null) {
            return PENDING;
        }
        return switch (status) {
            case PAID, FORWARDED, SHIPPED, DELIVERED -> PAID;
            case CANCELLED -> CANCELLED;
            case REFUNDED -> REFUNDED;
            case PENDING, AWAITING_PAYMENT -> PENDING;
        };
    }

    /** Cierto si el documento está anulado (cancelado o reembolsado). */
    public boolean voided() {
        return this == CANCELLED || this == REFUNDED;
    }
}
