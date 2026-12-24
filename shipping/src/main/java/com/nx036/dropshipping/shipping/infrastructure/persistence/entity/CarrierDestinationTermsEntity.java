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

import java.math.BigDecimal;

/**
 * Lo que un transportista acepta en un país (tabla {@code carrier_destination_terms}).
 *
 * <p>El tope de valor declarado es del TRANSPORTISTA, no del destino: el mismo país admite importes
 * distintos según quién lleve el paquete. Hasta la v186 el único tope vivía en la regla del país y era
 * el de una sola línea.
 */
@Entity
@Table(name = "carrier_destination_terms")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CarrierDestinationTermsEntity extends BaseEntity {

    @Column(name = "carrier", nullable = false, length = 32)
    private String carrier;

    /** El canal al que aplica; {@code *} = todos los de ese transportista en ese país. */
    @Column(name = "channel_code", nullable = false, length = 32)
    private String channelCode;

    @Column(name = "country_code", nullable = false, length = 2)
    private String countryCode;

    /** Valor declarado mínimo que acepta; nulo = sin mínimo. */
    @Column(name = "valor_minimo")
    private BigDecimal minValue;

    /** Valor declarado máximo que acepta; nulo = sin tope. */
    @Column(name = "valor_maximo")
    private BigDecimal maxValue;

    /** Divisa en la que el contrato escribe los dos importes. */
    @Column(name = "divisa_valor", length = 3)
    private String valueCurrency;

    /** Cierto cuando el contrato dice «menos de X» y no «hasta X»: el importe exacto ya no entra. */
    @Column(name = "tope_estricto", nullable = false)
    private boolean strictLimit;

    /** Unidades iguales que admite un paquete. Se guarda; todavía no se aplica (ver la v186). */
    @Column(name = "max_unidades_iguales", nullable = false)
    private int maxIdenticalUnits;

    @Column(name = "notes", length = 600)
    private String notes;

    @Column(nullable = false)
    private boolean active;
}
