package com.nx036.dropshipping.common.domain.enums;

import java.util.Collection;

/**
 * En qué punto del viaje está un bulto, más fino que {@link OrderStatus} (que NO cambia): el pedido sigue
 * siendo «enviado» desde que sale hasta que llega, pero al comprador le importa saber si está en la aduana,
 * en reparto o con un problema.
 *
 * <p>Se guarda y viaja <b>por nombre</b>: el nombre es el contrato con la web y la app, así que no se
 * renombra una constante sin migrar las filas.
 *
 * <p>Al comprador se le avisa solo de lo esencial (decisión del titular, 22-dic-2026), como en cualquier tienda:
 * que ha salido, que está en reparto, que ha llegado y que algo va mal. {@code EN_ALMACEN}, {@code EN_ADUANA} y
 * {@code EN_DESTINO} se ven en el seguimiento pero no mandan nada.
 *
 * <p>No hay fase de «listo para recoger»: se retiró el 14-dic-2026 (v201). Entregamos siempre a domicilio y la
 * única vía que llegaba a ella eran dos nodos de la terminal de carga aérea, que mandaban al comprador a un
 * punto de recogida inexistente.
 */
public enum ShipmentPhase {

    EN_ALMACEN(0, null),
    EN_TRANSITO(1, "ORDER_SHIPPED"),
    EN_ADUANA(2, null),
    EN_DESTINO(3, null),
    EN_REPARTO(4, "ORDER_OUT_FOR_DELIVERY"),
    ENTREGADO(7, "ORDER_DELIVERED"),
    /** Algo va mal y alguien tiene que mirarlo. Fuera de la escala de avance: puede llegar en cualquier punto. */
    INCIDENCIA(-1, "ORDER_SHIPMENT_INCIDENT"),
    /** El paquete vuelve al origen. Terminal, y NO reembolsa solo: lo decide el administrador. */
    DEVUELTO(6, "ORDER_RETURNED");

    private final int rank;
    private final String eventType;

    ShipmentPhase(int rank, String eventType) {
        this.rank = rank;
        this.eventType = eventType;
    }

    /** Tipo de aviso (buzón y push) de esta fase, o {@code null} si no tiene. */
    public String eventType() {
        return eventType;
    }

    /**
     * ¿Se avisa al comprador desde el seguimiento al llegar a esta fase? {@code EN_TRANSITO} y {@code ENTREGADO}
     * quedan fuera porque los cubre el aviso del pedido, al cambiar su estado.
     */
    public boolean notifiesBuyer() {
        return this == EN_REPARTO || this == INCIDENCIA || this == DEVUELTO;
    }

    /** Lo avanzado que va un bulto en esta fase; sin fase todavía, menos que ninguna. */
    public static int progressOf(ShipmentPhase phase) {
        return phase == null ? Integer.MIN_VALUE : phase.rank;
    }

    /** ¿Es un tramo del viaje? Una incidencia y una devolución no lo son: pueden llegar en cualquier punto. */
    public boolean isStage() {
        return this != INCIDENCIA && this != DEVUELTO;
    }

    /** ¿Después de esta fase ya no hay nada que seguir? */
    public boolean esFinal() {
        return this == ENTREGADO || this == DEVUELTO;
    }

    /**
     * La fase en la que queda un bulto cuando el seguimiento dice {@code candidata}. <b>Solo avanza</b>:
     * un hito rezagado o un sondeo que llega con datos viejos no puede devolver un paquete «en reparto» a
     * «en aduana». Las excepciones son las dos que no pertenecen a la escala: una incidencia se puede
     * abrir en cualquier punto (y se cierra en cuanto el viaje sigue), y una devolución cierra el viaje
     * salvo que ya esté entregado.
     */
    public static ShipmentPhase advances(ShipmentPhase current, ShipmentPhase candidate) {
        if (candidate == null) {
            return current;
        }
        if (current == null) {
            return candidate;
        }
        if (current == ENTREGADO || current == DEVUELTO) {
            return current;
        }
        if (candidate == INCIDENCIA || candidate == DEVUELTO || current == INCIDENCIA) {
            return candidate;
        }
        return candidate.rank > current.rank ? candidate : current;
    }

    /**
     * La fase del pedido a partir de la de sus bultos: la del <b>menos avanzado</b>, salvo que haya uno
     * devuelto o con incidencia, que es lo que hay que ver primero.
     */
    public static ShipmentPhase fromOrder(Collection<ShipmentPhase> phases) {
        ShipmentPhase lowest = null;
        boolean incident = false;
        for (ShipmentPhase phase : phases) {
            if (phase == null) {
                continue;
            }
            if (phase == DEVUELTO) {
                return DEVUELTO;
            }
            incident |= phase == INCIDENCIA;
            if (phase != INCIDENCIA && (lowest == null || phase.rank < lowest.rank)) {
                lowest = phase;
            }
        }
        return incident ? INCIDENCIA : lowest;
    }

    /** La fase que avisa con este {@code eventType} del buzón, o {@code null} si no es de ninguna. */
    public static ShipmentPhase fromEvent(String eventType) {
        for (ShipmentPhase phase : values()) {
            if (phase.eventType != null && phase.eventType.equals(eventType)) {
                return phase;
            }
        }
        return null;
    }

    /** La fase guardada por nombre, o {@code null} si está vacía o es un valor que ya no existe. */
    public static ShipmentPhase fromName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            return valueOf(name.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
