package com.nx036.dropshipping.catalog.domain.enums;

import java.util.Optional;

/**
 * El estado de una orden de consolidación en el OMS de Yunfulfillment ({@code order_status} de
 * getConsolidationOrderByCode). Se guarda por NOMBRE: el código del almacén es solo para leer su respuesta.
 */
public enum WarehouseStatus {

    /** 0 · 待发货审核: el almacén aún no la ha revisado. */
    EN_REVISION("0"),
    /** 1 · 待发货: aceptada, a la espera de salir. */
    PENDIENTE_DE_ENVIO("1"),
    /** 5 · 部分发货: ha salido solo una parte. */
    ENVIO_PARCIAL("5"),
    /** 2 · 已发货: el almacén la despachó. */
    ENVIADA("2"),
    /** 3 · 异常订单: el almacén detectó un problema y espera instrucciones. */
    INCIDENCIA("3"),
    /** 4 · 废弃: descartada. */
    ANULADA("4");

    private final String codigo;

    WarehouseStatus(String codigo) {
        this.codigo = codigo;
    }

    public String codigo() {
        return codigo;
    }

    /** Vacío si el almacén estrena un código que no conocemos: quien llama decide, no se rompe. */
    public static Optional<WarehouseStatus> deCodigo(String codigo) {
        if (codigo == null) {
            return Optional.empty();
        }
        String cleaned = codigo.trim();
        for (WarehouseStatus e : values()) {
            if (e.codigo.equals(cleaned)) {
                return Optional.of(e);
            }
        }
        return Optional.empty();
    }
}
