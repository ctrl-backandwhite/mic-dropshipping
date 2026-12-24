package com.nx036.dropshipping.fulfillment.api.controller;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService.TrackingView;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/**
 * Seguimiento del envío: el timeline de eventos que ve el cliente desde el pedido hasta la entrega, y la
 * vista + sincronización forzada para el admin. La construcción de la respuesta vive en
 * {@link FulfillmentService} (transaccional, sin tocar los items del pedido).
 */
@Tag(name = "Order Tracking", description = "Timeline de seguimiento del envío")
@RestController
@RequiredArgsConstructor
@Slf4j
public class TrackingController {

    private final FulfillmentService fulfillmentService;
    private final FulfillmentSyncScheduler syncScheduler;
    private final TrackingViewMapper trackingViewMapper;

    @Operation(summary = "Timeline de seguimiento del pedido del usuario autenticado")
    @GetMapping("/api/me/orders/{id}/tracking")
    public ResponseEntity<TrackingView> myTracking(Authentication auth, @PathVariable UUID id) {
        return ResponseEntity.ok(fulfillmentService.myTrackingView(UUID.fromString(auth.getName()), id));
    }

    @Operation(summary = "Timeline de seguimiento de cualquier pedido (admin)")
    @GetMapping("/api/admin/orders/{id}/tracking")
    public ResponseEntity<TrackingView> adminTracking(@PathVariable UUID id) {
        return ResponseEntity.ok(fulfillmentService.adminTrackingView(id));
    }

    @Operation(summary = "Forzar la sincronización del seguimiento con el transportista (admin)")
    @PostMapping("/api/admin/orders/{id}/sync-tracking")
    public ResponseEntity<TrackingView> sync(@PathVariable UUID id) {
        // Un administrador que pulsa el botón quiere saber AHORA: se salta el freno de 30 minutos.
        syncScheduler.syncOrderById(id, true);
        return ResponseEntity.ok(fulfillmentService.adminTrackingView(id));
    }

    /** URL de la etiqueta del bulto. */
    public record LabelView(String url) {
    }

    @Operation(summary = "Etiqueta de la guía de un bulto, pedida al transportista (admin)")
    @GetMapping("/api/admin/orders/{id}/shipments/{sequenceNo}/label")
    public ResponseEntity<LabelView> label(@PathVariable UUID id, @PathVariable int sequenceNo) {
        return ResponseEntity.ok(new LabelView(fulfillmentService.shipmentLabel(id, sequenceNo)));
    }

    @Operation(summary = "Anular la guía de un bulto, solo antes de que salga del almacén del transportista (admin)")
    @PostMapping("/api/admin/orders/{id}/shipments/{sequenceNo}/cancel")
    public ResponseEntity<Void> cancelShipment(@PathVariable UUID id, @PathVariable int sequenceNo) {
        fulfillmentService.cancelShipmentGuide(id, sequenceNo);
        return ResponseEntity.noContent().build();
    }

    /** Envío abandonado a la espera de intervención: qué pedido, cuántos intentos y por qué falló. */
    public record FailedFulfillmentView(UUID orderId, String orderNumber, String shippingCountry, int attempts,
            String error, Instant failedAt) {
    }

    @Operation(summary = "Pedidos cuyo envío no se pudo crear y esperan intervención, paginado (admin)")
    @GetMapping("/api/admin/orders/fulfillment-failures")
    public ResponseEntity<PageResponse<FailedFulfillmentView>> failures(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return ResponseEntity.ok(
                PageResponse.map(fulfillmentService.failedFulfillments(page, size), trackingViewMapper::toFailedView));
    }

    @Operation(summary = "Reintentar la creación del envío tras corregir el motivo del fallo (admin)")
    @PostMapping("/api/admin/orders/{id}/retry-fulfillment")
    public ResponseEntity<TrackingView> retryFulfillment(@PathVariable UUID id) {
        fulfillmentService.retryFulfillment(id);
        // El refresco del seguimiento es un extra: sirve para que el admin vea el estado al instante. Si
        // el transportista no contesta NO puede tumbar la respuesta, porque el reintento ya está hecho y
        // devolver un 500 sobre una operación que ha funcionado invita a pulsar otra vez — y cada
        // pulsación relanza el envío, o sea guías de más pagadas en el carrier. Se ha visto: justo
        // después de crear una guía, YunExpress responde 503 a la consulta de trazabilidad.
        refreshQuietly(id);
        return ResponseEntity.ok(fulfillmentService.adminTrackingView(id));
    }

    /**
     * Sincroniza con el transportista sin dejar que un fallo suyo llegue al cliente de la API. Lo que
     * se devuelve entonces es el último estado conocido, que es exactamente lo que el admin necesita
     * ver; el sondeo periódico lo pondrá al día por su cuenta.
     */
    private void refreshQuietly(UUID id) {
        try {
            syncScheduler.syncOrderById(id);
        } catch (RuntimeException e) {
            log.warn("::> [TRACKING] Reintento hecho, pero no se pudo refrescar el seguimiento pedido={} causa={}", id,
                    e.getMessage());
        }
    }
}
