package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseRepository;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierRateService;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxClient;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxErrorCode;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxRequests;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FourPxResponse;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El proveedor de 4PX, el segundo transportista.
 *
 * <p>Lo que aquí se defiende no es que las llamadas se construyan bien —eso lo dice el compilador— sino
 * las decisiones que, si se toman al revés, <b>no dan ningún error</b> y cuestan dinero o clientes:
 *
 * <ul>
 *   <li>un transportista apagado que aun así se ofrece en el checkout y luego no puede emitir la guía;</li>
 *   <li>una guía <b>duplicada y pagada</b> porque el reintento no comprobó si el envío ya existía;</li>
 *   <li>vender impuestos incluidos por un canal que no los liquida, y que se los reclamen al comprador;</li>
 *   <li>declarar en la moneda del pedido en vez de la del destino;</li>
 *   <li>anunciar la mercancía a su almacén sin la guía interna con la que la va a reconocer;</li>
 *   <li>contarle al comprador por correo que la aduana china ha retenido su pedido.</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("4PX · el segundo transportista, conviviendo con el primero")
class FourPxFulfillmentServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Mock
    CarrierShippingZoneRepository zones;
    @Mock
    FourPxClient client;
    @Mock
    CustomsValuationService customsValuation;
    @Mock
    CurrencyRateService currencies;
    @Mock
    CarrierChannelLimitService limits;
    @Mock
    CarrierRateService rates;
    @Mock
    SupplierPurchaseRepository purchases;
    @Mock
    ProductRepository products;
    /** Un simulacro no hace nada: admite todo. Las pruebas de la revalidación le dicen lo contrario. */
    @Mock
    ShipmentChannel shipmentChannel;

    private FourPxFulfillmentService service;

    @BeforeEach
    void prepare() {
        service = new FourPxFulfillmentService(zones, client, customsValuation, new OrderDeclaration(products),
                currencies, limits, rates, purchases, shipmentChannel);
        turnOn();
        // Sin volumétrico y sin mínimo facturable, que es lo que publica la línea 联邮通 (A6 declara
        // billing_volume_weight = N): así el peso facturable es el real y las cifras se leen.
        org.mockito.Mockito.lenient().when(limits.volumeCap(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new CarrierChannelLimitService.VolumeCap(8000, 2000));
        when(limits.resolve(anyString(), anyString(), anyString())).thenReturn(new ChannelLimit("QC", "KE", 30000, 0, 0,
                0, 0, 0, false, CarrierChannelLimitService.LimitSource.EXACT));
        when(currencies.toUsd(any(), eq("CNY"))).thenAnswer(
                i -> ((BigDecimal) i.getArgument(0)).divide(new BigDecimal("7.00"), 4, java.math.RoundingMode.HALF_UP));
        when(currencies.toUsd(any(), eq("USD"))).thenAnswer(i -> i.getArgument(0));
        when(currencies.usdTo(any(), eq("EUR")))
                .thenAnswer(i -> ((BigDecimal) i.getArgument(0)).multiply(new BigDecimal("0.90")));
    }

    private void turnOn() {
        ReflectionTestUtils.setField(service, "enabled", true);
        // Los @Value no los inyecta nadie en una prueba unitaria, y el freno de ritmo con intervalo 0
        // queda desactivado: hay que fijarlo al valor real para probar que frena.
        ReflectionTestUtils.setField(service, "trackMinIntervalMinutes", 30L);
        when(client.hasCredentials()).thenReturn(true);
    }

    private void turnOff() {
        ReflectionTestUtils.setField(service, "enabled", false);
    }

    private void covers(String country) {
        CarrierShippingZoneEntity z = new CarrierShippingZoneEntity();
        z.setCarrier(FourPxFulfillmentService.NAME);
        z.setCountryCode(country);
        z.setCountryName("País " + country);
        z.setZone("Z1");
        z.setBaseCents(900);
        z.setPerKgCents(450);
        z.setEtaMinDays(7);
        z.setEtaMaxDays(14);
        z.setEnabled(true);
        when(zones.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(FourPxFulfillmentService.NAME, country))
                .thenReturn(Optional.of(z));
        when(zones.findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(FourPxFulfillmentService.NAME))
                .thenReturn(List.of(z));
    }

    private FourPxResponse response(String json) {
        try {
            return FourPxResponse.of(JSON.readTree(json), JSON);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ================================================================ cobertura

    @Nested
    @DisplayName("Cobertura")
    class Coverage {

        /**
         * El fallo que esto evita no se ve: con la cobertura ya sembrada y el interruptor en falso, decir
         * que llega haría que el checkout ofreciera 4PX, cobrara su porte y después no pudiera emitir ni
         * una guía — con el pedido ya pagado.
         */
        @Test
        void switchedOffReachesNowhere() {
            covers("KE");
            turnOff();

            assertThat(service.isSupported("KE")).isFalse();
            assertThat(service.supportedCountries()).isEmpty();
            assertThat(service.quote("KE", ParcelSpec.ofWeight(250)).supported()).isFalse();
        }

        @Test
        void withoutCredentialsItReachesNowhereEither() {
            covers("KE");
            when(client.hasCredentials()).thenReturn(false);

            assertThat(service.isSupported("KE")).isFalse();
            assertThat(service.supportedCountries()).isEmpty();
        }

        @Test
        void switchedOnCoversWhatItsTableSaysAndNothingElse() {
            covers("KE");

            assertThat(service.isSupported("KE")).isTrue();
            assertThat(service.isSupported("ES")).isFalse();
            assertThat(service.supportedCountries()).singleElement()
                    .extracting(ShippingCarrier.SupportedCountry::countryCode).isEqualTo("KE");
        }

        @Test
        void itIsCalledFOURPXAndThatIsWhatIsStoredOnTheOrder() {
            assertThat(service.name()).isEqualTo("FOURPX");
        }
    }

    // ================================================================ cotización

    @Nested
    @DisplayName("Cotización")
    class Quote {

        private void withSavedRate(String country, String channel, String rmb) {
            CarrierRateEntity t = new CarrierRateEntity();
            t.setCarrier(FourPxFulfillmentService.NAME);
            t.setChannelCode(channel);
            t.setCountryCode(country);
            t.setChannelName("LYT " + channel);
            t.setMinDays(7);
            t.setMaxDays(12);
            when(rates.channelsOf(FourPxFulfillmentService.NAME, country)).thenReturn(List.of(channel));
            when(rates.rateFor(eq(FourPxFulfillmentService.NAME), eq(channel), eq(country), anyInt()))
                    .thenReturn(Optional.of(t));
            when(rates.freightRmb(eq(FourPxFulfillmentService.NAME), eq(channel), eq(country), anyInt()))
                    .thenReturn(Optional.of(new BigDecimal(rmb)));
        }

        /**
         * La tarifa guardada es la vía normal, y aquí más que con el otro transportista: la cotización de
         * 4PX <b>no existe en su entorno de pruebas</b>, así que sin tabla medida no hay precio.
         */
        @Test
        void quotesWithTheSavedRateWithoutCallingTheCarrier() {
            covers("KE");
            withSavedRate("KE", "QC", "56.00");

            ShippingQuote q = service.quote("KE", ParcelSpec.ofWeight(250));

            // 56 RMB / 7 = 8,00 USD
            assertThat(q.supported()).isTrue();
            assertThat(q.amountUsdCents()).isEqualTo(800);
            assertThat(q.options()).singleElement().satisfies(o -> {
                assertThat(o.code()).isEqualTo("QC");
                assertThat(o.etaMaxDays()).isEqualTo(12);
            });
            verify(client, never()).call(anyString(), anyString(), any(), any());
        }

        @Test
        void aChannelNotInTheContractIsNotOffered() {
            covers("KE");
            withSavedRate("KE", "QC", "56.00");
            ReflectionTestUtils.setField(service, "allowedProductCodes", "A6");

            assertThat(service.quote("KE", ParcelSpec.ofWeight(250)).options()).isEmpty();
        }

        /**
         * Sin tarifa y sin cotización en vivo —el caso real contra su entorno de pruebas— el checkout no
         * puede quedarse sin respuesta: eso dejaría la venta sin cerrar. Responde la tarifa de reserva.
         */
        @Test
        void withoutRateOrQuoteTheFallbackOneAnswersInsteadOfNothing() {
            covers("KE");
            when(rates.channelsOf(anyString(), anyString())).thenReturn(List.of());
            when(client.call(anyString(), anyString(), any(), any()))
                    .thenThrow(new FulfillmentFailure(FulfillmentFailure.Kind.PERMANENT, "solo producción"));

            ShippingQuote q = service.quote("KE", ParcelSpec.ofWeight(1000));

            // 900 de base + 450 por kg sobre 1 kg
            assertThat(q.supported()).isTrue();
            assertThat(q.amountUsdCents()).isEqualTo(1350);
            assertThat(q.options()).isEmpty();
        }

        /** Su {@code data} llega como CADENA con un array JSON dentro en esta interfaz, no como objeto. */
        @Test
        void theLiveQuoteIsReadEvenIfItsDataComesAsAString() {
            FourPxResponse r = response("{\"result\":\"1\",\"data\":\"[{\\\"logistics_product_code\\\":\\\"QC\\\","
                    + "\\\"lump_sum_fee\\\":\\\"70.00\\\",\\\"estimated_time\\\":\\\"3 - 7\\\"}]\"}");

            assertThat(service.optionsOf(r, "KE")).singleElement().satisfies(o -> {
                assertThat(o.code()).isEqualTo("QC");
                assertThat(o.amountUsdCents()).isEqualTo(1000);
                assertThat(o.etaMinDays()).isEqualTo(3);
                assertThat(o.etaMaxDays()).isEqualTo(7);
            });
        }

        @Test
        void theLeadTimeIsReadAsARangeAndWithoutItNothingIsPromised() {
            assertThat(FourPxFulfillmentService.deadlineOf("3 - 7")).containsExactly(3, 7);
            assertThat(FourPxFulfillmentService.deadlineOf("7")).containsExactly(7, 7);
            // Cero es «no lo sé», no «llega hoy»: es lo que el resto de la plataforma entiende por vacío.
            assertThat(FourPxFulfillmentService.deadlineOf("")).containsExactly(0, 0);
            assertThat(FourPxFulfillmentService.deadlineOf(null)).containsExactly(0, 0);
            assertThat(FourPxFulfillmentService.deadlineOf("pronto")).containsExactly(0, 0);
        }

        /**
         * El volumétrico solo entra donde el canal lo factura. Cobrarlo donde el transportista no lo cobra
         * encarece el envío al cliente por un dato que dice lo contrario.
         */
        @Test
        void volumetricOnlyAppliesWhereTheChannelBillsIt() {
            ParcelSpec bulky = new ParcelSpec(500, 400, 300, 200, false);

            assertThat(service.chargeableWeightGrams(bulky, "QC", "KE")).isEqualTo(500);

            when(limits.resolve(anyString(), anyString(), anyString())).thenReturn(new ChannelLimit("A6", "KE", 30000,
                    6000, 0, 0, 0, 0, false, CarrierChannelLimitService.LimitSource.EXACT));

            // 40 x 30 x 20 cm = 24.000 cm³ / 6000 = 4 kg
            assertThat(service.chargeableWeightGrams(bulky, "A6", "KE")).isEqualTo(4000);
            assertThat(service.billableWeight(bulky, "A6", "KE")).isEqualTo(4000);
        }
    }

    // ================================================================ impuestos

    @Nested
    @DisplayName("Impuestos y moneda")
    class Taxes {

        /**
         * La decisión más cara del canal. {@code duty_type=F} (DDP_Platform) es el único modo en el que
         * 4PX liquida el IVA, y <b>no está confirmado para la cuenta</b>. Mandarlo donde no está
         * habilitado no falla de forma visible: el envío sale, nadie liquida, y se lo reclaman al
         * comprador en su puerta después de habérselo cobrado aquí.
         */
        @Test
        void whileUnconfirmedEverythingGoesDduAndDdpIsNotSold() {
            assertThat(service.dutyTypeOf("ES")).isEqualTo("U");
            assertThat(service.taxModeFor("ES")).isEqualTo(TaxMode.DDU);
        }

        @Test
        void taxIncludedIsSoldOnlyWhereConfirmedInWriting() {
            ReflectionTestUtils.setField(service, "ddpCountries", "es, de");

            assertThat(service.dutyTypeOf("ES")).isEqualTo("F");
            assertThat(service.taxModeFor("de")).isEqualTo(TaxMode.DDP);
            assertThat(service.dutyTypeOf("KE")).isEqualTo("U");
            assertThat(service.taxModeFor("KE")).isEqualTo(TaxMode.DDU);
        }

        /** Su regla, y provoca rechazos si se mezcla: EUR dentro de la Unión, USD fuera. */
        @Test
        void theDeclaredCurrencyIsDecidedByDestinationNotByTheOrder() {
            assertThat(FourPxFulfillmentService.declaredCurrency("ES")).isEqualTo("EUR");
            assertThat(FourPxFulfillmentService.declaredCurrency("hr")).isEqualTo("EUR");
            assertThat(FourPxFulfillmentService.declaredCurrency("KE")).isEqualTo("USD");
            assertThat(FourPxFulfillmentService.declaredCurrency("GB")).isEqualTo("USD");
            assertThat(FourPxFulfillmentService.declaredCurrency(null)).isEqualTo("USD");
        }

        @Test
        void theTariffLineTravelsWithDigitsOnly() {
            assertThat(FourPxFulfillmentService.digitsOnly("6109.10.00")).isEqualTo("61091000");
            assertThat(FourPxFulfillmentService.digitsOnly("6109100000")).isEqualTo("6109100000");
            // Sin dígitos no se manda un campo vacío: se omite, que es lo que admite su validador.
            assertThat(FourPxFulfillmentService.digitsOnly("sin partida")).isNull();
            assertThat(FourPxFulfillmentService.digitsOnly(null)).isNull();
        }
    }

    // ================================================================ crear envío

    @Nested
    @DisplayName("Crear el envío")
    class CreateShipment {

        private final UUID productId = UUID.randomUUID();

        private Order placeOrder(String country) {
            ProductEntity p = new ProductEntity();
            p.setId(productId);
            p.setHsCode("6109.10.00");
            p.setCountryOfOrigin("CN");
            p.setPackageWeightGrams(300);
            p.setBrand("义乌市甜甜服饰");
            when(products.findById(productId)).thenReturn(Optional.of(p));

            OrderItem item = new OrderItem();
            item.setProductId(productId);
            item.setQuantity(2);
            item.setUnitPriceCents(1500);
            item.setDeclaredDescription("Cotton t-shirt");
            item.setDeclaredDescriptionZh("棉质T恤");
            item.setSkuSnapshot("SKU-1");

            Order o = new Order();
            o.setId(UUID.randomUUID());
            o.setOrderNumber("NX-900");
            o.setCurrency("USD");
            o.setShippingCountry(country);
            o.setShippingFullName("Ana López");
            o.setShippingLine1("Calle Mayor 1");
            o.setShippingLine2("Piso 3");
            o.setShippingCity("Nairobi");
            o.setShippingPostalCode("00100");
            o.setShippingPhone("+254700000000");
            o.setShippingChannelCode("QC");
            o.setSubtotalCents(3000);
            o.setItems(new ArrayList<>(List.of(item)));
            return o;
        }

        private ParcelSplitter.Bin parcel() {
            return new ParcelSplitter.Bin(List.of(new ParcelSplitter.Unit(0, 300, 1500, 0, 0, 0, false),
                    new ParcelSplitter.Unit(0, 300, 1500, 0, 0, 0, false)), ParcelSpec.ofWeight(600), 3000);
        }

        /**
         * 4PX declara en NETO, bulto y línea, igual que YunExpress (19-dic-2026): lo declarado es lo que el comprador paga
         * por la mercancía sin su impuesto. Antes el bulto iba con un valor y las líneas con el precio de lista; y la
         * línea se buscaba por el índice del artículo en las líneas ya fusionadas.
         */
        @Test
        void declaresTheParcelAndEachLineNet() {
            Order o = placeOrder("KE");
            o.setDiscountCents(500);
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            ParcelSplitter.Bin bin = service.splitOrderBins(o).getFirst();

            FourPxRequests.Parcel packageBox = service.registrationBody(o, bin, "NX-900-1", "QC").parcelList()
                    .getFirst();

            // 2 camisetas de 15,00 con 5,00 de descuento: 25,00 en el bulto y 12,50 por unidad.
            assertThat(packageBox.parcelValue()).isEqualByComparingTo("25.00");
            assertThat(packageBox.declareProductInfo().getFirst().declareUnitPriceExport())
                    .isEqualByComparingTo("12.50");
            assertThat(packageBox.declareProductInfo().getFirst().declareUnitPriceImport())
                    .isEqualByComparingTo("12.50");
        }

        /** El IOSS es de la UE: fuera de ella (aquí Kenia, y lo mismo México) no se declara aunque esté configurado. */
        @Test
        void iossDoesNotTravelOutsideTheEu() {
            ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
            Order o = placeOrder("KE");
            withPurchaseInTransit(o);
            when(customsValuation.valuate(anyString(), anyInt(), anyInt(), any())).thenReturn(new CustomsValuation("KE",
                    TaxMode.DDP, 3000, false, OverThresholdPolicy.ALLOW, 0, false, null, true));
            ParcelSplitter.Bin bin = service.splitOrderBins(o).getFirst();

            assertThat(service.registrationBody(o, bin, "NX-900-1", "QC").iossNo()).isNull();
        }

        /** Dentro de la UE, en DDP y bajo la franquicia, el IOSS configurado sí viaja. */
        @Test
        void iossTravelsInTheEuUnderDdpBelowTheAllowance() {
            ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
            Order o = placeOrder("ES");
            withPurchaseInTransit(o);
            when(customsValuation.valuate(anyString(), anyInt(), anyInt(), any())).thenReturn(new CustomsValuation("ES",
                    TaxMode.DDP, 3000, false, OverThresholdPolicy.ALLOW, 0, false, null, true));
            ParcelSplitter.Bin bin = service.splitOrderBins(o).getFirst();

            assertThat(service.registrationBody(o, bin, "NX-900-1", "QC").iossNo()).isEqualTo("IM2760000742");
        }

        private void withoutSpecialValuation(String country) {
            when(customsValuation.valuate(anyString(), anyInt(), anyInt(), any())).thenReturn(new CustomsValuation(
                    country, TaxMode.DDU, 3000, false, OverThresholdPolicy.ALLOW, 0, false, null, false));
        }

        private void withPurchaseInTransit(Order o) {
            SupplierPurchaseEntity purchase = new SupplierPurchaseEntity();
            purchase.setOrderId(o.getId());
            purchase.setDomesticCarrier("YUNDA");
            purchase.setDomesticTracking("YD123456789");
            purchase.setCreatedAt(Instant.now());
            when(purchases.findByOrderId(o.getId())).thenReturn(List.of(purchase));
        }

        /**
         * La diferencia operativa de fondo con el otro transportista: 4PX RECIBE la mercancía, así que no
         * se le puede pedir la guía hasta saber con qué paquete chino le va a llegar.
         */
        @Test
        void doesNotIssueAWaybillUntilTheGoodsAreOnTheWayToTheWarehouse() {
            Order o = placeOrder("KE");
            SupplierPurchaseEntity withoutWaybill = new SupplierPurchaseEntity();
            withoutWaybill.setOrderId(o.getId());
            when(purchases.findByOrderId(o.getId())).thenReturn(List.of(withoutWaybill));

            assertThat(service.readyToShip(o)).isFalse();

            withPurchaseInTransit(o);
            assertThat(service.readyToShip(o)).isTrue();
        }

        /**
         * Con dos proveedores y uno sin enviar, la mercancía está a medias. Anunciar media mercancía
         * arranca el reloj del seguimiento del comprador sobre un paquete que no está.
         */
        @Test
        void withSeveralPurchasesAllMustBeInTransit() {
            Order o = placeOrder("KE");
            SupplierPurchaseEntity onTheWay = new SupplierPurchaseEntity();
            onTheWay.setOrderId(o.getId());
            onTheWay.setDomesticTracking("YD1");
            SupplierPurchaseEntity withoutWaybill = new SupplierPurchaseEntity();
            withoutWaybill.setOrderId(o.getId());
            when(purchases.findByOrderId(o.getId())).thenReturn(List.of(onTheWay, withoutWaybill));

            assertThat(service.readyToShip(o)).isFalse();
        }

        @Test
        void anOrderFromBeforePurchasesExistedDoesNotStayFrozen() {
            Order o = placeOrder("KE");
            when(purchases.findByOrderId(o.getId())).thenReturn(List.of());

            assertThat(service.readyToShip(o)).isTrue();
        }

        /**
         * <b>La guía interna va ANIDADA</b> en {@code express_to_4px_info}. Serializarla un nivel más
         * arriba no da error de validación: el alta se acepta y su almacén se queda con un paquete
         * entrante que no sabe de quién es.
         */
        @Test
        void theCreationAnnouncesTheGoodsWithTheirNestedInternalWaybill() {
            Order o = placeOrder("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");

            FourPxRequests.CreateOrder body = service.registrationBody(o, parcel(), "NX-900-1", "QC");

            assertThat(body.deliverTypeInfo().deliverType()).isEqualTo("2");
            assertThat(body.deliverTypeInfo().expressTo4pxInfo()).isNotNull();
            assertThat(body.deliverTypeInfo().expressTo4pxInfo().trackingNo()).isEqualTo("YD123456789");
            assertThat(body.deliverTypeInfo().expressTo4pxInfo().expressCompany()).isEqualTo("YUNDA");
        }

        /**
         * Las dos marcas son obligatorias en su esquema. Y la columna {@code brand} del catálogo suele
         * traer el nombre chino de la fábrica: declarar eso identifica al proveedor ante el comprador y
         * pide un {@code FPX_Q_IP}.
         */
        @Test
        void bothBrandsTravelAndNeverWithTheFactoryName() {
            Order o = placeOrder("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");

            FourPxRequests.DeclareProduct line = service.registrationBody(o, parcel(), "NX-900-1", "QC").parcelList()
                    .getFirst().declareProductInfo().getFirst();

            assertThat(line.brandExport()).isEqualTo("none");
            assertThat(line.brandImport()).isEqualTo("none");
            assertThat(line.hscodeExport()).isEqualTo("61091000");
            assertThat(line.hscodeImport()).isEqualTo("61091000");
            assertThat(line.declareProductNameCn()).isEqualTo("棉质T恤");
            assertThat(line.declareProductNameEn()).isEqualTo("Cotton t-shirt");
        }

        /** La etiqueta se imprime desde street: con numero de casa va «calle numero», y house_number lo lleva solo. */
        @Test
        void theHouseNumberTravelsInHouseNumberAndAppendedToTheStreet() {
            Order o = placeOrder("KE");
            o.setShippingHouseNumber("12B");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");

            FourPxRequests.Party recipient = service.registrationBody(o, parcel(), "NX-900-1", "QC").recipientInfo();

            assertThat(recipient.street()).isEqualTo("Calle Mayor 1 12B");
            assertThat(recipient.houseNumber()).isEqualTo("12B");
            assertThat(recipient.district()).isEqualTo("Piso 3");
        }

        @Test
        void withoutHouseNumberTheStreetGoesAsIsAndHouseNumberEmpty() {
            Order o = placeOrder("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");

            FourPxRequests.Party recipient = service.registrationBody(o, parcel(), "NX-900-1", "QC").recipientInfo();

            assertThat(recipient.street()).isEqualTo("Calle Mayor 1");
            assertThat(recipient.houseNumber()).isNull();
        }

        /** Su guía recomienda el mismo unitario en los dos sentidos: distintos abren dos bases imponibles. */
        @Test
        void bothUnitPricesAreDeclaredEqual() {
            Order o = placeOrder("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");

            FourPxRequests.DeclareProduct line = service.registrationBody(o, parcel(), "NX-900-1", "QC").parcelList()
                    .getFirst().declareProductInfo().getFirst();

            assertThat(line.declareUnitPriceExport()).isEqualByComparingTo(line.declareUnitPriceImport());
            assertThat(line.currencyExport()).isEqualTo("USD").isEqualTo(line.currencyImport());
            assertThat(line.declareProductCodeQty()).isEqualTo(2);
        }

        /** Dentro de la Unión todo el mensaje va en euros, importes convertidos incluidos. */
        @Test
        void toTheEuItIsDeclaredInEurosWithConvertedAmounts() {
            Order o = placeOrder("ES");
            withPurchaseInTransit(o);
            withoutSpecialValuation("ES");

            FourPxRequests.Parcel packageBox = service.registrationBody(o, parcel(), "NX-900-1", "QC").parcelList()
                    .getFirst();

            assertThat(packageBox.currency()).isEqualTo("EUR");
            assertThat(packageBox.declareProductInfo().getFirst().currencyExport()).isEqualTo("EUR");
            // 30,00 USD de bulto x 0,90
            assertThat(packageBox.parcelValue()).isEqualByComparingTo(new BigDecimal("27.00"));
        }

        @Test
        void weightGoesInWholeGramsAndDimensionsInCentimeters() {
            Order o = placeOrder("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            ParcelSplitter.Bin withDimensions = new ParcelSplitter.Bin(
                    List.of(new ParcelSplitter.Unit(0, 600, 3000, 250, 180, 90, false)),
                    new ParcelSpec(600, 250, 180, 90, false), 3000);

            FourPxRequests.Parcel packageBox = service.registrationBody(o, withDimensions, "NX-900-1", "QC")
                    .parcelList().getFirst();

            assertThat(packageBox.weight()).isEqualTo(600);
            assertThat(packageBox.length()).isEqualByComparingTo(new BigDecimal("25.00"));
            assertThat(packageBox.width()).isEqualByComparingTo(new BigDecimal("18.00"));
            assertThat(packageBox.height()).isEqualByComparingTo(new BigDecimal("9.00"));
        }

        /**
         * <b>La prueba que evita la guía duplicada y pagada.</b> Sus envíos no se editan y el
         * {@code ref_no} es único por cuenta, así que un reintento tras un corte de red —donde no se sabe
         * si la primera llamada llegó— crearía un segundo envío. Y el «ya existe» se lee por la LONGITUD
         * de {@code data}, no por el {@code result}: 4PX dice «no existe» con un éxito y la lista vacía.
         */
        @Test
        void ifTheShipmentAlreadyExistedItIsReusedInsteadOfDuplicatingTheWaybill() {
            Order o = placeOrder("KE");
            covers("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[{\"consignment_info\":"
                            + "{\"4px_tracking_no\":\"4PX300066295\",\"ds_consignment_no\":\"DS8009\","
                            + "\"logistics_channel_no\":\"UF187112601KE\"}}]}"));

            List<FulfillmentProvider.FulfillmentResult> waybills = service.createShipments(o);

            assertThat(waybills).singleElement().satisfies(g -> {
                assertThat(g.trackingNumber()).isEqualTo("UF187112601KE");
                assertThat(g.fulfillmentRef()).isEqualTo("DS8009");
            });
            verify(client, never()).call(eq("ds.xms.order.create"), anyString(), any());
        }

        @Test
        void ifItDidNotExistItIsCreatedAndTheReturnedNumbersSaved() {
            Order o = placeOrder("KE");
            covers("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[]}"));
            when(client.call(eq("ds.xms.order.create"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":{\"ds_consignment_no\":\"DS8010\","
                            + "\"4px_tracking_no\":\"800900010807\",\"logistics_channel_no\":\"\"}}"));

            List<FulfillmentProvider.FulfillmentResult> waybills = service.createShipments(o);

            assertThat(waybills).singleElement().satisfies(g -> {
                // El número de última milla PUEDE VENIR VACÍO —lo toman de forma asíncrona—, y sin este
                // respaldo el pedido se quedaría sin ningún número que consultar.
                assertThat(g.trackingNumber()).isEqualTo("800900010807");
                assertThat(g.fulfillmentRef()).isEqualTo("DS8010");
                assertThat(g.weightGrams()).isEqualTo(600);
                assertThat(g.productCode()).isEqualTo("QC");
                assertThat(g.declaration().lines()).hasSize(1);
            });
        }

        /** La copia archivada SÍ lleva marca y origen: a 4PX se le transmiten de verdad. */
        @Test
        void theArchivedCopyKeepsWhatWasActuallyTransmitted() {
            Order o = placeOrder("KE");
            covers("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[]}"));
            when(client.call(eq("ds.xms.order.create"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":{\"4px_tracking_no\":\"800900010807\"}}"));

            FulfillmentProvider.DeclaredLine line = service.createShipments(o).getFirst().declaration().lines()
                    .getFirst();

            assertThat(line.brand()).isEqualTo("none");
            assertThat(line.originCountry()).isEqualTo("CN");
            assertThat(line.hsCode()).isEqualTo("61091000");
            // Material y uso van a nulo a propósito: en este canal no se mandan, y la copia dice lo que se
            // transmitió, no lo que se podría haber transmitido.
            assertThat(line.material()).isNull();
            assertThat(line.purpose()).isNull();
        }

        @Test
        void switchedOffCreatesNoShipmentsAndReportsItAsTransient() {
            Order o = placeOrder("KE");
            turnOff();

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .hasMessageContaining("no está operativo").extracting(e -> ((FulfillmentFailure) e).kind())
                    .isEqualTo(FulfillmentFailure.Kind.TRANSIENT);
        }

        /**
         * PERMANENTE porque reintentarlo no va a hacer aparecer una partida arancelaria: el pedido cae de
         * inmediato en la bandeja del panel en vez de gastar tres intentos en silencio.
         */
        @Test
        void anIncompleteDeclarationStopsTheShipmentAsPermanent() {
            Order o = placeOrder("KE");
            ProductEntity withoutHsCode = new ProductEntity();
            withoutHsCode.setId(productId);
            withoutHsCode.setPackageWeightGrams(300);
            when(products.findById(productId)).thenReturn(Optional.of(withoutHsCode));

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .extracting(e -> ((FulfillmentFailure) e).kind()).isEqualTo(FulfillmentFailure.Kind.PERMANENT);
        }

        /**
         * Lo que se rompía: nada revalidaba el canal al emitir. Entre la cotización y la guía el contrato
         * puede cambiar o el pedido ser antiguo, y salía por donde decía la columna, sin mirar qué llevaba.
         */
        @Test
        void beforeIssuingTheOrderAndEachParcelAreRevalidated() {
            Order o = placeOrder("KE");
            covers("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[]}"));
            when(client.call(eq("ds.xms.order.create"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":{\"ds_consignment_no\":\"DS1\"}}"));

            service.createShipments(o);

            org.mockito.Mockito.verify(shipmentChannel).requireChannel(o, FourPxFulfillmentService.NAME);
            org.mockito.Mockito.verify(shipmentChannel, org.mockito.Mockito.atLeastOnce()).require(eq(o),
                    eq(FourPxFulfillmentService.NAME), any());
        }

        @Test
        void ifTheParcelIsNotAllowedTheCarrierIsNotCalled() {
            Order o = placeOrder("KE");
            covers("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");
            org.mockito.Mockito.doThrow(FulfillmentFailure.inadmissibleChannel("NX-900", "no admite batería"))
                    .when(shipmentChannel).require(eq(o), eq(FourPxFulfillmentService.NAME), any());

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .hasMessageStartingWith(FulfillmentFailure.INADMISSIBLE_CHANNEL);
            org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).call(eq("ds.xms.order.create"), anyString(),
                    any());
        }

        /**
         * Sin canal no se inventa uno ni se cotiza en el momento: resolverlo aquí por «el más barato de
         * ahora» emitiría una guía distinta de la que se le cobró al cliente.
         */
        @Test
        void withoutConfiguredOrChosenChannelNoneIsMadeUp() {
            Order o = placeOrder("KE");
            o.setShippingChannelCode(null);
            covers("KE");
            withPurchaseInTransit(o);
            withoutSpecialValuation("KE");

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .hasMessageStartingWith(FulfillmentFailure.INADMISSIBLE_CHANNEL);
        }
    }

    // ================================================================ seguimiento

    @Nested
    @DisplayName("Seguimiento")
    class TrackingData {

        private final String milestones = "{\"result\":\"1\",\"data\":{\"trackingList\":["
                + "{\"businessLinkCode\":\"FPX_C_LS\",\"occurDatetime\":\"2026-11-01 10:00:00\","
                + "\"timeZone\":\"UTC+08:00\",\"trackingContent\":\"Recogido\",\"occurLocation\":\"Shenzhen\"},"
                + "{\"businessLinkCode\":\"FPX_Q_ECC\",\"occurDatetime\":\"2026-11-02 10:00:00\","
                + "\"timeZone\":\"UTC+08:00\",\"trackingContent\":\"Despachado en aduana\"},"
                + "{\"businessLinkCode\":\"FPX_S_OK\",\"occurDatetime\":\"2026-11-08 10:00:00\","
                + "\"timeZone\":\"UTC+03:00\",\"trackingContent\":\"Entregado\"}]}}";

        /**
         * <b>Un {@code FPX_Q_IP} no puede salir en el seguimiento del comprador.</b> Cada hito que se
         * guarda le manda un correo, y «la aduana china ha retenido tu pedido por infracción de marca» no
         * es un aviso de seguimiento: es un producto que hay que retirar del catálogo.
         */
        @Test
        void aCustomsIncidentDoesNotAppearInTheBuyerTracking() {
            String withIncident = "{\"result\":\"1\",\"data\":{\"trackingList\":["
                    + "{\"businessLinkCode\":\"FPX_M_HA\",\"occurDatetime\":\"2026-11-03 10:00:00\","
                    + "\"timeZone\":\"UTC+08:00\",\"trackingContent\":\"En vuelo\"},"
                    + "{\"businessLinkCode\":\"FPX_Q_IP\",\"occurDatetime\":\"2026-11-04 10:00:00\","
                    + "\"timeZone\":\"UTC+08:00\",\"trackingContent\":\"海关查验侵权\"}]}}";

            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(response(withIncident).data().path("trackingList"), "KE");

            assertThat(snap.steps()).singleElement().extracting(FulfillmentProvider.TrackingStep::description)
                    .isEqualTo("En vuelo");
        }

        /** Pero el DESPACHO de aduana sí es un hito, y de los que el comprador quiere ver. */
        @Test
        void customsClearanceIsABuyerMilestone() {
            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(response(milestones).data().path("trackingList"), "KE");

            assertThat(snap.steps()).extracting(FulfillmentProvider.TrackingStep::description)
                    .contains("Despachado en aduana");
            assertThat(snap.currentStatus()).isEqualTo(OrderStatus.DELIVERED);
        }

        /**
         * <b>La fecha y el huso son dos campos y hay que usar los dos.</b> Tomar {@code occurDatetime} por
         * UTC desplaza cada hito hasta medio día y, con escaneos en husos distintos, REORDENA la línea
         * temporal: el pedido pasaría a «entregado» antes que a «en reparto».
         */
        @Test
        void theMilestoneTimeUsesItsTimeZoneAndUtcIsNotAssumed() {
            Instant expected = Instant.parse("2026-11-01T02:00:00Z"); // 10:00 en UTC+08:00

            assertThat(FourPxFulfillmentService.momentOf(response(milestones).data().path("trackingList").get(0)))
                    .isEqualTo(expected);
        }

        @Test
        void withoutTimeZoneUtcIsAssumedAndPollingDoesNotBreak() {
            assertThat(FourPxFulfillmentService.timeZoneOf("")).isEqualTo(ZoneOffset.UTC);
            assertThat(FourPxFulfillmentService.timeZoneOf(null)).isEqualTo(ZoneOffset.UTC);
            assertThat(FourPxFulfillmentService.timeZoneOf("UTC+08:00")).isEqualTo(ZoneOffset.ofHours(8));
            assertThat(FourPxFulfillmentService.timeZoneOf("GMT-05:00")).isEqualTo(ZoneOffset.ofHours(-5));
            assertThat(FourPxFulfillmentService.timeZoneOf("lo que sea")).isEqualTo(ZoneOffset.UTC);
        }

        /**
         * El estado es el del ÚLTIMO hito, no el más avanzado: si un paquete se devuelve después de un
         * intento de entrega, el pedido no puede quedarse en «entregado».
         */
        @Test
        void theStatusIsThatOfTheLastMilestoneNotTheMostAdvanced() {
            String withReturn = "{\"result\":\"1\",\"data\":{\"trackingList\":["
                    + "{\"businessLinkCode\":\"FPX_S_OK\",\"occurDatetime\":\"2026-11-08 10:00:00\","
                    + "\"timeZone\":\"UTC+00:00\",\"trackingContent\":\"Entregado\"},"
                    + "{\"businessLinkCode\":\"FPX_R_RPDF\",\"occurDatetime\":\"2026-11-09 10:00:00\","
                    + "\"timeZone\":\"UTC+00:00\",\"trackingContent\":\"Devolución\"}]}}";

            assertThat(service.aSnapshot(response(withReturn).data().path("trackingList"), "KE").currentStatus())
                    .isEqualTo(OrderStatus.SHIPPED);
        }

        /**
         * El freno de ritmo que pide su API: responden {@code DS000006} si se les llama demasiado seguido,
         * no hay webhook, y el planificador recorre los pedidos activos cada minuto — mientras una
         * trayectoria no cambia cada minuto.
         */
        @Test
        void theSameWaybillIsNotPolledTwiceInARow() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any())).thenReturn(response(milestones));

            FulfillmentProvider.TrackingSnapshot first = service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot second = service.track("4PX1", null, "KE");

            assertThat(first.currentStatus()).isEqualTo(OrderStatus.DELIVERED);
            // La segunda no llama y responde «sin novedad». FORWARDED no hace retroceder al pedido:
            // el estado solo avanza.
            assertThat(second.steps()).isEmpty();
            assertThat(second.withoutData()).isTrue();
            verify(client, times(1)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        @Test
        void withTheThrottleDisabledItPollsEveryTime() {
            ReflectionTestUtils.setField(service, "trackMinIntervalMinutes", 0L);
            when(client.call(eq("tr.order.tracking.get"), anyString(), any())).thenReturn(response(milestones));

            service.track("4PX1", null, "KE");
            service.track("4PX1", null, "KE");

            verify(client, times(2)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        @Test
        void differentWaybillsDoNotThrottleEachOther() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any())).thenReturn(response(milestones));

            service.track("4PX1", null, "KE");
            service.track("4PX2", null, "KE");

            verify(client, times(2)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        @Test
        void switchedOffDoesNotMakeUpTrackingProgress() {
            turnOff();

            assertThat(service.track("4PX1", null, "KE").steps()).isEmpty();
            verify(client, never()).call(anyString(), anyString(), any());
        }
    }

    // ================================================================ seguimiento por fases

    @Nested
    @DisplayName("Seguimiento por fases y sondeo sin datos")
    class PhaseTracking {

        private static final String AT014002 = "{\"data\":null,\"errors\":null,\"msg\":\"未查询到相关物流轨迹\","
                + "\"result\":\"AT014002\"}";

        private String milestones(String... codesAndDates) {
            StringBuilder sb = new StringBuilder("{\"result\":\"1\",\"data\":{\"trackingList\":[");
            for (int i = 0; i < codesAndDates.length; i += 2) {
                sb.append(i == 0 ? "" : ",").append("{\"businessLinkCode\":\"").append(codesAndDates[i])
                        .append("\",\"occurDatetime\":\"").append(codesAndDates[i + 1])
                        .append("\",\"timeZone\":\"UTC+00:00\",\"trackingContent\":\"texto ").append(codesAndDates[i])
                        .append("\"}");
            }
            return sb.append("]}}").toString();
        }

        /**
         * <b>El freno de ritmo no es un estado.</b> Antes devolvía FORWARDED y el sondeo lo escribía en el
         * bulto: un paquete entregado volvía a «registrado», y su aviso de entrega podía repetirse.
         */
        @Test
        void withTheThrottleOnNothingIsSaidAboutTheParcel() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenReturn(response(milestones("FPX_S_OK", "2026-11-08 10:00:00")));

            service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot throttled = service.track("4PX1", null, "KE");

            assertThat(throttled.withoutData()).isTrue();
            assertThat(throttled.steps()).isEmpty();
        }

        @Test
        void switchedOffSaysNothingAboutTheParcel() {
            turnOff();

            assertThat(service.track("4PX1", null, "KE").withoutData()).isTrue();
        }

        @Test
        void aNetworkErrorSaysNothingAboutTheParcel() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenThrow(new IllegalStateException("4PX: fallo de red"));

            assertThat(service.track("4PX1", null, "KE").withoutData()).isTrue();
        }

        /**
         * MEDIDO contra producción el 24-nov: «sin trayectoria» NO es {@code result=1} ni trae
         * {@code errors}, es {@code result="AT014002"}. Tratarlo como fallo llenaba el registro de avisos de
         * un envío recién creado que simplemente aún no tiene hitos.
         */
        @Test
        void at014002IsNoDataNotAFailure() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenThrow(FourPxErrorCode.failure("tr.order.tracking.get", response(AT014002)));

            FulfillmentProvider.TrackingSnapshot snap = service.track("4PX1", null, "KE");

            assertThat(snap.withoutData()).isTrue();
            assertThat(snap.incidents()).isEmpty();
        }

        /** DS000006 es «llamas demasiado»: la guía se deja en paz más tiempo, aunque el freno normal esté apagado. */
        @Test
        void theRateLimitLengthensThatWaybillThrottle() {
            ReflectionTestUtils.setField(service, "trackMinIntervalMinutes", 0L);
            String limit = "{\"result\":\"0\",\"msg\":\"操作太频繁\",\"errors\":[{\"error_code\":\"DS000006\","
                    + "\"error_msg\":\"操作太频繁\"}]}";
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenThrow(FourPxErrorCode.failure("tr.order.tracking.get", response(limit)));

            service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot second = service.track("4PX1", null, "KE");

            assertThat(second.withoutData()).isTrue();
            verify(client, times(1)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        /** El botón del panel no espera media hora: salta el freno, y a la guía apartada por DS000006 no la salta el freno normal. */
        @Test
        void theAdminSkipsTheNormalThrottle() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenReturn(response(milestones("FPX_S_OK", "2026-11-08 10:00:00")));

            service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot fromAdmin = service.trackUnthrottled("4PX1", null, "KE");

            assertThat(fromAdmin.withoutData()).isFalse();
            assertThat(fromAdmin.phase()).isEqualTo(ShipmentPhase.ENTREGADO);
            verify(client, times(2)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        /**
         * Un código con una forma que no reconocemos se GUARDA como hito pero NO adelanta nada: antes
         * contaba como SHIPPED y adelantaba el pedido por un código que quizá ni es de seguimiento.
         */
        @Test
        void anUnknownCodeSavesTheMilestoneWithoutAdvancingTheStatus() {
            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(response(milestones("FPX_C_LS", "2026-11-01 10:00:00", "AA", "2026-11-02 10:00:00"))
                            .data().path("trackingList"), "KE");

            assertThat(snap.steps()).hasSize(2);
            assertThat(snap.steps().get(1).status()).isEqualTo(OrderStatus.FORWARDED);
            assertThat(snap.steps().get(1).phase()).isNull();
            assertThat(snap.currentStatus()).isEqualTo(OrderStatus.FORWARDED);
            assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_ALMACEN);
        }

        @Test
        void eachSegmentDeclaresItsPhase() {
            ShipmentPhase[] expected = {ShipmentPhase.EN_ALMACEN, ShipmentPhase.EN_TRANSITO, ShipmentPhase.EN_ADUANA,
                    ShipmentPhase.EN_REPARTO, ShipmentPhase.ENTREGADO};
            String[] codes = {"FPX_C_LS", "FPX_M_HA", "FPX_I_AC", "FPX_D_OFD", "FPX_S_OK"};
            for (int i = 0; i < codes.length; i++) {
                FulfillmentProvider.TrackingSnapshot snap = service.aSnapshot(
                        response(milestones(codes[i], "2026-11-01 10:00:00")).data().path("trackingList"), "KE");
                assertThat(snap.phase()).as(codes[i]).isEqualTo(expected[i]);
            }
        }

        /** Una incidencia de aduana no es un hito del comprador, pero SÍ fija la fase y sale para abrir la fila. */
        @Test
        void anIncidentFixesThePhaseAndShowsUpInThePanel() {
            FulfillmentProvider.TrackingSnapshot snap = service.aSnapshot(
                    response(milestones("FPX_M_HA", "2026-11-03 10:00:00", "FPX_Q_IP", "2026-11-04 10:00:00")).data()
                            .path("trackingList"),
                    "KE");

            assertThat(snap.steps()).hasSize(1);
            assertThat(snap.phase()).isEqualTo(ShipmentPhase.INCIDENCIA);
            assertThat(snap.incidents()).singleElement().satisfies(i -> {
                assertThat(i.code()).isEqualTo("FPX_Q_IP");
                assertThat(i.ourFault()).isTrue();
                assertThat(i.cause()).contains("marca");
                assertThat(i.carrierText()).isEqualTo("texto FPX_Q_IP");
            });
        }

        /** Si el viaje sigue DESPUÉS de la incidencia, la fase deja de ser incidencia. */
        @Test
        void ifTheJourneyContinuesAfterTheIncidentThePhaseContinues() {
            FulfillmentProvider.TrackingSnapshot snap = service.aSnapshot(
                    response(milestones("FPX_Q_IP", "2026-11-04 10:00:00", "FPX_M_HA", "2026-11-05 10:00:00")).data()
                            .path("trackingList"),
                    "KE");

            assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_TRANSITO);
            assertThat(snap.incidents()).hasSize(1);
        }

        /** Devolución: fase DEVUELTO + una incidencia, y el estado del pedido sigue en SHIPPED. */
        @Test
        void aReturnIsTheReturnedPhasePlusAnIncident() {
            FulfillmentProvider.TrackingSnapshot snap = service.aSnapshot(
                    response(milestones("FPX_D_OFD", "2026-11-04 10:00:00", "FPX_R_RPDF", "2026-11-05 10:00:00")).data()
                            .path("trackingList"),
                    "KE");

            assertThat(snap.phase()).isEqualTo(ShipmentPhase.DEVUELTO);
            assertThat(snap.currentStatus()).isEqualTo(OrderStatus.SHIPPED);
            assertThat(snap.incidents()).singleElement().satisfies(i -> assertThat(i.ourFault()).isFalse());
        }

        @Test
        void theTrackingLinkCarriesTheWaybill() {
            assertThat(service.trackingUrl("ABC123")).contains("4px").endsWith("ABC123");
            assertThat(service.trackingUrl(" ")).isNull();
        }

        /** El número de última milla llega vacío al crear y se completa después, con la consulta del envío. */
        @Test
        void completesTheLastMileNumberWhenThereIsOneAndOnlyThen() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(
                            response("{\"result\":\"1\",\"data\":[{\"consignment_info\":{\"4px_tracking_no\":\"4PX9\","
                                    + "\"logistics_channel_no\":\"RS12345\"}}]}"))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[{\"consignment_info\":"
                            + "{\"4px_tracking_no\":\"4PX9\",\"logistics_channel_no\":\"\"}}]}"));

            assertThat(service.definitiveTrackingNumber("NX-1-1", true)).contains("RS12345");
            assertThat(service.definitiveTrackingNumber("NX-1-1", true)).isEmpty();
        }

        /** Sin el botón del admin, la misma guía no se consulta dos veces seguidas. */
        @Test
        void theLastMileNumberIsAlsoThrottled() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any())).thenReturn(
                    response("{\"result\":\"1\",\"data\":[{\"consignment_info\":{\"4px_tracking_no\":\"4PX9\","
                            + "\"logistics_channel_no\":\"\"}}]}"));

            service.definitiveTrackingNumber("NX-1-1", false);
            service.definitiveTrackingNumber("NX-1-1", false);

            verify(client, times(1)).call(eq("ds.xms.order.get"), anyString(), any());
        }
    }

    // ================================================================ etiqueta y estado

    @Nested
    @DisplayName("Etiqueta, estado y canales")
    class LabelAndStatus {

        @Test
        void theLabelComesFromTheThreeReturnedLinksAndTheMergedOneFirst() {
            when(client.call(eq("ds.xms.label.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":{\"label_barcode\":\"JL789\","
                            + "\"label_url_info\":{\"logistics_label\":\"https://4px/etiqueta.pdf\","
                            + "\"custom_label\":\"https://4px/declaracion.pdf\"}}}"));

            assertThat(service.labelFor("NX-900-1")).isEqualTo("https://4px/etiqueta.pdf");
        }

        @Test
        void withoutLabelNoEmptyLinkIsReturned() {
            when(client.call(eq("ds.xms.label.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[]}"));

            assertThatThrownBy(() -> service.labelFor("NX-900-1")).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("NX-900-1");
        }

        /**
         * De aquí salen los pesos VERIFICADOS en almacén, que son los que facturan, y la marca de zona
         * remota — un recargo que no se conoce hasta que ellos lo comprueban.
         */
        @Test
        void theStatusBringsVerifiedWeightsAndRemoteZone() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[{\"consignment_info\":"
                            + "{\"consignment_status\":\"C\",\"4px_tracking_no\":\"305646756838\","
                            + "\"logistics_channel_no\":\"UF187\",\"oda_result_sign\":\"Y\",\"is_hold_sign\":\"N\"},"
                            + "\"parcel_confirm_info\":{\"confirm_parcel_weight\":640}}]}"));

            assertThat(service.statusOf("NX-900-1")).get().satisfies(e -> {
                assertThat(e.status()).isEqualTo("C");
                assertThat(e.verifiedWeightGrams()).isEqualTo(640);
                assertThat(e.remoteZone()).isTrue();
                assertThat(e.held()).isFalse();
            });
        }

        /** «No existe» es un ÉXITO con la lista vacía, no el error que documentan. */
        @Test
        void aNonExistentShipmentIsNotAnErrorButAnEmpty() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[]}"));

            assertThat(service.statusOf("INVENTADO")).isEmpty();
        }

        /**
         * Es la única fuente fiable del código de canal: su catálogo público es comercial y no dice qué
         * puede usar esta cuenta.
         */
        @Test
        void theOpenChannelsComeFromItsOwnInterface() {
            when(client.call(eq("ds.xms.logistics_product.getlist"), anyString(), any()))
                    .thenReturn(response("{\"result\":\"1\",\"data\":[{\"logistics_product_code\":\"A6\","
                            + "\"logistics_product_name_en\":\"LYT GH\",\"billing_volume_weight\":\"N\"}]}"));

            assertThat(service.logisticsProducts()).singleElement()
                    .satisfies(c -> assertThat(c.countryCode()).isEqualTo("A6"));
        }

        @Test
        void cancellingRequiresAReasonAndARejectionDoesNotCrashThePanel() {
            when(client.call(eq("ds.xms.order.cancel"), anyString(), any()))
                    .thenThrow(new FulfillmentFailure(FulfillmentFailure.Kind.PERMANENT, "DS000014"));

            assertThat(service.cancelShipment("NX-900-1", "pedido cancelado por el comprador")).isFalse();
        }
    }
}
