package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentErrorCode;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingIncident;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.ShipmentIncidentEntity.Status;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.ShipmentIncidentRepository;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderJpaRepositoryAdapter;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Incidencias de envío: lo que el seguimiento descubre y alguien tiene que mirar (retención de aduana por
 * marca ajena, envío destruido, devolución en curso).
 *
 * <p>Se abren <b>una sola vez por (bulto, código)</b>: el sondeo recorre la trayectoria entera en cada
 * vuelta y el mismo hito aparece decenas de veces. Al abrirse una avisa al equipo por correo; <b>no</b> por
 * el buzón de la aplicación, porque esa vía ({@code sendAdminNotification(null, …)}) reparte a TODOS los
 * usuarios. Una devolución no reembolsa nada sola: queda aquí hasta que el administrador decide.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShipmentIncidentService {

    private static final int PAGE_MAX = 200;

    private final ShipmentIncidentRepository incidents;
    private final OrderShipmentRepository shipments;
    private final OrderJpaRepositoryAdapter orders;
    private final OpsAlertService opsAlertService;

    /** Una fila de la bandeja, con el pedido y el bulto resueltos. */
    public record IncidentView(UUID id, UUID orderId, String orderNumber, int shipmentSequenceNo, String carrier,
            String trackingNumber, String code, String cause, boolean ourFault, String status, Instant openedAt,
            Instant resolvedAt, String resolvedBy, String note) {
    }

    /**
     * Abre las incidencias nuevas del bulto y devuelve cuántas eran nuevas. Idempotente: el índice único
     * hace que repetir la llamada no abra nada. Un fallo al avisar al equipo no deshace la incidencia.
     */
    @Transactional
    public int registra(String orderNumber, OrderShipmentEntity shipment, String carrier,
            List<TrackingIncident> found) {
        int opened = 0;
        for (TrackingIncident incident : found) {
            if (incident.code() == null || incident.code().isBlank()) {
                continue;
            }
            int created = incidents.openIfAbsent(shipment.getId(), shipment.getOrderId(), carrier, incident.code(),
                    incident.cause(), truncate(incident.carrierText(), 500), incident.ourFault(),
                    incident.occurredAt());
            if (created > 0) {
                opened++;
                notifyTeam(orderNumber, shipment, carrier, incident);
            }
        }
        return opened;
    }

    private void notifyTeam(String orderNumber, OrderShipmentEntity shipment, String carrier,
            TrackingIncident incident) {
        try {
            opsAlertService.shipmentIncident(orderNumber, shipment.getSequenceNo(), carrier, incident.code(),
                    incident.cause());
        } catch (RuntimeException e) {
            log.warn("No se pudo avisar al equipo de la incidencia {} del pedido {}: {}", incident.code(), orderNumber,
                    e.getMessage());
        }
    }

    /** ¿Hay alguna incidencia abierta de este bulto que sea del viaje, no de nuestros datos? */
    @Transactional(readOnly = true)
    public boolean hasTransitIncident(UUID shipmentId) {
        return incidents.existsByShipmentIdAndStatusAndOurFaultFalse(shipmentId, Status.OPEN);
    }

    /** Incidencias abiertas por bulto, para la ficha del pedido. */
    @Transactional(readOnly = true)
    public Map<UUID, Integer> openByParcel(List<UUID> shipmentIds) {
        Map<UUID, Integer> out = new HashMap<>();
        if (shipmentIds.isEmpty()) {
            return out;
        }
        for (Object[] row : incidents.countOpenByShipmentIds(shipmentIds)) {
            out.put((UUID) row[0], ((Number) row[1]).intValue());
        }
        return out;
    }

    /** Página de la bandeja, paginada EN SERVIDOR y filtrable por transportista y estado. */
    @Transactional(readOnly = true)
    public Page<IncidentView> page(String carrier, String status, int page, int size) {
        int safeSize = size < 1 ? 25 : Math.min(size, PAGE_MAX);
        String carrierFilter = carrier == null || carrier.isBlank() ? null : carrier.trim().toUpperCase(Locale.ROOT);
        Page<ShipmentIncidentEntity> found = incidents.search(carrierFilter, parseStatus(status),
                PageRequest.of(Math.max(page, 0), safeSize));
        Map<UUID, OrderShipmentEntity> byShipment = shipments
                .findAllById(found.stream().map(ShipmentIncidentEntity::getShipmentId).distinct().toList()).stream()
                .collect(Collectors.toMap(OrderShipmentEntity::getId, s -> s));
        Map<UUID, String> numbers = orders
                .findAllById(found.stream().map(ShipmentIncidentEntity::getOrderId).distinct().toList()).stream()
                .collect(Collectors.toMap(CustomerOrderEntity::getId, CustomerOrderEntity::getOrderNumber));
        return found.map(i -> toView(i, byShipment.get(i.getShipmentId()), numbers.get(i.getOrderId())));
    }

    /** Cierra una incidencia con una nota. Cerrar la que ya está cerrada no cambia nada. */
    @Transactional
    public IncidentView resolve(UUID id, String note, String resolvedBy) {
        ShipmentIncidentEntity incident = incidents.findById(id)
                .orElseThrow(() -> new NotFoundException(FulfillmentErrorCode.INCIDENT_NOT_FOUND));
        if (incident.getStatus() != Status.RESOLVED) {
            incident.setStatus(Status.RESOLVED);
            incident.setResolvedAt(Instant.now());
            incident.setResolvedBy(resolvedBy);
            incident.setNote(note);
            incidents.save(incident);
        }
        OrderShipmentEntity shipment = shipments.findById(incident.getShipmentId()).orElse(null);
        String number = orders.findById(incident.getOrderId()).map(CustomerOrderEntity::getOrderNumber).orElse(null);
        return toView(incident, shipment, number);
    }

    private static IncidentView toView(ShipmentIncidentEntity i, OrderShipmentEntity shipment, String orderNumber) {
        return new IncidentView(i.getId(), i.getOrderId(), orderNumber, shipment != null ? shipment.getSequenceNo() : 0,
                i.getCarrier(), shipment != null ? shipment.getTrackingNumber() : null, i.getCode(), i.getCause(),
                i.isOurFault(), i.getStatus().name(), i.getOpenedAt(), i.getResolvedAt(), i.getResolvedBy(),
                i.getNote());
    }

    private static Status parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return Status.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String truncate(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }
}
