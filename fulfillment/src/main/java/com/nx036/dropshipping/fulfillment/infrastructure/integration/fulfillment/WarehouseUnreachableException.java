package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

/**
 * El almacén no pudo contestar una consulta de estado: SOAP Fault, HTTP 5xx, corte o tiempo agotado, o un
 * {@code Failure} de negocio. Es el fallo que el seguimiento tolera sin tocar ningún estado: se anota
 * desde cuándo dura y se reintenta en la siguiente pasada.
 */
public class WarehouseUnreachableException extends YunFulfillmentException {

    private static final long serialVersionUID = 1L;

    public WarehouseUnreachableException(String message, Throwable cause) {
        super(message, true, cause);
    }
}
