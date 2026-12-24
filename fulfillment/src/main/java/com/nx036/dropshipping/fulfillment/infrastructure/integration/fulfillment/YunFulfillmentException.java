package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

/**
 * Fallo de TRANSPORTE con el OMS de Yunfulfillment: no hubo una respuesta de negocio ({@code ask}) que
 * leer. No se confunde con un {@code Failure} del almacén, que sí es una respuesta.
 *
 * <p>Lo que importa al llamante es {@link #requestMayHaveReached()}: tras un corte a mitad de una
 * petición de creación, el almacén pudo haber creado la orden. Reintentar a ciegas la duplicaría.
 */
public class YunFulfillmentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean requestMayHaveReached;

    public YunFulfillmentException(String message, boolean requestMayHaveReached, Throwable cause) {
        super(message, cause);
        this.requestMayHaveReached = requestMayHaveReached;
    }

    /** {@code false} solo cuando la petición NO llegó a salir (no se pudo ni conectar). */
    public boolean requestMayHaveReached() {
        return requestMayHaveReached;
    }
}
