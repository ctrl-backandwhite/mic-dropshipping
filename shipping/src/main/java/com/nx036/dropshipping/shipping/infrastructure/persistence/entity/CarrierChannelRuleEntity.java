package com.nx036.dropshipping.shipping.infrastructure.persistence.entity;

import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Qué mercancía admite una línea de un transportista (tabla {@code carrier_channel_rule}).
 *
 * <p>Es propiedad del CANAL, no del destino: una línea de ropa lo es en todos los países. Por eso no
 * vive en {@code carrier_channel_limit}, que se resuelve por país y cuya fila {@code *} significa otra
 * cosa (ver la migración v186).
 */
@Entity
@Table(name = "carrier_channel_rule")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CarrierChannelRuleEntity extends BaseEntity {

    /** El {@code nombre()} del transportista: {@code YUNEXPRESS}, {@code FOURPX}. */
    @Column(name = "carrier", nullable = false, length = 32)
    private String carrier;

    @Column(name = "channel_code", nullable = false, length = 32)
    private String channelCode;

    /**
     * Prefijos de partida arancelaria que la línea acepta, separados por comas ({@code 61,62,65,6302}).
     * Vacío o nulo = mercancía general.
     */
    @Column(name = "capitulos_admitidos", length = 200)
    private String allowedChapters;

    /** Falso en las líneas 普货: no aceptan ningún bulto con batería. */
    @Column(name = "admite_bateria", nullable = false)
    private boolean allowsBattery;

    /** La cita del contrato de donde sale la regla. */
    @Column(name = "notes", length = 600)
    private String notes;

    @Column(nullable = false)
    private boolean active;
}
