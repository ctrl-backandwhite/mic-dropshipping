package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.FulfillmentResult;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.TrackingSnapshot;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressClient;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * El modo simulado NO puede actuar en producción.
 *
 * <p>El mock inventa una guía ({@code YT<hex>YE}) y hace avanzar el tracking solo hasta "entregado". Eso
 * es justo lo que se quiere en desarrollo y un desastre en producción: si caducan las credenciales o
 * alguien deja {@code enabled=false}, la plataforma daría por entregados pedidos que nunca salieron y
 * mandaría al cliente el correo de entrega. Se comprobó en real — un pedido rechazado por el carrier
 * acabó marcado como DELIVERED con una guía inexistente.
 */
class YunExpressMockGuardTest {

    /** El nombre con el que YunExpress se identifica como transportista. */
    private static final String YUN_NAME = "YUNEXPRESS";

    private YunExpressFulfillmentService serviceOn(String... activeProfiles) {
        CarrierShippingZoneRepository zones = mock(CarrierShippingZoneRepository.class);
        CustomsValuationService customs = mock(CustomsValuationService.class);
        YunExpressClient client = mock(YunExpressClient.class);
        lenient().when(zones.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(eq(YUN_NAME), anyString()))
                .thenReturn(Optional.empty());
        lenient().when(customs.valuate(anyString(), anyInt(), anyInt(), anyList())).thenReturn(
                new CustomsValuation("ES", TaxMode.DDP, 1000, false, OverThresholdPolicy.ALLOW, 0, false, "", false));
        lenient().when(client.hasCredentials()).thenReturn(false);

        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(activeProfiles);
        YunExpressFulfillmentService service = new YunExpressFulfillmentService(zones, client, customs,
                new CustomsDutyLinesService(null), null, null, environment, null, null,
                new OrderDeclaration(null, new CustomsDutyLinesService(null)),
                mock(com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel.class));
        ReflectionTestUtils.setField(service, "enabled", false);
        ReflectionTestUtils.setField(service, "mockStageMinutes", 2L);
        return service;
    }

    private static Order placeOrder() {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber("NX-1784936692-7159");
        order.setShippingCountry("ES");
        // Con su transportista y su canal: sin ellos la guía —simulada o no— ya no se emite.
        order.setShippingCarrier("YUNEXPRESS");
        order.setShippingChannelCode("FZZXR");
        order.setItems(new ArrayList<>());
        return order;
    }

    @Test
    void inProductionNoWaybillIsMadeUp() {
        YunExpressFulfillmentService service = serviceOn("pro");
        Order order = placeOrder();

        assertThatThrownBy(() -> service.createShipment(order)).isInstanceOf(FulfillmentFailure.class)
                .hasMessageContaining("no se generan envíos simulados");
    }

    @Test
    void notInPreproductionEither() {
        YunExpressFulfillmentService service = serviceOn("pre");
        Order order = placeOrder();

        assertThatThrownBy(() -> service.createShipment(order)).isInstanceOf(FulfillmentFailure.class);
    }

    @Test
    void isATransientFailureSoItRecoversWhenTheServiceReturns() {
        YunExpressFulfillmentService service = serviceOn("pro");
        Order order = placeOrder();

        // Transitorio a propósito: si mañana se arreglan las credenciales, el envío debe salir sin que
        // nadie tenga que rehabilitarlo a mano.
        assertThatThrownBy(() -> service.createShipment(order))
                .asInstanceOf(InstanceOfAssertFactories.type(FulfillmentFailure.class)).matches(f -> !f.isPermanent());
    }

    @Test
    void inProductionTrackingDoesNotAdvanceOnItsOwn() {
        YunExpressFulfillmentService service = serviceOn("pro");

        // Una hora larga después del despacho: con el mock, esto ya estaría "entregado".
        TrackingSnapshot snap = service.track("YT000000000000YE", Instant.now().minusSeconds(7200), "ES");

        assertThat(snap.currentStatus()).isEqualTo(OrderStatus.FORWARDED);
        assertThat(snap.steps()).isEmpty();
    }

    @Test
    void inLocalTheMockStillWorksSoTheFlowCanBeTested() {
        YunExpressFulfillmentService service = serviceOn("local");

        FulfillmentResult result = service.createShipment(placeOrder());

        assertThat(result.trackingNumber()).startsWith("YT").endsWith("YE");
        assertThat(service.track(result.trackingNumber(), Instant.now().minusSeconds(7200), "ES").currentStatus())
                .isEqualTo(OrderStatus.DELIVERED);
    }
}
