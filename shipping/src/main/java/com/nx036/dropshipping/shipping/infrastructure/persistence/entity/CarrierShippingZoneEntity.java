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

/**
 * Cobertura de envío <b>por transportista y país</b> (tabla {@code carrier_shipping_zone}): fuente de
 * verdad de a qué países SE PUEDE enviar con cada transportista, más la tarifa de reserva por destino y
 * la ventana de entrega estimada. País ausente o {@code enabled=false} para ese transportista => ese
 * transportista no sirve ese destino.
 *
 * <p>La tarifa de aquí es el <b>último recurso</b>: lo normal es que el porte salga de
 * {@code carrier_rate}, que un cron refresca midiendo contra el transportista. Esta solo responde
 * cuando no hay fila medida ni se puede preguntar en vivo, para que el checkout nunca se quede sin
 * respuesta.
 *
 * <p><b>Antes era global y se llamaba {@code cainiao_shipping_zone}.</b> Tenía {@code country_code}
 * UNIQUE —una fila por país para toda la plataforma—, y con dos transportistas de cobertura distinta
 * eso no cabe: 4PX llega a 17 destinos que YunExpress no cubre y no llega a 17 que sí. El nombre venía
 * de un intento de integración con Cainiao que se retiró, y además apuntaba al transportista
 * equivocado: el que se integra ahora es 4PX. La migración v183 lo renombró y metió el transportista en
 * la clave.
 *
 * <p>Distinta del {@link ShippingZoneEntity} por-proveedor (DROP-675), que es de dónde sale la
 * mercancía y no a dónde llega.
 */
@Entity
@Table(name = "carrier_shipping_zone")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CarrierShippingZoneEntity extends BaseEntity {

    /**
     * Transportista al que pertenece esta cobertura: el {@code nombre()} de su
     * {@code ShippingCarrier} ({@code YUNEXPRESS}, {@code FOURPX}).
     *
     * <p>Se rellena SIEMPRE desde el código. La columna tiene {@code DEFAULT 'YUNEXPRESS'} en la base,
     * pero ese default solo actúa cuando el INSERT no menciona la columna: está ahí para las filas que
     * ya existían, no para que el código se lo salte.
     */
    @Column(name = "carrier", nullable = false, length = 32)
    private String carrier;

    @Column(name = "country_code", nullable = false, length = 2)
    private String countryCode;

    @Column(name = "country_name", nullable = false, length = 80)
    private String countryName;

    @Column(nullable = false, length = 30)
    private String zone;

    @Column(name = "base_cents", nullable = false)
    private int baseCents;

    @Column(name = "per_kg_cents", nullable = false)
    private int perKgCents;

    @Column(name = "eta_min_days", nullable = false)
    private int etaMinDays;

    @Column(name = "eta_max_days", nullable = false)
    private int etaMaxDays;

    @Column(nullable = false)
    @Builder.Default
    private boolean enabled = true;

    /**
     * Hasta qué peso facturable (el mayor del real y del volumétrico) hay tarifa de este transportista en este país. Un
     * bulto se llena hasta 2 kg reales mientras su volumen no pase de aquí. 2.000 = no hay tarifa por encima de 2 kg.
     */
    @Column(name = "max_billable_grams", nullable = false)
    @Builder.Default
    private int maxBillableGrams = 2_000;
}
