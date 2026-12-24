package com.nx036.dropshipping.catalog.application.service;

/**
 * Una ficha que llega por el bus y este entorno NO acepta, por una razón que reintentar no arregla.
 *
 * <p>Se distingue de un fallo cualquiera porque el consumidor no la reintenta (cinco intentos a quince
 * segundos solo retrasan lo inevitable) y la deja en el tema de descartes con su motivo, de donde
 * preproducción la recoge y la enseña en el producto. Antes la ficha incompleta entraba ACTIVE, y la
 * incompletitud solo se descubría con un pedido cobrado.
 */
public class ProductSheetRejectedException extends RuntimeException {

    /** Prefijo estable del motivo para la aduana incompleta; el mismo que usa la puerta de origen. */
    public static final String INCOMPLETE_CUSTOMS = "ADUANA_INCOMPLETA";

    private final String externalId;

    public ProductSheetRejectedException(String externalId, String reason) {
        super(reason);
        this.externalId = externalId;
    }

    /** Identificador de origen del producto rechazado: con él PRE encuentra su ficha. */
    public String externalId() {
        return externalId;
    }
}
