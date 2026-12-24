package com.nx036.dropshipping.customs.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Importe GLOBAL (fila única, id = 1) de los servicios de almacén, en CNY por unidad vendida. Un producto
 * con valor propio lo anula. Nace a cero, así que el precio no se mueve hasta que el titular lo fije.
 */
@Entity
@Table(name = "warehouse_service_setting")
@Getter
@Setter
@NoArgsConstructor
public class WarehouseServiceSettingEntity {

    public static final Short SINGLE_ID = 1;

    @Id
    @Column(nullable = false)
    private Short id = SINGLE_ID;

    @Column(name = "etiquetado_cny", precision = 12, scale = 4, nullable = false)
    private BigDecimal labelingCny = BigDecimal.ZERO;

    @Column(name = "reempaquetado_cny", precision = 12, scale = 4, nullable = false)
    private BigDecimal repackagingCny = BigDecimal.ZERO;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
