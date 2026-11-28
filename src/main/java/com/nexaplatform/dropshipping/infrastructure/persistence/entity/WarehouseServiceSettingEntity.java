package com.nexaplatform.dropshipping.infrastructure.persistence.entity;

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

    public static final Short ID_UNICO = 1;

    @Id
    @Column(nullable = false)
    private Short id = ID_UNICO;

    @Column(name = "etiquetado_cny", precision = 12, scale = 4, nullable = false)
    private BigDecimal etiquetadoCny = BigDecimal.ZERO;

    @Column(name = "reempaquetado_cny", precision = 12, scale = 4, nullable = false)
    private BigDecimal reempaquetadoCny = BigDecimal.ZERO;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
