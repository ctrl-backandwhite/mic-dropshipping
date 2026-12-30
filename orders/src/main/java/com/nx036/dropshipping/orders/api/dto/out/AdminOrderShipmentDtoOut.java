package com.nx036.dropshipping.orders.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.util.List;

/**
 * Un envío del pedido en el panel, emitido o previsto. {@code productCode} es el canal con el que REALMENTE se
 * emitió la guía, que es lo que permite ver que un bulto salió por donde no tocaba.
 */
@Value
@Builder
public class AdminOrderShipmentDtoOut {

    int sequenceNo;
    String carrier;
    /** Canal del transportista con el que se emitió el bulto. */
    String productCode;
    String trackingNumber;
    String waybillNumber;
    String status;
    int weightGrams;
    int declaredValueCents;
    /** El canal del bulto es el del pedido; falso es lo que hay que mirar. */
    boolean coincideConElCanal;
    /** Todavía no tiene guía: es el envío que saldría hoy, con el mismo reparto con el que se emite. */
    boolean planned;
    /** Qué lleva dentro. */
    List<ShipmentItem> items;

    /** Un artículo del envío y cuántas unidades van en él. */
    public record ShipmentItem(String title, String variantName, String imageUrl, int quantity) {
    }
}
