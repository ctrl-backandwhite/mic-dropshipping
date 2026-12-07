package com.nexaplatform.dropshipping.api.dto.out;

import lombok.Builder;
import lombok.Value;

/**
 * Un bulto del pedido en la ficha del panel. {@code productCode} es el canal con el que REALMENTE se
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
}
