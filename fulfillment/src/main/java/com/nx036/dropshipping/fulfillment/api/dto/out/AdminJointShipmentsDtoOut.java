package com.nx036.dropshipping.fulfillment.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Lo que la cola de compras enseña sobre paquetes compartidos y partidos. Los importes ya vienen formateados. */
@Value
@Builder
public class AdminJointShipmentsDtoOut {

    /** Interruptor {@code JOINT_SHIPMENT_ENABLED}: apagado no hay propuestas ni se puede juntar. */
    boolean enabled;
    List<Group> proposals;
    List<Group> joined;
    List<Split> splits;

    /** Unos pedidos que caben en un paquete, o que ya se han juntado. */
    @Value
    @Builder
    public static class Group {
        List<Member> orders;
        /** {@code PROPOSED}, {@code JOINED} (esperando la guía) o {@code ISSUED} (guía común emitida). */
        String status;
        String channelCode;
        int weightGrams;
        String declaredValueFormatted;
        String separateCostFormatted;
        String jointCostFormatted;
        String savingsFormatted;
        /** Hasta cuándo se espera; nulo si aún no ha salido mercancía hacia el almacén y el plazo no corre. */
        Instant deadlineAt;
    }

    @Value
    @Builder
    public static class Member {
        UUID orderId;
        String orderNumber;
    }

    /** Un pedido que saldrá en más de un paquete. {@code reason}: BUYER_CHOICE, WEIGHT, VALUE o UNITS. */
    @Value
    @Builder
    public static class Split {
        UUID orderId;
        String orderNumber;
        String reason;
    }
}
