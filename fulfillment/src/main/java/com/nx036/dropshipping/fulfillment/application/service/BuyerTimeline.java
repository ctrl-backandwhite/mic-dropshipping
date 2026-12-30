package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingEventView;
import com.nx036.dropshipping.fulfillment.domain.enums.ShipmentPhaseLabel;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Los pasos del viaje que ve el comprador: <b>una sola línea aunque el pedido salga en varias cajas</b> (decisión del
 * titular, 30-dic-2026).
 *
 * <p>Uno por fase, con su nombre en el idioma de quien pregunta y sin el texto ni la ubicación del transportista, que
 * llegan en inglés o en chino y cuentan movimientos internos. El nombre va en {@code description} porque la app y la web
 * juntan en uno los pasos del mismo estado que llegan sin ella.
 *
 * <p>Con varias cajas, un tramo aparece cuando lo han alcanzado <b>todas</b>, con la fecha de la última: enseñar «En
 * reparto» por la primera prometería lo que aún no viaja. Si alguna ya ha llegado se dice «ha llegado parte de tu pedido».
 */
final class BuyerTimeline {

    /** Un paso guardado del viaje. {@code shipmentId} es la caja a la que pertenece; nulo si es del pedido entero. */
    record Milestone(UUID shipmentId, String phase, String status, Instant occurredAt) {
    }

    private BuyerTimeline() {
    }

    static List<TrackingEventView> of(List<Milestone> milestones, List<UUID> parcels, String lang) {
        List<List<Milestone>> journeys = parcels
                .size() <= 1
                        ? List.of(milestones)
                        : parcels.stream()
                                .map(p -> milestones.stream()
                                        .filter(m -> m.shipmentId() == null || p.equals(m.shipmentId())).toList())
                                .toList();
        Map<ShipmentPhase, TrackingEventView> byPhase = new EnumMap<>(ShipmentPhase.class);
        for (Milestone milestone : milestones) {
            ShipmentPhase phase = ShipmentPhase.fromName(milestone.phase());
            if (phase == null || phase == ShipmentPhase.EN_ALMACEN || byPhase.containsKey(phase)) {
                continue;
            }
            boolean common = parcels.size() > 1 && phase.isStage();
            Instant when = common ? reachedByAll(journeys, phase) : milestone.occurredAt();
            if (!common || when != null) {
                byPhase.put(phase, new TrackingEventView(milestone.status(), ShipmentPhaseLabel.de(phase, lang), null,
                        null, when, phase.name()));
            }
        }
        List<TrackingEventView> steps = new ArrayList<>(byPhase.values());
        if (parcels.size() > 1 && !byPhase.containsKey(ShipmentPhase.ENTREGADO)) {
            journeys.stream().map(j -> reached(j, ShipmentPhase.ENTREGADO)).filter(Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .ifPresent(first -> steps.add(new TrackingEventView(OrderStatus.SHIPPED.name(),
                            ShipmentPhaseLabel.PARTLY_DELIVERED.forLanguage(lang), null, null, first, null)));
        }
        steps.sort(
                Comparator.comparing(TrackingEventView::occurredAt, Comparator.nullsFirst(Comparator.naturalOrder())));
        return List.copyOf(steps);
    }

    /** Cuándo llegó a ese tramo la última caja, o {@code null} si alguna no ha llegado. */
    private static Instant reachedByAll(List<List<Milestone>> journeys, ShipmentPhase stage) {
        Instant last = null;
        for (List<Milestone> journey : journeys) {
            Instant when = reached(journey, stage);
            if (when == null) {
                return null;
            }
            last = last == null || when.isAfter(last) ? when : last;
        }
        return last;
    }

    /** Cuándo llegó una caja a ese tramo o a uno posterior: el transportista se salta tramos. */
    private static Instant reached(List<Milestone> journey, ShipmentPhase stage) {
        return journey.stream().filter(m -> {
            ShipmentPhase phase = ShipmentPhase.fromName(m.phase());
            return phase != null && phase.isStage()
                    && ShipmentPhase.progressOf(phase) >= ShipmentPhase.progressOf(stage);
        }).map(Milestone::occurredAt).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
    }
}
