package com.nx036.dropshipping.messaging.infrastructure.integration.bus;

/**
 * Un producto que NO se anuncia porque no está en condiciones de venderse en destino.
 *
 * <p>Es distinto de un fallo de publicación: el bus no está caído ni falta nada por llegar, es la
 * ficha la que no cumple. Reintentar no la arregla, así que el barrido no gasta intentos: la deja en
 * {@code FALLIDO} con el motivo a la vista, y vuelve a la cola cuando alguien edita el producto.
 */
public class AnnouncementBlockedException extends RuntimeException {

    /** Prefijo estable del motivo: el panel y los scripts de paridad pueden filtrar por él. */
    public static final String INCOMPLETE_CUSTOMS = "ADUANA_INCOMPLETA";

    public AnnouncementBlockedException(String reason) {
        super(reason);
    }
}
