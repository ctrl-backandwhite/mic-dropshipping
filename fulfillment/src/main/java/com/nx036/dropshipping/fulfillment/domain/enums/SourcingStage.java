package com.nx036.dropshipping.fulfillment.domain.enums;

/**
 * Etapa del tramo proveedor -> almacén que ve el comprador. Es la vista pública de
 * {@link SupplierPurchaseStatus}: el comprador no distingue «recibido» de «reempaquetado», así que
 * {@code AT_WAREHOUSE} y {@code PACKED} dan la misma etapa.
 *
 * <p>Se ve en la ficha del pedido y no manda avisos: el tramo hasta nuestro almacén no le interesa por correo.
 *
 * <p>El nombre de la constante es el contrato de la API ({@code sourcingStage} del detalle del pedido).
 */
public enum SourcingStage {

    /** Pagado, falta comprar. */
    PENDING,
    /** Comprado al proveedor; todavía no lo ha despachado. */
    PURCHASED,
    /** El proveedor lo ha enviado a nuestro almacén. */
    TO_WAREHOUSE,
    /** Ya está en nuestro almacén. */
    AT_WAREHOUSE;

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
}
