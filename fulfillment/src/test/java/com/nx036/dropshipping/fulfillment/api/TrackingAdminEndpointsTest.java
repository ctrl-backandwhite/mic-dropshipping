package com.nx036.dropshipping.fulfillment.api;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.fulfillment.api.controller.ShipmentIncidentController;
import com.nx036.dropshipping.fulfillment.api.controller.ShipmentIncidentController.ResolveRequest;
import com.nx036.dropshipping.fulfillment.api.controller.TrackingController;
import com.nx036.dropshipping.fulfillment.api.controller.TrackingController.LabelView;
import com.nx036.dropshipping.fulfillment.api.mapper.TrackingViewMapper;
import com.nx036.dropshipping.fulfillment.application.service.FulfillmentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentIncidentService.IncidentView;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Los endpoints nuevos del admin: sincronizar sin freno, etiqueta, anulación y bandeja de incidencias. */
class TrackingAdminEndpointsTest {

    private final FulfillmentService fulfillment = mock(FulfillmentService.class);
    private final FulfillmentSyncScheduler scheduler = mock(FulfillmentSyncScheduler.class);
    private final TrackingController tracking = new TrackingController(fulfillment, scheduler,
            mock(TrackingViewMapper.class));
    private final ShipmentIncidentService incidents = mock(ShipmentIncidentService.class);
    private final ShipmentIncidentController inbox = new ShipmentIncidentController(incidents);

    @Test
    void syncingFromThePanelBypassesTheCarrierThrottle() {
        UUID id = UUID.randomUUID();

        tracking.sync(id);

        verify(scheduler).syncOrderById(id, true);
    }

    @Test
    void theLabelReturnsTheUrl() {
        UUID id = UUID.randomUUID();
        when(fulfillment.shipmentLabel(id, 1)).thenReturn("https://label/1.pdf");

        ResponseEntity<LabelView> reply = tracking.label(id, 1);

        assertThat(reply.getBody().url()).isEqualTo("https://label/1.pdf");
    }

    @Test
    void voidingTheWaybillReturns204() {
        UUID id = UUID.randomUUID();

        ResponseEntity<Void> reply = tracking.cancelShipment(id, 2);

        assertThat(reply.getStatusCode().value()).isEqualTo(204);
        verify(fulfillment).cancelShipmentGuide(id, 2);
    }

    @Test
    void theInboxPassesFiltersAndPaginationToTheService() {
        IncidentView fila = new IncidentView(UUID.randomUUID(), UUID.randomUUID(), "NX-1", 1, "4PX", "TRK", "FPX_Q_IP",
                "marca", true, "OPEN", null, null, null, null);
        when(incidents.page("4PX", "OPEN", 1, 10)).thenReturn(new PageImpl<>(List.of(fila)));

        PageResponse<IncidentView> currentPage = inbox.list(1, 10, "4PX", "OPEN").getBody();

        assertThat(currentPage.items()).containsExactly(fila);
    }

    @Test
    void resolvingPassesTheNoteAndWhoClosesIt() {
        UUID id = UUID.randomUUID();
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("admin-7");

        inbox.resolve(auth, id, new ResolveRequest("hecho"));
        inbox.resolve(auth, id, null);

        verify(incidents).resolve(id, "hecho", "admin-7");
        verify(incidents).resolve(id, null, "admin-7");
    }
}
