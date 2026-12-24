package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingIncident;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingStep;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Lo que el comprador ve de los hitos del país de destino.
 *
 * <p>Dos fallos que se pagaron con un correo equivocado:
 * <ul>
 * <li>«Collected at Cargo Terminal» (14-dic-2026, pedido real a Zaragoza) se avisaba como «Tu pedido está listo
 * para recoger · Pásate a por él con tu documento de identidad», con el paquete aún en el aeropuerto. Es la
 * terminal de carga recogiendo el bulto de la aerolínea: el paquete ha llegado al país, nada más.</li>
 * <li>«Pending payment of customs taxes» en un destino DDP decía «está en la aduana, no tienes que hacer nada».
 * En DDP el impuesto ya está pagado: si la aduana lo pide es una anomalía que tiene que mirar el equipo, y al
 * comprador no se le cuenta. En DDU (Colombia) sí es lo normal.</li>
 * </ul>
 */
class YunExpressDestinationMilestonesTest {

    private YunExpressFulfillmentService service;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        CustomsValuationService customs = mock(CustomsValuationService.class);
        when(customs.taxModeFor("ES")).thenReturn(TaxMode.DDP);
        when(customs.taxModeFor("CO")).thenReturn(TaxMode.DDU);
        service = new YunExpressFulfillmentService(null, null, customs, new CustomsDutyLinesService(null), null, null,
                null, null, null, new OrderDeclaration(null, new CustomsDutyLinesService(null)), null);
    }

    private TrackingSnapshot snapshot(String eventsJson, String country) throws IOException {
        return service.toSnapshot(mapper.readTree(eventsJson), country);
    }

    @Test
    void theCargoTerminalLeavesTheParcelInDestinationCountryNotAtPickup() throws IOException {
        // El orden real del pedido NX-1796511884-7570 en PRE: aduana de importación y, siete minutos después,
        // la terminal de carga. La fase que queda es «ha llegado a tu país».
        TrackingSnapshot snap = snapshot("""
                [
                  {"track_node_code":"MAIN_LINE_DEPART","process_content":"International flight has departed",
                   "process_utc_time":"2026-12-13T04:50:00Z"},
                  {"track_node_code":"CUSTOMS_PROCESSING","process_content":"Start Customs Clearence",
                   "process_utc_time":"2026-12-14T10:29:45Z"},
                  {"track_node_code":"PICKUP_CARGO_TERMINAL","process_content":"Collected at Cargo Terminal",
                   "process_utc_time":"2026-12-14T10:36:20Z"}
                ]""", "ES");

        assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_DESTINO);
        assertThat(snap.steps()).extracting(TrackingStep::phase).containsExactly(ShipmentPhase.EN_TRANSITO,
                ShipmentPhase.EN_ADUANA, ShipmentPhase.EN_DESTINO);
        assertThat(snap.incidents()).isEmpty();
    }

    @Test
    void pendingTaxesUnderDdpDoNotMoveTheParcelAndOpenAnIncidentForTheTeam() throws IOException {
        TrackingSnapshot snap = snapshot("""
                [
                  {"track_node_code":"CUSTOMS_PROCESSING","process_content":"Start Customs Clearence",
                   "process_utc_time":"2026-12-14T10:29:45Z"},
                  {"track_node_code":"TAXES_PAYABLE","process_content":"Pending payment of customs taxes",
                   "process_utc_time":"2026-12-14T11:00:00Z"}
                ]""", "ES");

        // La fase sigue en aduana por el hito anterior: el de impuestos no la mueve ni da lugar a otro aviso.
        assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(snap.steps().get(1).phase()).isNull();
        // «De nuestros datos» = el comprador no recibe el aviso de incidencia; el equipo sí, por correo.
        assertThat(snap.incidents()).singleElement().satisfies(i -> {
            assertThat(i.code()).isEqualTo("TAXES_PAYABLE");
            assertThat(i.ourFault()).isTrue();
            assertThat(i.cause()).contains("DDP");
        });
    }

    @Test
    void pendingTaxesUnderDduAreTheUsualCustoms() throws IOException {
        TrackingSnapshot snap = snapshot("""
                [
                  {"track_node_code":"TAXES_PAYABLE","process_content":"Pending payment of customs taxes",
                   "process_utc_time":"2026-12-14T11:00:00Z"}
                ]""", "CO");

        assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_ADUANA);
        assertThat(snap.incidents()).extracting(TrackingIncident::code).isEmpty();
    }
}
