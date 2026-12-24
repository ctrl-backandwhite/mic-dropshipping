package com.nx036.dropshipping.common.application.service;

/** Cuántas filas puede pedir de una vez un listado de administración. */
public final class TopeDePagina {

    /** El mayor tamaño que ofrece el panel (categorías). */
    public static final int MAXIMO = 200;

    private TopeDePagina() {
    }

    public static int acota(int size) {
        return Math.min(Math.max(1, size), MAXIMO);
    }
}
