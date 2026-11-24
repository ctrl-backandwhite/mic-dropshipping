package com.nexaplatform.dropshipping.api;

import com.nexaplatform.dropshipping.api.controller.ShipmentIncidentController;
import com.nexaplatform.dropshipping.api.controller.ShipmentIncidentController.ResolveRequest;
import com.nexaplatform.dropshipping.api.controller.TrackingController;
import com.nexaplatform.dropshipping.api.controller.TrackingController.LabelView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.mapper.TrackingViewMapper;
import com.nexaplatform.dropshipping.application.service.FulfillmentService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService;
import com.nexaplatform.dropshipping.application.service.ShipmentIncidentService.IncidentView;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentSyncScheduler;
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
    private final ShipmentIncidentController bandeja = new ShipmentIncidentController(incidents);

    @Test
    void sincronizarDesdeElPanelSaltaElFrenoDelTransportista() {
        UUID id = UUID.randomUUID();

        tracking.sync(id);

        verify(scheduler).syncOrderById(id, true);
    }

    @Test
    void laEtiquetaDevuelveLaUrl() {
        UUID id = UUID.randomUUID();
        when(fulfillment.shipmentLabel(id, 1)).thenReturn("https://label/1.pdf");

        ResponseEntity<LabelView> respuesta = tracking.label(id, 1);

        assertThat(respuesta.getBody().url()).isEqualTo("https://label/1.pdf");
    }

    @Test
    void anularLaGuiaDevuelve204() {
        UUID id = UUID.randomUUID();

        ResponseEntity<Void> respuesta = tracking.cancelShipment(id, 2);

        assertThat(respuesta.getStatusCode().value()).isEqualTo(204);
        verify(fulfillment).cancelShipmentGuide(id, 2);
    }

    @Test
    void laBandejaPasaLosFiltrosYLaPaginacionAlServicio() {
        IncidentView fila = new IncidentView(UUID.randomUUID(), UUID.randomUUID(), "NX-1", 1, "4PX", "TRK", "FPX_Q_IP",
                "marca", true, "OPEN", null, null, null, null);
        when(incidents.page("4PX", "OPEN", 1, 10)).thenReturn(new PageImpl<>(List.of(fila)));

        PageResponse<IncidentView> pagina = bandeja.list(1, 10, "4PX", "OPEN").getBody();

        assertThat(pagina.items()).containsExactly(fila);
    }

    @Test
    void resolverPasaLaNotaYQuienLoCierra() {
        UUID id = UUID.randomUUID();
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("admin-7");

        bandeja.resolve(auth, id, new ResolveRequest("hecho"));
        bandeja.resolve(auth, id, null);

        verify(incidents).resolve(id, "hecho", "admin-7");
        verify(incidents).resolve(id, null, "admin-7");
    }
}
