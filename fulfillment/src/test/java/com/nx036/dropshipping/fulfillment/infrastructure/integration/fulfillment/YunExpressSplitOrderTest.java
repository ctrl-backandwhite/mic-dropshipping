package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.FulfillmentResult;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressClient;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressRequests;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La emisión de guías de un pedido DIVIDIDO por clase: los bolsos salen por una línea general y los relojes con
 * pila por la línea de batería, cada bulto con su guía y SU canal (19-dic-2026).
 *
 * <p>Qué se rompería en producción: emitir los dos bultos por el canal del pedido. La línea general rechaza el
 * reloj con pila en el almacén con el pedido ya cobrado, o la de batería cobra de más lo que se vendió por la
 * barata. Y si la emisión repartiera distinto que la cotización, el derecho por partida y bulto cobrado no sería el
 * liquidado.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class YunExpressSplitOrderTest {

    private static final String YUN_NAME = "YUNEXPRESS";
    private static final String PATH_CREATE = "/v1/order/package/create";
    private static final String PATH_SUBSCRIBE = "/v1/track-service/subscribe-by-order";

    @Mock
    CarrierShippingZoneRepository zoneRepository;
    @Mock
    YunExpressClient client;
    @Mock
    CustomsValuationService customsValuation;
    @Mock
    ProductRepository productRepository;
    @Mock
    CurrencyRateService currencyRateService;
    @Mock
    ShipmentChannel shipmentChannel;
    @Mock
    CarrierChannelLimitService channelLimits;

    private final ObjectMapper mapper = new ObjectMapper();
    private YunExpressFulfillmentService service;

    @BeforeEach
    void setUp() {
        service = new YunExpressFulfillmentService(zoneRepository, client, customsValuation,
                new CustomsDutyLinesService(null), productRepository, currencyRateService, new MockEnvironment(),
                channelLimits, null, new OrderDeclaration(productRepository, new CustomsDutyLinesService(null)),
                shipmentChannel);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "productCode", "BPA");
        ReflectionTestUtils.setField(service, "productGroupCode", "");
        ReflectionTestUtils.setField(service, "labelType", "PDF");
        ReflectionTestUtils.setField(service, "iossNumber", "");
        ReflectionTestUtils.setField(service, "defaultTaxMode", "DDP");
        ReflectionTestUtils.setField(service, "trackingSubscriptionEnabled", true);
        ReflectionTestUtils.setField(service, "trackingSubscribeType", "A");
        ReflectionTestUtils.setField(service, "quoteTimeoutSeconds", 5L);
        ReflectionTestUtils.setField(service, "volumetricDivisor", 6000.0);
        ReflectionTestUtils.setField(service, "volumetricMinCm3", 6000.0);
        ReflectionTestUtils.setField(service, "mockStageMinutes", 2L);
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 0);
        ReflectionTestUtils.setField(service, "maxParcelValueCents", 0);
        ReflectionTestUtils.setField(service, "maxParcelUnits", 0);
        ReflectionTestUtils.setField(service, "senderPhone", "+34600000000");
        when(client.hasCredentials()).thenReturn(true);
        when(zoneRepository.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(eq(YUN_NAME), anyString()))
                .thenReturn(Optional.of(CarrierShippingZoneEntity.builder().carrier(YUN_NAME).countryCode("ES")
                        .countryName("España").zone("EU").baseCents(500).perKgCents(1000).etaMinDays(5).etaMaxDays(12)
                        .enabled(true).build()));
        when(customsValuation.valuate(anyString(), anyInt(), anyInt(), anyList())).thenReturn(new CustomsValuation("ES",
                TaxMode.DDP, 4500, false, OverThresholdPolicy.ALLOW, 0, false, "", true, "V1"));
        when(client.post(eq(PATH_SUBSCRIBE), any(Object.class))).thenReturn(ok("{\"success\":true}"));
        // Las dos líneas llevan 2 kg por bulto y dividen el volumen entre 8000, como en el contrato.
        for (String channel : List.of("THPHR", "THZXR")) {
            when(channelLimits.resolve(eq(YUN_NAME), eq(channel), anyString())).thenReturn(new ChannelLimit(channel,
                    "ES", 2000, 8000, 0, 0, 0, 0, false, CarrierChannelLimitService.LimitSource.CHANNEL));
        }
    }

    private JsonNode ok(String raw) {
        try {
            return mapper.readTree(raw);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private OrderItem line(String hs, String battery, int grams, int length, int width, int height, int quantity,
            int cents) {
        UUID id = UUID.randomUUID();
        ProductEntity product = ProductEntity.builder().externalId("1000019252366").source("1688").hsCode(hs)
                .batteryType(battery).weightGrams(grams).lengthMm(length).widthMm(width).heightMm(height).build();
        product.setId(id);
        when(productRepository.findById(id)).thenReturn(Optional.of(product));
        OrderItem item = new OrderItem();
        item.setProductId(id);
        item.setQuantity(quantity);
        item.setUnitPriceCents(cents);
        item.setTitleSnapshot("Item " + hs);
        item.setProductTitleZh("商品");
        item.setSkuSnapshot("SKU-" + hs);
        return item;
    }

    /** El pedido del caso real: dos bolsos y dos relojes con pila, con el plan ya guardado. */
    private Order splitOrder() {
        Order order = new Order();
        order.setId(UUID.fromString("11112222-3333-4444-5555-666677778888"));
        order.setOrderNumber("NX-1");
        order.setCurrency("USD");
        order.setShippingCountry("ES");
        order.setShippingCarrier(YUN_NAME);
        order.setShippingChannelCode("THPHR");
        order.setShippingFullName("Ana López");
        order.setShippingLine1("Calle Mayor 1");
        order.setShippingCity("Zaragoza");
        order.setShippingPostalCode("50001");
        order.setItems(new ArrayList<>(List.of(line("420222", "NONE", 350, 280, 200, 110, 2, 3000),
                line("910211", "LITHIUM_BUTTON", 60, 120, 100, 80, 2, 1500))));
        order.setShippingGroups(new ArrayList<>(
                List.of(new OrderShippingGroup(ParcelClass.GENERAL, YUN_NAME, "THPHR", "Global general", 600),
                        new OrderShippingGroup(ParcelClass.BATERIA, YUN_NAME, "THZXR", "Global battery", 990))));
        return order;
    }

    @Test
    void theSplitOrderIsDividedByClassOneParcelOfBagsAndOneOfWatches() {
        List<ParcelSplitter.Bin> parcels = service.splitOrderBins(splitOrder()).bins();

        assertThat(parcels).hasSize(2);
        assertThat(parcels.get(0).spec().withBattery()).as("el primero es el general").isFalse();
        assertThat(parcels.get(0).units()).hasSize(2);
        assertThat(parcels.get(1).spec().withBattery()).as("el segundo es el de batería").isTrue();
        assertThat(parcels.get(1).units()).hasSize(2);
    }

    @Test
    void eachParcelLeavesWithTheChannelOfItsClass() {
        Order order = splitOrder();
        List<ParcelSplitter.Bin> parcels = service.splitOrderBins(order).bins();

        assertThat(service.channelFor(order, parcels.get(0))).isEqualTo("THPHR");
        assertThat(service.channelFor(order, parcels.get(1))).isEqualTo("THZXR");
    }

    @Test
    void withoutPlanAllParcelsGoThroughTheOrderChannel() {
        Order order = splitOrder();
        order.setShippingGroups(new ArrayList<>());
        order.setShippingChannelCode("THZXR");

        List<ParcelSplitter.Bin> parcels = service.splitOrderBins(order).bins();

        // Un solo canal con divisor 8000: los bolsos no pueden compartir bulto con los relojes (2.100 g facturables)
        // y salen igualmente dos bultos, ambos por el único canal del pedido.
        assertThat(parcels).hasSize(2);
        assertThat(parcels).allSatisfy(b -> assertThat(service.channelFor(order, b)).isEqualTo("THZXR"));
    }

    @Test
    void eachParcelWaybillIsRequestedAndVerifiedAgainstItsClassChannel() {
        Order order = splitOrder();
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"),
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-B\"}}"));

        List<FulfillmentResult> results = service.createShipments(order);

        assertThat(results).hasSize(2);
        assertThat(results).extracting(FulfillmentResult::sequenceNo).containsExactly(1, 2);
        // order_shipment.product_code guarda el canal de cada guía: por aquí se sabe qué línea llevó cada bulto.
        assertThat(results).extracting(FulfillmentResult::productCode).containsExactly("THPHR", "THZXR");
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(client, times(2)).post(eq(PATH_CREATE), captor.capture());
        assertThat(captor.getAllValues()).extracting(p -> ((YunExpressRequests.CreateShipment) p).productCode())
                .containsExactly("THPHR", "THZXR");
        // Cada bulto se verifica contra el canal de SU clase, no contra el del pedido.
        verify(shipmentChannel).require(eq(order), eq(YUN_NAME), any(ParcelSplitter.Bin.class), eq("THPHR"));
        verify(shipmentChannel).require(eq(order), eq(YUN_NAME), any(ParcelSplitter.Bin.class), eq("THZXR"));
    }
}
