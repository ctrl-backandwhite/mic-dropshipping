package com.nexaplatform.dropshipping.domain.enums;

/**
 * Etapa del tramo proveedor -> almacén que ve el comprador. Es la vista pública de
 * {@link SupplierPurchaseStatus}: el comprador no distingue «recibido» de «reempaquetado», así que
 * {@code AT_WAREHOUSE} y {@code PACKED} dan la misma etapa.
 *
 * <p>El nombre de la constante es el contrato de la API ({@code sourcingStage} del detalle del pedido).
 */
public enum SourcingStage {

    /** Pagado, falta comprar. */
    PENDING(null),
    /** Comprado al proveedor; todavía no lo ha despachado. */
    PURCHASED(null),
    /** El proveedor lo ha enviado a nuestro almacén. Se avisa. */
    TO_WAREHOUSE("ORDER_TO_WAREHOUSE"),
    /** Ya está en nuestro almacén. Se avisa. */
    AT_WAREHOUSE("ORDER_AT_WAREHOUSE");

    private final String eventType;

    SourcingStage(String eventType) {
        this.eventType = eventType;
    }

    /**
     * Etapa de una compra viva.
     *
     * @throws IllegalArgumentException con {@link SupplierPurchaseStatus#CANCELLED}: una compra cancelada
     *             no tiene etapa y quien agrega debe descartarla antes
     */
    public static SourcingStage from(SupplierPurchaseStatus status) {
        return switch (status) {
            case PENDING -> PENDING;
            case PURCHASED -> PURCHASED;
            case IN_TRANSIT -> TO_WAREHOUSE;
            case AT_WAREHOUSE, PACKED -> AT_WAREHOUSE;
            case CANCELLED -> throw new IllegalArgumentException("Una compra cancelada no tiene etapa");
        };
    }

    /** ¿Esta etapa se avisa al comprador? Solo las dos del camino al almacén. */
    public boolean avisaAlComprador() {
        return eventType != null;
    }

    /** Tipo de evento del buzón y del push, o {@code null} si la etapa no se avisa. */
    public String eventType() {
        return eventType;
    }
}
