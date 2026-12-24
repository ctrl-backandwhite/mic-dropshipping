package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantOptionEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider.FulfillmentResult;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.orders.domain.repository.PaymentRepository;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressClient;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.YunExpressRequests;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Alta de envíos en YunExpress: qué se manda, qué se guarda y cómo se clasifica un rechazo.
 *
 * <p>Esta es la frontera en la que un pedido pasa a "despachado". Dar por despachado lo que el carrier no
 * aceptó deja al cliente con un número de seguimiento que no existe, así que aquí NO se tolera el fallo:
 * se propaga clasificado (transitorio = se reintenta solo; permanente = alguien tiene que tocar algo).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov04YunExpressShipmentTest {

    /** El nombre con el que YunExpress se identifica como transportista. */
    private static final String YUN_NAME = "YUNEXPRESS";

    private static final String PATH_CREATE = "/v1/order/package/create";
    private static final String PATH_SUBSCRIBE = "/v1/track-service/subscribe-by-order";
    private static final String PATH_PRICE_TRIAL = "/v1/price-trial/get";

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
    /** Por defecto admite todo (un simulacro no hace nada); las pruebas del canal le dicen lo contrario. */
    @Mock
    ShipmentChannel shipmentChannel;

    private final ObjectMapper mapper = new ObjectMapper();
    private static final String SENDER_PHONE = "+34600000000";

    private YunExpressFulfillmentService service;

    @BeforeEach
    void setUp() {
        service = new YunExpressFulfillmentService(zoneRepository, client, customsValuation,
                new CustomsDutyLinesService(null), productRepository, currencyRateService, new MockEnvironment(), null,
                null, new OrderDeclaration(productRepository, new CustomsDutyLinesService(null)), shipmentChannel);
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
        ReflectionTestUtils.setField(service, "senderPhone", SENDER_PHONE);

        when(client.hasCredentials()).thenReturn(true);
        when(zoneRepository.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(eq(YUN_NAME), anyString()))
                .thenReturn(Optional.of(CarrierShippingZoneEntity.builder().carrier(YUN_NAME).countryCode("ES")
                        .countryName("España").zone("EU").baseCents(500).perKgCents(1000).etaMinDays(5).etaMaxDays(12)
                        .enabled(true).build()));
        when(customsValuation.valuate(anyString(), anyInt(), anyInt(), anyList())).thenReturn(valuation(false));
        when(client.post(eq(PATH_SUBSCRIBE), any(Object.class))).thenReturn(ok("{\"success\":true}"));
    }

    /**
     * Valoración de un destino de la UE, donde el prepago se pide con el servicio {@code V1}.
     *
     * <p>El código del servicio viaja en la valoración porque desde v149 sale de la fila del PAÍS y no de
     * una constante: hay destinos —Emiratos, Arabia Saudí, Canadá, México— donde el transportista prepaga
     * y NO hay que pedirle nada, porque el canal ya va DDP por contrato. Dejarlo nulo aquí sería describir
     * uno de esos, y entonces no debe pedirse ningún extra.
     */
    private static CustomsValuation valuation(boolean deMinimisExceeded) {
        return new CustomsValuation("ES", TaxMode.DDP, 4500, deMinimisExceeded, OverThresholdPolicy.ALLOW, 0, false, "",
                true, "V1");
    }

    private JsonNode ok(String raw) {
        try {
            return mapper.readTree(raw);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static OrderItem line(int qty, int unitPriceCents) {
        OrderItem item = new OrderItem();
        item.setProductId(UUID.randomUUID()); // cada línea es un producto distinto (para contar artículos)
        item.setQuantity(qty);
        item.setUnitPriceCents(unitPriceCents);
        item.setTitleSnapshot("Cotton T-shirt");
        item.setProductTitleZh("棉T恤");
        item.setSkuSnapshot("SKU-1");
        return item;
    }

    /**
     * Da por declarable el producto de una línea, salvo que el test haya puesto ya el suyo.
     *
     * <p>Sin ficha en el catálogo la línea sale sin partida arancelaria ni peso, y desde que un envío con
     * la declaración incompleta se corta antes de llamar al transportista, estos pedidos de prueba ni
     * siquiera llegarían a la parte que quieren comprobar. El producto por defecto es el mínimo declarable;
     * los tests que miran QUÉ se declara siguen poniendo el suyo y este no lo pisa.
     */
    private void declarable(OrderItem item) {
        Optional<ProductEntity> alreadySet = productRepository.findById(item.getProductId());
        if (alreadySet != null && alreadySet.isPresent()) {
            return;
        }
        // 500 g a propósito: es el peso que ParcelAggregator da por supuesto cuando el producto no lo
        // trae, así que el reparto en bultos sale igual que cuando estos pedidos no tenían ficha y las
        // cuentas de peso que comprueban los tests siguen valiendo.
        ProductEntity product = ProductEntity.builder().externalId("1000019252366").source("1688").hsCode("610910")
                .weightGrams(500).build();
        product.setId(item.getProductId());
        when(productRepository.findById(item.getProductId())).thenReturn(Optional.of(product));
    }

    private Order placeOrder(OrderItem... items) {
        for (OrderItem item : items) {
            declarable(item);
        }
        Order order = new Order();
        order.setId(UUID.fromString("11112222-3333-4444-5555-666677778888"));
        order.setOrderNumber("NX-1");
        order.setCurrency("USD");
        order.setShippingCountry("ES");
        // Un pedido con su transportista y su canal anotados, que es lo que ya no se puede omitir: sin
        // canal la guía no se emite, y la configuración dejó de ser una vía de escape.
        order.setShippingCarrier(YUN_NAME);
        order.setShippingChannelCode("BPA");
        order.setShippingFullName("Ana López");
        order.setShippingLine1("Calle Mayor 1");
        order.setShippingCity("Zaragoza");
        order.setShippingPostalCode("50001");
        order.setSubtotalCents(5000);
        order.setDiscountCents(500);
        order.setItems(new ArrayList<>(List.of(items)));
        return order;
    }

    private static ArgumentCaptor<Object> payloadCaptor() {
        return ArgumentCaptor.forClass(Object.class);
    }

    // ── Alta correcta ────────────────────────────────────────────────────────────────────────────

    @Test
    void theShipmentIsCreatedOnlyWithTheWaybillFromTheCarrier() {
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(ok("""
                {"success":true,"result":{"waybill_number":"YT2621101299000001","tracking_number":"LX1ES"}}"""));

        FulfillmentResult result = service.createShipment(placeOrder(line(1, 1200)));

        assertThat(result.fulfillmentRef()).isEqualTo("YT2621101299000001");
        assertThat(result.trackingNumber()).isEqualTo("LX1ES");
        assertThat(result.etaMaxDays()).isEqualTo(12);
    }

    @Test
    void eachParcelRequestsItsWaybillWithADifferentCustomerNumber() {
        // El carrier rechaza dos guías con el mismo customer_order_number: sin el sufijo por bulto, el
        // segundo envío de un pedido repartido nunca se crearía.
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 1200);
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"),
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-B\"}}"));

        List<FulfillmentResult> results = service.createShipments(placeOrder(line(3, 1000)));

        assertThat(results).hasSize(2);
        assertThat(results).extracting(FulfillmentResult::fulfillmentRef).containsExactly("YT-A", "YT-B");
        assertThat(results).extracting(FulfillmentResult::sequenceNo).containsExactly(1, 2);
        ArgumentCaptor<Object> captor = payloadCaptor();
        verify(client, times(2)).post(eq(PATH_CREATE), captor.capture());
        assertThat(captor.getAllValues()).extracting(p -> ((YunExpressRequests.CreateShipment) p).customerOrderNumber())
                .containsExactly("NX-1-1", "NX-1-2");
    }

    @Test
    void eachWaybillStoresTheRealWeightAndValueOfItsParcel() {
        // Si el envío no guarda su peso/valor, el cliente ve ceros y aduana no cuadra con la etiqueta.
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 1200);
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"),
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-B\"}}"));

        List<FulfillmentResult> results = service.createShipments(placeOrder(line(3, 1000)));

        assertThat(results).extracting(FulfillmentResult::weightGrams).containsExactly(1000, 500);
        // El pedido lleva 5,00 $ de descuento: se prorratea entre las 3 unidades (1,67 + 1,67 + 1,66) y cada
        // bulto declara su mercancía NETA (2 x 8,33 = 16,66 y 8,34), no el precio de lista (20,00 y 10,00).
        // ES no cobra sobre lo declarado en esta prueba (sin reglas de país): no se añade porte ni derechos.
        assertThat(results).extracting(FulfillmentResult::declaredValueCents).containsExactly(1666, 834);
        assertThat(results).extracting(FulfillmentResult::productCode).containsOnly("BPA");
    }

    @Test
    void theDeclaredValueCapIsNetAndDiscountIsNotSubtractedTwice() {
        // 2 unidades de 80,00 de lista (160,00) con 20,00 de descuento total y 10,00 de porte: lo declarado es
        // 140,00 + 10,00 = 150,00, por debajo del tope de 155,00: UN bulto. Qué se rompería: con el descuento restado
        // dos veces (las unidades ya llegan netas) se declararía 130,00 + 10,00 y la guía no cuadraría con lo cobrado; con
        // el precio de lista, 160,00 + 10,00 partiría un bulto que cabe.
        when(customsValuation.declaredValueRule(anyString()))
                .thenReturn(new CustomsValuationService.DeclaredValueRule(true, 15500));
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));
        Order order = placeOrder(line(2, 8000));
        order.setSubtotalCents(16000);
        order.setDiscountCents(2000);
        order.setShippingCents(1000);
        order.setCustomsDutyCents(0);
        order.setChargedFreightCents(1000);
        order.setChargedDutyCents(0);

        List<FulfillmentResult> results = service.createShipments(order);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).declaredValueCents()).isEqualTo(15000);
    }

    @Test
    void inTheEuTheWaybillDeclaresWhatTheBuyerPaysWithoutTax() {
        // NX-1796735158-7081 (botas a España): 7,95 $ de mercancía, 15,99 $ de porte y 5,43 $ de derechos.
        // Se declaraban 7,95 $ y YunExpress liquidó el 21 % de eso en vez del 21 % de 29,37 $.
        when(customsValuation.declaredValueRule(anyString()))
                .thenReturn(new CustomsValuationService.DeclaredValueRule(true, 15500));
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));
        Order order = placeOrder(line(1, 795));
        order.setDiscountCents(0);
        order.setShippingCents(2142);
        order.setCustomsDutyCents(543);
        order.setChargedFreightCents(1599);
        order.setChargedDutyCents(543);

        List<FulfillmentResult> results = service.createShipments(order);

        assertThat(results).extracting(FulfillmentResult::declaredValueCents).containsExactly(2937);
        ArgumentCaptor<Object> captor = payloadCaptor();
        verify(client).post(eq(PATH_CREATE), captor.capture());
        YunExpressRequests.CreateShipment sent = (YunExpressRequests.CreateShipment) captor.getValue();
        assertThat(sent.declarationInfo()).hasSize(1);
        assertThat(sent.declarationInfo().get(0).unitPrice()).isEqualByComparingTo("29.37");
    }

    @Test
    void aParcelThatWouldHitTheCapWithAddOnsIsSplitNotBlocked() {
        // Dos artículos de 140 $ caben juntos en el peso del canal (sin tope de peso en la prueba) pero con el
        // porte y los derechos declararían 308 $ en un solo paquete: el transportista rechaza desde 155 $.
        // Se parten en dos guías y ninguna alcanza el tope; la compra no se bloquea.
        when(customsValuation.declaredValueRule(anyString()))
                .thenReturn(new CustomsValuationService.DeclaredValueRule(true, 15500));
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"),
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-B\"}}"));
        Order order = placeOrder(line(1, 14000), line(1, 14000));
        order.setDiscountCents(0);
        order.setShippingCents(1599 + 1000);
        order.setCustomsDutyCents(1000);
        order.setChargedFreightCents(1599);
        order.setChargedDutyCents(1000);

        List<FulfillmentResult> results = service.createShipments(order);

        assertThat(results).hasSize(2);
        assertThat(results).extracting(FulfillmentResult::declaredValueCents)
                .allSatisfy(v -> assertThat(v).isLessThan(15500));
        // Nada se pierde: 280 $ de mercancía + 15,99 $ de porte + 10 $ de derechos.
        assertThat(results.stream().mapToInt(FulfillmentResult::declaredValueCents).sum()).isEqualTo(30599);
    }

    @Test
    void withAChannelFixedInConfigNoRateSimulationIsWasted() {
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));

        service.createShipment(placeOrder(line(1, 1000)));

        verify(client, never()).get(eq(PATH_PRICE_TRIAL), any(), any());
    }

    // ── Rechazos y fallos ────────────────────────────────────────────────────────────────────────

    @Test
    void aChannelRuleRejectionIsPermanentAndNotRetried() {
        // 02039171 = el bulto no cumple las reglas del canal: reintentarlo solo llena el log.
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(ok("""
                {"success":false,"code":"02039171","msg":"Order rule verification failed"}"""));
        Order order = placeOrder(line(1, 1000));

        assertThatThrownBy(() -> service.createShipment(order))
                .asInstanceOf(InstanceOfAssertFactories.type(FulfillmentFailure.class))
                .matches(FulfillmentFailure::isPermanent);
    }

    @Test
    void aRejectionWithUnknownCodeIsRetried() {
        // Rendirse de más deja un envío sin crear que nadie vuelve a intentar.
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":false,\"code\":\"09999999\",\"msg\":\"vaya\"}"));
        Order order = placeOrder(line(1, 1000));

        assertThatThrownBy(() -> service.createShipment(order))
                .asInstanceOf(InstanceOfAssertFactories.type(FulfillmentFailure.class)).matches(f -> !f.isPermanent());
    }

    @Test
    void aNetworkFailureOnCreateIsTransientAsItMayHaveBeenCreated() {
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenThrow(new IllegalStateException("connection reset"));
        Order order = placeOrder(line(1, 1000));

        assertThatThrownBy(() -> service.createShipment(order))
                .asInstanceOf(InstanceOfAssertFactories.type(FulfillmentFailure.class)).matches(f -> !f.isPermanent());
    }

    @Test
    void aSuccessfulReplyWithoutWaybillDoesNotMarkTheOrderShipped() {
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"\"}}"));
        Order order = placeOrder(line(1, 1000));

        assertThatThrownBy(() -> service.createShipment(order)).isInstanceOf(FulfillmentFailure.class)
                .hasMessageContaining("no devolvió número de guía");
    }

    /**
     * Medio pedido despachado es peor que ninguno: el pedido entero falla y lo mira un humano. Pero la
     * guía del primer bulto YA existe y está pagada, así que viaja dentro del fallo para que se persista.
     *
     * <p>Antes se perdía: la excepción del segundo bulto se llevaba por delante la del primero, que no se
     * guardaba en ninguna parte. El comentario de este mismo test decía que «las guías creadas se anulan
     * desde el panel» — y no se podía, porque el panel no las veía.
     */
    @Test
    void aParcelWithoutWaybillFailsTheOrderButKeepsTheIssuedOne() {
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 1200);
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"),
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"\"}}"));
        Order order = placeOrder(line(3, 1000));

        assertThatThrownBy(() -> service.createShipments(order)).isInstanceOf(PartialShipmentException.class)
                .hasCauseInstanceOf(FulfillmentFailure.class)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(PartialShipmentException.class))
                .satisfies(e -> assertThat(e.alreadyCreated()).extracting(FulfillmentResult::trackingNumber)
                        .containsExactly("YT-A"));
    }

    // ── Suscripción al push de trazabilidad ──────────────────────────────────────────────────────

    @Test
    void aPushSubscriptionFailureDoesNotVoidACreatedShipment() {
        // El paquete ya está dado de alta; perder la suscripción es degradación (queda el sondeo).
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));
        when(client.post(eq(PATH_SUBSCRIBE), any(Object.class))).thenThrow(new IllegalStateException("subscribe down"));
        Order order = placeOrder(line(1, 1000));

        assertThatCode(() -> service.createShipment(order)).doesNotThrowAnyException();
    }

    @Test
    void aRejectedSubscriptionDoesNotVoidTheShipmentEither() {
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));
        when(client.post(eq(PATH_SUBSCRIBE), any(Object.class)))
                .thenReturn(ok("{\"success\":false,\"code\":\"1\",\"msg\":\"nope\"}"));

        assertThat(service.createShipment(placeOrder(line(1, 1000))).fulfillmentRef()).isEqualTo("YT-A");
    }

    @Test
    void withPushDisabledNoWaybillIsSubscribed() {
        ReflectionTestUtils.setField(service, "trackingSubscriptionEnabled", false);

        service.subscribeTracking("YT-A");

        verify(client, never()).post(eq(PATH_SUBSCRIBE), any(Object.class));
    }

    // ── Aduana ───────────────────────────────────────────────────────────────────────────────────

    @Test
    void theIntrinsicGoodsValueIsDeclaredNotTheOrderTotal() {
        // Declarar de menos es infradeclaración; declarar el total (con envío/impuesto) hace que el
        // transportista liquide impuesto de más a cargo del comercio.
        OrderItem item = line(1, 4500);
        ProductEntity product = ProductEntity.builder().externalId("1000019252366").source("1688").hsCode("610910")
                .weightGrams(300).build();
        product.setId(item.getProductId());
        when(productRepository.findById(item.getProductId())).thenReturn(Optional.of(product));

        service.declarationFor(placeOrder(item));

        // El valor declarado es el de la mercancía, y el bulto que lo ampara lleva UNA partida arancelaria. El bulto se
        // mide en NETO (19-dic-2026): 45,00 de la línea menos los 5,00 de descuento del pedido.
        verify(customsValuation).valuate("ES", 4500, 0, List.of(new DutyParcel(4000, 1)));
    }

    @Test
    void iossIsSentOnlyWhenTheOrderIsWithinTheDeMinimisThreshold() {
        ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
        Order order = placeOrder(line(1, 4500));

        YunExpressRequests.CreateShipment belowThreshold = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(false));
        YunExpressRequests.CreateShipment aboveThreshold = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(true));

        assertThat(belowThreshold.customsNumber()).isNotNull();
        assertThat(belowThreshold.customsNumber().iossCode()).isEqualTo("IM2760000742");
        // Por encima de 150 € el régimen IOSS no aplica: mandarlo hace que la aduana rechace la liquidación.
        assertThat(aboveThreshold.customsNumber()).isNull();
    }

    /**
     * El IOSS es el número de la ventanilla única del IVA de la UE: solo vale para destinos de la UE. México también va
     * DDP, pero su impuesto lo prepaga el transportista por la línea contratada, sin IOSS (20-dic-2026).
     */
    @Test
    void iossIsNotSentOutsideTheEuEvenIfTheShipmentIsDdp() {
        ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
        CustomsValuation mexico = new CustomsValuation("MX", TaxMode.DDP, 4500, false, OverThresholdPolicy.ALLOW, 0,
                false, "", true, null);

        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "THPHR", mexico);

        assertThat(payload.customsNumber()).isNull();
    }

    /** En DDU el IVA lo paga el destinatario: declarar nuestro IOSS diría que ya lo cobramos nosotros. */
    @Test
    void underDduIossIsNotSent() {
        ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
        CustomsValuation ddu = new CustomsValuation("ES", TaxMode.DDU, 4500, false, OverThresholdPolicy.ALLOW, 0, false,
                "", false, null);

        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "THPHR", ddu);

        assertThat(payload.customsNumber()).isNull();
    }

    @Test
    void withoutAConfiguredIossTheCustomsBlockIsNotBuilt() {
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.customsNumber()).isNull();
    }

    // ── El canal que eligió el cliente ───────────────────────────────────────────────────────────

    @Test
    void theWaybillIsIssuedOnTheChannelTheCustomerChose() {
        // Entre el pedido y el despacho la tarifa cambia: recalcular «el más barato» ahora sería cobrar
        // una forma de envío y usar otra, con otro plazo del prometido.
        Order order = placeOrder(line(1, 4500));
        order.setShippingChannelCode("FZZXR");

        YunExpressRequests.CreateShipment payload = service.createPayload(order, ParcelSpec.ofWeight(500),
                service.channelFor(order), valuation(false));

        assertThat(payload.productCode()).isEqualTo("FZZXR");
    }

    @Test
    void withoutOrderChannelNoConfigOrCheapestOneIsMadeUp() {
        // Lo que se rompía: sin canal anotado se usaba el `product-code` de configuración o `cheapestRate`
        // —«el más barato de ahora»—, sin mirar qué llevaba el pedido: un reloj con pila acababa por una
        // línea sin batería, o una taza por la de ropa, y el almacén lo rechazaba con el pedido cobrado.
        Order order = placeOrder(line(1, 4500));
        order.setShippingChannelCode(null);

        assertThatThrownBy(() -> service.channelFor(order))
                .isInstanceOfSatisfying(FulfillmentFailure.class, f -> assertThat(f.isPermanent()).isTrue())
                .hasMessageStartingWith(FulfillmentFailure.INADMISSIBLE_CHANNEL);
        verify(client, never()).get(eq(PATH_PRICE_TRIAL), any(), any());
    }

    // ── Revalidación del canal antes de emitir ───────────────────────────────────────────────────

    @Test
    void beforeIssuingItAsksWhetherTheOrderHasChannelAndCarrier() {
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));
        Order order = placeOrder(line(1, 1000));

        service.createShipments(order);

        verify(shipmentChannel).requireChannel(order, YUN_NAME);
    }

    @Test
    void ifTheOrderHasNoChannelTheCarrierIsNotCalled() {
        Order order = placeOrder(line(1, 1000));
        org.mockito.Mockito.doThrow(FulfillmentFailure.inadmissibleChannel("NX-1", "sin canal")).when(shipmentChannel)
                .requireChannel(order, YUN_NAME);

        assertThatThrownBy(() -> service.createShipments(order)).isInstanceOf(FulfillmentFailure.class)
                .hasMessageStartingWith(FulfillmentFailure.INADMISSIBLE_CHANNEL);
        verify(client, never()).post(eq(PATH_CREATE), any(Object.class));
    }

    @Test
    void everyParcelIsRevalidatedBeforeIssuingAny() {
        // Con dos bultos, si el SEGUNDO no es admisible no debe haberse emitido ya la guía del primero:
        // esa guía está pagada y habría que anularla a mano. Se comprueba TODO antes de crear nada.
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 1200);
        Order order = placeOrder(line(3, 1000));
        org.mockito.Mockito.doNothing().doThrow(FulfillmentFailure.inadmissibleChannel("NX-1", "bulto 2"))
                .when(shipmentChannel).require(eq(order), eq(YUN_NAME), any());

        assertThatThrownBy(() -> service.createShipments(order)).isInstanceOf(FulfillmentFailure.class)
                .hasMessageStartingWith(FulfillmentFailure.INADMISSIBLE_CHANNEL);
        verify(shipmentChannel, times(2)).require(eq(order), eq(YUN_NAME), any());
        verify(client, never()).post(eq(PATH_CREATE), any(Object.class));
    }

    @Test
    void simulatedAlsoRevalidatesAndStoresTheOrderChannelNotConfig() {
        ReflectionTestUtils.setField(service, "enabled", false);
        Order order = placeOrder(line(1, 1000));
        order.setShippingChannelCode("FZZXR");

        List<FulfillmentResult> results = service.createShipments(order);

        assertThat(results).extracting(FulfillmentResult::productCode).containsExactly("FZZXR");
        verify(shipmentChannel).require(eq(order), eq(YUN_NAME), any());
    }

    // ── Prepago del IVA por el transportista ─────────────────────────────────────────────────────
    //
    // La tienda vende DDP: cobra el IVA al cliente y nadie le reclama nada al recibir. Para que eso se
    // cumpla, YunExpress tiene que liquidarlo con SU IOSS, y ese servicio se pide envío a envío con el
    // extra `V1` (云途预缴). Sin él, el envío se despacha como si nadie hubiera pagado el impuesto y
    // quien acaba pagándolo en destino es el cliente —que ya pagó en la tienda—.

    @Test
    void requestsVatPrepaymentForDdpShipmentsWithinTheThreshold() {
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.extraServices()).hasSize(1);
        assertThat(payload.extraServices().getFirst().extraCode()).isEqualTo("V1");
        assertThat(payload.extraServices().getFirst().extraValue()).isEqualTo("云途预缴");
    }

    @Test
    void noPrepaymentIsRequestedAboveTheDeMinimisThreshold() {
        // Por encima de 150 EUR el régimen simplificado deja de aplicar: el despacho es formal y el
        // prepago del transportista no tiene dónde liquidarse.
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(true));

        assertThat(payload.extraServices()).isNullOrEmpty();
    }

    @Test
    void noPrepaymentIsRequestedForDestinationsWithoutAPrepayScheme() {
        // El servicio V1 liquida el IVA de la UE con el IOSS del transportista: fuera de ahí no hay nada
        // que prepagar. Y TODOS los destinos activos están en DDP, así que sin este filtro se pediría
        // también para Estados Unidos o Brasil y el alta del envío fallaría.
        CustomsValuation outsideTheEu = new CustomsValuation("US", TaxMode.DDP, 4500, false, OverThresholdPolicy.ALLOW,
                0, false, "", false);

        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", outsideTheEu);

        assertThat(payload.extraServices()).isNullOrEmpty();
    }

    @Test
    void noPrepaymentIsRequestedWhenTheRecipientPaysTheTax() {
        // DDU: el impuesto lo paga el destinatario. Pedir prepago aquí lo cobraría dos veces.
        CustomsValuation ddu = new CustomsValuation("MX", TaxMode.DDU, 4500, false, OverThresholdPolicy.ALLOW, 0, false,
                "", true);

        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", ddu);

        assertThat(payload.extraServices()).isNullOrEmpty();
    }

    @Test
    void thePrepaymentCanBeTurnedOffWithoutTouchingCode() {
        // Si la cuenta del transportista no tiene el servicio dado de alta, mandarlo hace fallar la
        // creación del envío. Vaciar el código lo desactiva sin desplegar.
        ReflectionTestUtils.setField(service, "prepaidVatServiceCode", "");

        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.extraServices()).isNullOrEmpty();
    }

    // ── Constancia de lo declarado ───────────────────────────────────────────────────────────────

    @Test
    void theWaybillArchivesTheSameDeclarationSentToTheCarrier() {
        // Antes solo quedaba el RESULTADO (guía, canal, peso y valor): ante un rechazo de aduana no había
        // forma de comprobar qué se declaró sin entrar al panel del transportista.
        OrderItem item = line(2, 1500);
        ProductEntity product = ProductEntity.builder().externalId("1000019252366").source("1688").hsCode("610910")
                .weightGrams(400).customsMaterial("cotton").customsUsage("daily use").build();
        product.setId(item.getProductId());
        when(productRepository.findById(item.getProductId())).thenReturn(Optional.of(product));
        when(client.post(eq(PATH_CREATE), any(Object.class)))
                .thenReturn(ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"));

        List<FulfillmentResult> results = service.createShipments(placeOrder(item));

        ArgumentCaptor<Object> captor = payloadCaptor();
        verify(client).post(eq(PATH_CREATE), captor.capture());
        YunExpressRequests.CreateShipment sent = (YunExpressRequests.CreateShipment) captor.getValue();
        FulfillmentProvider.ShipmentDeclaration archived = results.get(0).declaration();
        assertThat(archived.receiver().firstName()).isEqualTo(sent.receiver().firstName());
        assertThat(archived.receiver().lastName()).isEqualTo(sent.receiver().lastName());
        assertThat(archived.receiver().countryCode()).isEqualTo("ES");
        assertThat(archived.receiver().city()).isEqualTo("Zaragoza");
        assertThat(archived.receiver().addressLines()).isEqualTo(sent.receiver().addressLines());
        assertThat(archived.lines()).hasSameSizeAs(sent.declarationInfo());
        assertThat(archived.lines().get(0).nameEn()).isEqualTo("Cotton T-shirt");
        assertThat(archived.lines().get(0).nameLocal()).isEqualTo("棉T恤");
        assertThat(archived.lines().get(0).hsCode()).isEqualTo("610910");
        assertThat(archived.lines().get(0).quantity()).isEqualTo(2);
        assertThat(archived.lines().get(0).material()).isEqualTo("cotton");
        // Los PID que viajan en declaration_info son los mismos que quedan archivados.
        assertThat(sent.declarationInfo().get(0).mpid()).isEqualTo("NX036-1000019252366");
        assertThat(sent.declarationInfo().get(0).nspid()).isEqualTo("1688-1000019252366");
        assertThat(archived.lines().get(0).mpid()).isEqualTo(sent.declarationInfo().get(0).mpid());
        assertThat(archived.lines().get(0).nspid()).isEqualTo(sent.declarationInfo().get(0).nspid());
    }

    @Test
    void eachParcelArchivesOnlyTheUnitsTravellingInIt() {
        // La declaración de una guía tiene que cuadrar con lo que hay dentro de ESE paquete: archivar el
        // pedido entero en los dos bultos haría creer que se declaró el doble de mercancía.
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 1200);
        when(client.post(eq(PATH_CREATE), any(Object.class))).thenReturn(
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-A\"}}"),
                ok("{\"success\":true,\"result\":{\"waybill_number\":\"YT-B\"}}"));

        List<FulfillmentResult> results = service.createShipments(placeOrder(line(3, 1000)));

        assertThat(results.get(0).declaration().lines()).singleElement()
                .extracting(FulfillmentProvider.DeclaredLine::quantity).isEqualTo(2);
        assertThat(results.get(1).declaration().lines()).singleElement()
                .extracting(FulfillmentProvider.DeclaredLine::quantity).isEqualTo(1);
    }

    @Test
    void theRecipientIsBuiltFromTheOrderAddressWithUppercaseCountry() {
        Order order = placeOrder(line(1, 1000));
        order.setShippingCountry("es");
        order.setShippingLine2("  ");

        YunExpressRequests.CreateShipment payload = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(false));

        assertThat(payload.receiver().countryCode()).isEqualTo("ES");
        assertThat(payload.receiver().firstName()).isEqualTo("Ana");
        assertThat(payload.receiver().lastName()).isEqualTo("López");
        // Una línea 2 en blanco no debe ocupar una línea de la etiqueta.
        assertThat(payload.receiver().addressLines()).containsExactly("Calle Mayor 1");
    }

    // ── Campos opcionales del alta (v192): remitente, plataforma, pago, numero de casa y declaracion ────────

    @Test
    void theSenderIsNx036LlcAndThePlatformIsTheShop() {
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.sender().firstName()).isEqualTo("NX036 LLC");
        assertThat(payload.sender().company()).isEqualTo("NX036 LLC");
        assertThat(payload.sender().countryCode()).isEqualTo("US");
        assertThat(payload.sender().province()).isEqualTo("WY");
        assertThat(payload.sender().city()).isEqualTo("Sheridan");
        assertThat(payload.sender().addressLines()).containsExactly("30 N Gould St, Ste R");
        assertThat(payload.sender().postalCode()).isEqualTo("82801");
        assertThat(payload.sender().email()).isEqualTo("support@nx036.com");
        assertThat(payload.sender().phoneNumber()).isEqualTo(SENDER_PHONE);
        assertThat(payload.platform().platformName()).isEqualTo("NX036");
        assertThat(payload.platform().salePlatformUrl()).isEqualTo("https://nx036.com");
        assertThat(payload.platform().email()).isEqualTo("support@nx036.com");
        assertThat(payload.platform().goodsType()).isEqualTo("W");
    }

    /**
     * Lo que paso el 11-dic-2026: la guia viajaba sin el telefono del remitente, YunExpress la rechazaba con
     * «sender.phone_number required» y el pedido cobrado se quedaba sin guia. Ahora no se llega a llamar.
     */
    @ParameterizedTest
    @CsvSource({"senderPhone,YUNEXPRESS_SENDER_PHONE", "senderFirstName,YUNEXPRESS_SENDER_FIRST_NAME",
            "senderCountryCode,YUNEXPRESS_SENDER_COUNTRY", "senderProvince,YUNEXPRESS_SENDER_PROVINCE",
            "senderCity,YUNEXPRESS_SENDER_CITY", "senderAddress,YUNEXPRESS_SENDER_ADDRESS",
            "senderPostalCode,YUNEXPRESS_SENDER_POSTAL_CODE"})
    void withoutAMandatorySenderFieldTheCarrierIsNotCalled(String field, String variable) {
        ReflectionTestUtils.setField(service, field, "  ");
        Order order = placeOrder(line(1, 1000));

        assertThatThrownBy(() -> service.createShipments(order)).isInstanceOfSatisfying(FulfillmentFailure.class, f -> {
            // Permanente: cae en la bandeja con aviso, en vez de gastar intentos en silencio.
            assertThat(f.kind()).isEqualTo(FulfillmentFailure.Kind.PERMANENT);
            assertThat(f.getMessage()).startsWith(FulfillmentFailure.INCOMPLETE_SENDER).contains(variable);
        });
        verify(client, never()).post(eq(PATH_CREATE), any(Object.class));
    }

    @Test
    void aCompleteSenderIsMissingNothing() {
        assertThat(service.senderGaps()).isEmpty();
    }

    @Test
    void theShopOrderNumberIsSentAsPlatformOrderNumber() {
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.orderNumbers().platformOrderNumber()).isEqualTo("NX-1");
    }

    @Test
    void aStripePaymentDeclaresPlatformAndTransaction() {
        PaymentRepository payments = mock(PaymentRepository.class);
        ReflectionTestUtils.setField(service, "paymentRepository", payments);
        Order order = placeOrder(line(1, 4500));
        when(payments.findByOrderIdOrderByCreatedAtDesc(order.getId())).thenReturn(List.of(
                Payment.builder().provider("stripe").providerRef("pi_fallido").status(PaymentStatus.FAILED).build(),
                Payment.builder().provider("stripe").providerRef("pi_3Abc").status(PaymentStatus.SUCCEEDED).build()));

        YunExpressRequests.CreateShipment payload = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(false));

        assertThat(payload.payment().payPlatform()).isEqualTo("Stripe");
        assertThat(payload.payment().payTransaction()).isEqualTo("pi_3Abc");
    }

    @Test
    void aPaypalPaymentDeclaresPaypal() {
        PaymentRepository payments = mock(PaymentRepository.class);
        ReflectionTestUtils.setField(service, "paymentRepository", payments);
        Order order = placeOrder(line(1, 4500));
        when(payments.findByOrderIdOrderByCreatedAtDesc(order.getId())).thenReturn(List
                .of(Payment.builder().provider("paypal").providerRef("CAP-1").status(PaymentStatus.SUCCEEDED).build()));

        YunExpressRequests.CreateShipment payload = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(false));

        assertThat(payload.payment().payPlatform()).isEqualTo("PayPal");
        assertThat(payload.payment().payTransaction()).isEqualTo("CAP-1");
    }

    @Test
    void paidByWalletNoPaymentIsDeclared() {
        PaymentRepository payments = mock(PaymentRepository.class);
        ReflectionTestUtils.setField(service, "paymentRepository", payments);
        Order order = placeOrder(line(1, 4500));
        when(payments.findByOrderIdOrderByCreatedAtDesc(order.getId())).thenReturn(List
                .of(Payment.builder().provider("wallet").providerRef("w-1").status(PaymentStatus.SUCCEEDED).build()));

        YunExpressRequests.CreateShipment payload = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(false));

        assertThat(payload.payment()).isNull();
    }

    @Test
    void withoutExternalPaymentNoPaymentIsDeclared() {
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 4500)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.payment()).isNull();
    }

    @Test
    void theHouseNumberIsSentSeparatelyAndAppendedToAddressLineOne() {
        Order order = placeOrder(line(1, 1000));
        order.setShippingLine1("Calle Mayor");
        order.setShippingHouseNumber("12B");
        order.setShippingLine2("Piso 3");

        YunExpressRequests.CreateShipment payload = service.createPayload(order, ParcelSpec.ofWeight(500), "BPA",
                valuation(false));

        assertThat(payload.receiver().houseNumber()).isEqualTo("12B");
        assertThat(payload.receiver().addressLines()).containsExactly("Calle Mayor 12B", "Piso 3");
    }

    @Test
    void withoutAHouseNumberTheStreetIsSentAsIs() {
        YunExpressRequests.CreateShipment payload = service.createPayload(placeOrder(line(1, 1000)),
                ParcelSpec.ofWeight(500), "BPA", valuation(false));

        assertThat(payload.receiver().houseNumber()).isNull();
        assertThat(payload.receiver().addressLines()).containsExactly("Calle Mayor 1");
    }

    @Test
    void theDeclarationHasUnbrandedOriginSalePriceAndManufacturer() {
        OrderItem item = line(2, 1250);
        Order order = placeOrder(item);
        ProductEntity product = ProductEntity.builder().externalId("1000019252366").source("1688").hsCode("610910")
                .weightGrams(500).brand("某某服饰厂").countryOfOrigin("CN")
                .supplier(SupplierEntity.builder().name("Yiwu Fashion Factory").build()).build();
        product.setId(item.getProductId());
        when(productRepository.findById(item.getProductId())).thenReturn(Optional.of(product));

        YunExpressRequests.DeclarationLine line = service
                .createPayload(order, ParcelSpec.ofWeight(500), "BPA", valuation(false)).declarationInfo().getFirst();

        // La columna brand del catalogo es la fabrica de 1688: jamas se declara como marca.
        assertThat(line.brand()).isEqualTo("Unbranded");
        assertThat(line.originCountry()).isEqualTo("CN");
        assertThat(line.manufacturerCountry()).isEqualTo("CN");
        assertThat(line.manufacturerName()).isEqualTo("Yiwu Fashion Factory");
        assertThat(line.sellingPrice()).isEqualByComparingTo(line.unitPrice());
        assertThat(line.sellingPrice()).isEqualByComparingTo("12.5");
    }

    @Test
    void theManufacturingMethodComesFromTheTariffLineChapter() {
        assertThat(YunExpressFulfillmentService.fabricOf("6109100000")).isEqualTo("K");
        assertThat(YunExpressFulfillmentService.fabricOf("61.09.10")).isEqualTo("K");
        assertThat(YunExpressFulfillmentService.fabricOf("6205200000")).isEqualTo("W");
        assertThat(YunExpressFulfillmentService.fabricOf("9102190000")).isNull();
        assertThat(YunExpressFulfillmentService.fabricOf(null)).isNull();
    }

    @Test
    void aKnittedTShirtLineDeclaresK() {
        YunExpressRequests.DeclarationLine line = service
                .createPayload(placeOrder(line(1, 1000)), ParcelSpec.ofWeight(500), "BPA", valuation(false))
                .declarationInfo().getFirst();

        assertThat(line.fabricCreationMethod()).isEqualTo("K");
    }

    @Test
    void theSpecificationIsTheEnglishVariantOmittedIfUntranslated() {
        OrderItem item = line(1, 1000);
        UUID variantId = UUID.randomUUID();
        item.setVariantId(variantId);
        Order order = placeOrder(item);
        ProductVariantEntity variant = new ProductVariantEntity();
        variant.setId(variantId);
        variant.setOptions(Map.of("颜色", "黑色"));
        VariantValueEntity value = VariantValueEntity.builder().valueZh("黑色").value("negro")
                .translations(List.of(VariantValueTranslationEntity.builder().language("en").value("Black").build()))
                .build();
        VariantOptionEntity axis = VariantOptionEntity.builder().nameZh("颜色").name("Color").values(List.of(value))
                .build();
        ProductEntity product = ProductEntity.builder().externalId("1").source("1688").hsCode("610910").weightGrams(500)
                .variants(new ArrayList<>(List.of(variant))).variantOptions(List.of(axis)).build();
        product.setId(item.getProductId());
        when(productRepository.findById(item.getProductId())).thenReturn(Optional.of(product));

        YunExpressRequests.DeclarationLine withTranslation = service
                .createPayload(order, ParcelSpec.ofWeight(500), "BPA", valuation(false)).declarationInfo().getFirst();
        assertThat(withTranslation.spec()).isEqualTo("Black");

        // Sin traduccion al ingles no se manda nada: jamas chino ni el idioma de la ficha.
        value.setTranslations(List.of());
        YunExpressRequests.DeclarationLine withoutTranslation = service
                .createPayload(order, ParcelSpec.ofWeight(500), "BPA", valuation(false)).declarationInfo().getFirst();
        assertThat(withoutTranslation.spec()).isNull();
    }

    @Test
    void theArchivedCopyShowsTheSameBrandAndOriginAsTransmitted() {
        YunExpressRequests.DeclarationLine line = service
                .createPayload(placeOrder(line(1, 1000)), ParcelSpec.ofWeight(500), "BPA", valuation(false))
                .declarationInfo().getFirst();
        YunExpressRequests.Receiver receptor = new YunExpressRequests.Receiver("Ana", "Lopez", "ES", "Z", "Zaragoza",
                List.of("Calle Mayor 1"), "50001", "+34600000000", "a@b.c");

        FulfillmentProvider.DeclaredLine archived = YunExpressFulfillmentService.declaredCopy(receptor, List.of(line))
                .lines().getFirst();

        assertThat(archived.brand()).isEqualTo("Unbranded");
        assertThat(archived.originCountry()).isEqualTo(line.originCountry());
    }
}
