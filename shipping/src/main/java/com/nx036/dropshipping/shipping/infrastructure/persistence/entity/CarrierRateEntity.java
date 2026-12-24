package com.nx036.dropshipping.shipping.infrastructure.persistence.entity;

import com.nx036.dropshipping.common.infrastructure.persistence.entity.BaseEntity;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * La tarifa de UN canal del transportista a UN destino, guardada como la recta que es.
 *
 * <p>Medido contra {@code price-trial} el 16-oct-2026 con 21 pesos entre 10 g y 20 kg, el importe
 * responde exactamente a {@code registro + precio_por_kg x max(peso_facturable, mínimo)}. Por eso aquí
 * no hay una fila por peso sino los tres parámetros: con ellos sale cualquier peso sin error, y la
 * tabla entera son unas 260 filas que caben en memoria.
 *
 * <p>La recta se quiebra en algunos canales —{@code THZXR} a los 2 kg, {@code DHZXRPH} a los 5, donde
 * su registro sube de 62 a 75— y de ahí que la clave lleve {@link #upToGrams}. Casi todo cae en el
 * primer tramo porque el contrato limita el bulto a 2 kg.
 *
 * <p>Los importes van en <b>RMB</b>, que es como tarifa el transportista; pasarlos a la divisa del
 * comprador sigue siendo cosa del servicio de cambio al cotizar.
 *
 * @see com.nx036.dropshipping.shipping.application.service.CarrierRateService
 */
@Entity
@Table(name = "carrier_rate")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CarrierRateEntity extends BaseEntity {

    /**
    * Transportista al que pertenece esta fila: el {@code nombre()} de su {@code ShippingCarrier}
    * ({@code YUNEXPRESS}, {@code FOURPX}).
    *
    * <p>Se rellena SIEMPRE desde el código. La columna tiene {@code DEFAULT 'YUNEXPRESS'} en la base,
    * pero ese default solo actúa cuando el INSERT no menciona la columna: está para las filas que ya
    * existían, no para que el código se lo salte.
    */
    @Column(name = "carrier", nullable = false, length = 32)
    private String carrier;

    /** Código del producto logístico: {@code FZZXR} (ropa), {@code THPHR} (carga general)... */
    @Column(name = "channel_code", nullable = false, length = 32)
    private String channelCode;

    /** ISO-2 del destino. */
    @Column(name = "country_code", nullable = false, length = 2)
    private String countryCode;

    /** Techo del tramo en gramos; el tramo empieza donde acaba el anterior. */
    @Column(name = "hasta_gramos", nullable = false)
    private int upToGrams;

    /** Lo que se paga por emitir la guía, haya el peso que haya. */
    @Column(name = "registro_rmb", nullable = false, precision = 10, scale = 2)
    private BigDecimal registrationRmb;

    /** Lo que se paga por cada kilo facturable. */
    @Column(name = "precio_rmb_kg", nullable = false, precision = 10, scale = 2)
    private BigDecimal pricePerKgRmb;

    /** Peso mínimo que factura el canal. 0 = no tiene. */
    @Column(name = "min_gramos", nullable = false)
    private int minGrams;

    /**
     * Múltiplo al que el canal redondea el peso hacia arriba antes de tarifar. 0 = no redondea.
     *
     * <p>Emiratos con la línea de ropa cobra 36,60 por cualquier bulto de 110 a 200 g: no es una
     * rampa, es una escalera de 100 en 100. Interpolar ahí cotizaba 3,65 RMB por debajo de lo que
     * pasa el transportista. La mayoría de destinos NO escalonan, de ahí que el valor por defecto
     * sea cero.
     */
    @Column(name = "escalon_gramos", nullable = false)
    private int stepGrams;

    /** Nombre comercial del canal, el que se le enseña al comprador junto al precio. */
    @Column(name = "nombre_canal", length = 160)
    private String channelName;

    /** Plazo que promete el canal a ese destino, en días laborables. */
    @Column(name = "dias_min", nullable = false)
    private int minDays;

    @Column(name = "dias_max", nullable = false)
    private int maxDays;

    /**
     * Con qué desvío encajó la recta en los puntos medidos.
     *
     * <p>Se guarda porque es la única señal de que el transportista dejó de tarifar linealmente: el
     * importe de una tarifa mal ajustada parece tan razonable como el de una buena.
     */
    @Column(name = "desvio_rmb", nullable = false, precision = 10, scale = 2)
    private BigDecimal deviationRmb;

    /** Desactivar una fila la saca del cálculo sin perder el dato medido. */
    @Column(name = "activo", nullable = false)
    private boolean active;

    /**
     * Cuándo se midió esta tarifa, cambiara o no el precio.
     *
     * <p>No vale {@code updatedAt} para esto: {@code @LastModifiedDate} solo corre cuando hay un
     * UPDATE de verdad, y Hibernate no lo emite si ningún campo ha cambiado. Una tarifa que se vuelve
     * a medir y sale igual conservaba la fecha de hacía días, así que el panel la daba por caducada y
     * no había forma de saber si el cron seguía vivo.
     */
    @Column(name = "medido_en")
    private Instant measuredAt;
}
