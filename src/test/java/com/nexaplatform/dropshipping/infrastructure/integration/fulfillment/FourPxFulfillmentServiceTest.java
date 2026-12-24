package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.application.service.CanalDelEnvio;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService;
import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.application.service.CarrierRateService;
import com.nexaplatform.dropshipping.application.service.CustomsDutyLinesService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.CustomsValuation;
import com.nexaplatform.dropshipping.application.service.DeclaracionDelPedido;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.OverThresholdPolicy;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.SupplierPurchaseRepository;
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
    CarrierShippingZoneRepository zonas;
    @Mock
    FourPxClient client;
    @Mock
    CustomsValuationService valoracionAduanera;
    @Mock
    CurrencyRateService divisas;
    @Mock
    CarrierChannelLimitService limites;
    @Mock
    CarrierRateService tarifas;
    @Mock
    SupplierPurchaseRepository compras;
    @Mock
    ProductRepository productos;
    /** Un simulacro no hace nada: admite todo. Las pruebas de la revalidación le dicen lo contrario. */
    @Mock
    CanalDelEnvio canalDelEnvio;

    private FourPxFulfillmentService service;

    @BeforeEach
    void preparar() {
        service = new FourPxFulfillmentService(zonas, client, valoracionAduanera,
                new DeclaracionDelPedido(productos, new CustomsDutyLinesService(null)), divisas, limites, tarifas,
                compras, canalDelEnvio);
        enciende();
        // Sin volumétrico y sin mínimo facturable, que es lo que publica la línea 联邮通 (A6 declara
        // billing_volume_weight = N): así el peso facturable es el real y las cifras se leen.
        when(limites.resolve(anyString(), anyString(), anyString())).thenReturn(
                new ChannelLimit("QC", "KE", 30000, 0, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.EXACTA));
        when(divisas.toUsd(any(), eq("CNY"))).thenAnswer(
                i -> ((BigDecimal) i.getArgument(0)).divide(new BigDecimal("7.00"), 4, java.math.RoundingMode.HALF_UP));
        when(divisas.toUsd(any(), eq("USD"))).thenAnswer(i -> i.getArgument(0));
        when(divisas.usdTo(any(), eq("EUR")))
                .thenAnswer(i -> ((BigDecimal) i.getArgument(0)).multiply(new BigDecimal("0.90")));
    }

    private void enciende() {
        ReflectionTestUtils.setField(service, "enabled", true);
        // Los @Value no los inyecta nadie en una prueba unitaria, y el freno de ritmo con intervalo 0
        // queda desactivado: hay que fijarlo al valor real para probar que frena.
        ReflectionTestUtils.setField(service, "trackMinIntervalMinutes", 30L);
        when(client.hasCredentials()).thenReturn(true);
    }

    private void apaga() {
        ReflectionTestUtils.setField(service, "enabled", false);
    }

    private void cubre(String pais) {
        CarrierShippingZoneEntity z = new CarrierShippingZoneEntity();
        z.setCarrier(FourPxFulfillmentService.NOMBRE);
        z.setCountryCode(pais);
        z.setCountryName("País " + pais);
        z.setZone("Z1");
        z.setBaseCents(900);
        z.setPerKgCents(450);
        z.setEtaMinDays(7);
        z.setEtaMaxDays(14);
        z.setEnabled(true);
        when(zonas.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(FourPxFulfillmentService.NOMBRE, pais))
                .thenReturn(Optional.of(z));
        when(zonas.findByCarrierIgnoreCaseAndEnabledTrueOrderByCountryNameAsc(FourPxFulfillmentService.NOMBRE))
                .thenReturn(List.of(z));
    }

    private FourPxResponse respuesta(String json) {
        try {
            return FourPxResponse.of(JSON.readTree(json), JSON);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ================================================================ cobertura

    @Nested
    @DisplayName("Cobertura")
    class Cobertura {

        /**
         * El fallo que esto evita no se ve: con la cobertura ya sembrada y el interruptor en falso, decir
         * que llega haría que el checkout ofreciera 4PX, cobrara su porte y después no pudiera emitir ni
         * una guía — con el pedido ya pagado.
         */
        @Test
        void apagadoNoLlegaANingunaParte() {
            cubre("KE");
            apaga();

            assertThat(service.isSupported("KE")).isFalse();
            assertThat(service.supportedCountries()).isEmpty();
            assertThat(service.quote("KE", ParcelSpec.ofWeight(250)).supported()).isFalse();
        }

        @Test
        void sinCredencialesTampocoLlegaANingunaParte() {
            cubre("KE");
            when(client.hasCredentials()).thenReturn(false);

            assertThat(service.isSupported("KE")).isFalse();
            assertThat(service.supportedCountries()).isEmpty();
        }

        @Test
        void encendidoCubreLoQueDiceSuTablaYNadaMas() {
            cubre("KE");

            assertThat(service.isSupported("KE")).isTrue();
            assertThat(service.isSupported("ES")).isFalse();
            assertThat(service.supportedCountries()).singleElement()
                    .extracting(FulfillmentProvider.SupportedCountry::countryCode).isEqualTo("KE");
        }

        @Test
        void seLlamaFOURPXYEsoEsLoQueSeGuardaEnElPedido() {
            assertThat(service.nombre()).isEqualTo("FOURPX");
        }
    }

    // ================================================================ cotización

    @Nested
    @DisplayName("Cotización")
    class Cotizacion {

        private void conTarifaGuardada(String pais, String canal, String rmb) {
            CarrierRateEntity t = new CarrierRateEntity();
            t.setCarrier(FourPxFulfillmentService.NOMBRE);
            t.setChannelCode(canal);
            t.setCountryCode(pais);
            t.setNombreCanal("LYT " + canal);
            t.setDiasMin(7);
            t.setDiasMax(12);
            when(tarifas.canalesDe(FourPxFulfillmentService.NOMBRE, pais)).thenReturn(List.of(canal));
            when(tarifas.tarifaPara(eq(FourPxFulfillmentService.NOMBRE), eq(canal), eq(pais), anyInt()))
                    .thenReturn(Optional.of(t));
            when(tarifas.fleteRmb(eq(FourPxFulfillmentService.NOMBRE), eq(canal), eq(pais), anyInt()))
                    .thenReturn(Optional.of(new BigDecimal(rmb)));
        }

        /**
         * La tarifa guardada es la vía normal, y aquí más que con el otro transportista: la cotización de
         * 4PX <b>no existe en su entorno de pruebas</b>, así que sin tabla medida no hay precio.
         */
        @Test
        void cotizaConLaTarifaGuardadaSinLlamarAlTransportista() {
            cubre("KE");
            conTarifaGuardada("KE", "QC", "56.00");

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
        void unCanalQueNoEstaEnElContratoNoSeOfrece() {
            cubre("KE");
            conTarifaGuardada("KE", "QC", "56.00");
            ReflectionTestUtils.setField(service, "allowedProductCodes", "A6");

            assertThat(service.quote("KE", ParcelSpec.ofWeight(250)).options()).isEmpty();
        }

        /**
         * Sin tarifa y sin cotización en vivo —el caso real contra su entorno de pruebas— el checkout no
         * puede quedarse sin respuesta: eso dejaría la venta sin cerrar. Responde la tarifa de reserva.
         */
        @Test
        void sinTarifaNiCotizacionResponderLaDeReservaEnVezDeNada() {
            cubre("KE");
            when(tarifas.canalesDe(anyString(), anyString())).thenReturn(List.of());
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
        void laCotizacionEnVivoSeLeeAunqueSuDataVengaComoCadena() {
            FourPxResponse r = respuesta("{\"result\":\"1\",\"data\":\"[{\\\"logistics_product_code\\\":\\\"QC\\\","
                    + "\\\"lump_sum_fee\\\":\\\"70.00\\\",\\\"estimated_time\\\":\\\"3 - 7\\\"}]\"}");

            assertThat(service.opcionesDe(r, "KE")).singleElement().satisfies(o -> {
                assertThat(o.code()).isEqualTo("QC");
                assertThat(o.amountUsdCents()).isEqualTo(1000);
                assertThat(o.etaMinDays()).isEqualTo(3);
                assertThat(o.etaMaxDays()).isEqualTo(7);
            });
        }

        @Test
        void elPlazoSeLeeComoRangoYSinPlazoNoSePrometeNada() {
            assertThat(FourPxFulfillmentService.plazoDe("3 - 7")).containsExactly(3, 7);
            assertThat(FourPxFulfillmentService.plazoDe("7")).containsExactly(7, 7);
            // Cero es «no lo sé», no «llega hoy»: es lo que el resto de la plataforma entiende por vacío.
            assertThat(FourPxFulfillmentService.plazoDe("")).containsExactly(0, 0);
            assertThat(FourPxFulfillmentService.plazoDe(null)).containsExactly(0, 0);
            assertThat(FourPxFulfillmentService.plazoDe("pronto")).containsExactly(0, 0);
        }

        /**
         * El volumétrico solo entra donde el canal lo factura. Cobrarlo donde el transportista no lo cobra
         * encarece el envío al cliente por un dato que dice lo contrario.
         */
        @Test
        void elVolumetricoSoloEntraDondeElCanalLoFactura() {
            ParcelSpec voluminoso = new ParcelSpec(500, 400, 300, 200, false);

            assertThat(service.chargeableWeightGrams(voluminoso, "QC", "KE")).isEqualTo(500);

            when(limites.resolve(anyString(), anyString(), anyString())).thenReturn(new ChannelLimit("A6", "KE", 30000,
                    6000, 0, 0, 0, 0, false, CarrierChannelLimitService.Origen.EXACTA));

            // 40 x 30 x 20 cm = 24.000 cm³ / 6000 = 4 kg
            assertThat(service.chargeableWeightGrams(voluminoso, "A6", "KE")).isEqualTo(4000);
            assertThat(service.pesoFacturable(voluminoso, "A6", "KE")).isEqualTo(4000);
        }
    }

    // ================================================================ impuestos

    @Nested
    @DisplayName("Impuestos y moneda")
    class Impuestos {

        /**
         * La decisión más cara del canal. {@code duty_type=F} (DDP_Platform) es el único modo en el que
         * 4PX liquida el IVA, y <b>no está confirmado para la cuenta</b>. Mandarlo donde no está
         * habilitado no falla de forma visible: el envío sale, nadie liquida, y se lo reclaman al
         * comprador en su puerta después de habérselo cobrado aquí.
         */
        @Test
        void mientrasNoEsteConfirmadoTodoSaleDduYNoSeVendeDdp() {
            assertThat(service.dutyTypeDe("ES")).isEqualTo("U");
            assertThat(service.taxModeFor("ES")).isEqualTo(TaxMode.DDU);
        }

        @Test
        void soloDondeEsteConfirmadoPorEscritoSeVendeConImpuestosIncluidos() {
            ReflectionTestUtils.setField(service, "ddpCountries", "es, de");

            assertThat(service.dutyTypeDe("ES")).isEqualTo("F");
            assertThat(service.taxModeFor("de")).isEqualTo(TaxMode.DDP);
            assertThat(service.dutyTypeDe("KE")).isEqualTo("U");
            assertThat(service.taxModeFor("KE")).isEqualTo(TaxMode.DDU);
        }

        /** Su regla, y provoca rechazos si se mezcla: EUR dentro de la Unión, USD fuera. */
        @Test
        void laMonedaDeclaradaLaDecideElDestinoYNoElPedido() {
            assertThat(FourPxFulfillmentService.monedaDeclarada("ES")).isEqualTo("EUR");
            assertThat(FourPxFulfillmentService.monedaDeclarada("hr")).isEqualTo("EUR");
            assertThat(FourPxFulfillmentService.monedaDeclarada("KE")).isEqualTo("USD");
            assertThat(FourPxFulfillmentService.monedaDeclarada("GB")).isEqualTo("USD");
            assertThat(FourPxFulfillmentService.monedaDeclarada(null)).isEqualTo("USD");
        }

        @Test
        void laPartidaArancelariaViajaSoloConDigitos() {
            assertThat(FourPxFulfillmentService.soloDigitos("6109.10.00")).isEqualTo("61091000");
            assertThat(FourPxFulfillmentService.soloDigitos("6109100000")).isEqualTo("6109100000");
            // Sin dígitos no se manda un campo vacío: se omite, que es lo que admite su validador.
            assertThat(FourPxFulfillmentService.soloDigitos("sin partida")).isNull();
            assertThat(FourPxFulfillmentService.soloDigitos(null)).isNull();
        }
    }

    // ================================================================ crear envío

    @Nested
    @DisplayName("Crear el envío")
    class CrearEnvio {

        private final UUID productoId = UUID.randomUUID();

        private Order pedido(String pais) {
            ProductEntity p = new ProductEntity();
            p.setId(productoId);
            p.setHsCode("6109.10.00");
            p.setCountryOfOrigin("CN");
            p.setPackageWeightGrams(300);
            p.setBrand("义乌市甜甜服饰");
            when(productos.findById(productoId)).thenReturn(Optional.of(p));

            OrderItem item = new OrderItem();
            item.setProductId(productoId);
            item.setQuantity(2);
            item.setUnitPriceCents(1500);
            item.setDeclaredDescription("Cotton t-shirt");
            item.setDeclaredDescriptionZh("棉质T恤");
            item.setSkuSnapshot("SKU-1");

            Order o = new Order();
            o.setId(UUID.randomUUID());
            o.setOrderNumber("NX-900");
            o.setCurrency("USD");
            o.setShippingCountry(pais);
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

        private ParcelSplitter.Bin bulto() {
            return new ParcelSplitter.Bin(List.of(new ParcelSplitter.Unit(0, 300, 1500, 0, 0, 0, false),
                    new ParcelSplitter.Unit(0, 300, 1500, 0, 0, 0, false)), ParcelSpec.ofWeight(600), 3000);
        }

        /**
         * 4PX declara en NETO, bulto y línea, igual que YunExpress (19-dic-2026): lo declarado es lo que el comprador paga
         * por la mercancía sin su impuesto. Antes el bulto iba con un valor y las líneas con el precio de lista; y la
         * línea se buscaba por el índice del artículo en las líneas ya fusionadas.
         */
        @Test
        void declaraEnNetoElBultoYCadaLinea() {
            Order o = pedido("KE");
            o.setDiscountCents(500);
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            ParcelSplitter.Bin bin = service.splitOrderBins(o).getFirst();

            FourPxRequests.Parcel paquete = service.cuerpoDelAlta(o, bin, "NX-900-1", "QC").parcelList().getFirst();

            // 2 camisetas de 15,00 con 5,00 de descuento: 25,00 en el bulto y 12,50 por unidad.
            assertThat(paquete.parcelValue()).isEqualByComparingTo("25.00");
            assertThat(paquete.declareProductInfo().getFirst().declareUnitPriceExport()).isEqualByComparingTo("12.50");
            assertThat(paquete.declareProductInfo().getFirst().declareUnitPriceImport()).isEqualByComparingTo("12.50");
        }

        /** El IOSS es de la UE: fuera de ella (aquí Kenia, y lo mismo México) no se declara aunque esté configurado. */
        @Test
        void elIossNoViajaFueraDeLaUe() {
            ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
            Order o = pedido("KE");
            conCompraEnCamino(o);
            when(valoracionAduanera.valuate(anyString(), anyInt(), anyInt(), any())).thenReturn(new CustomsValuation(
                    "KE", TaxMode.DDP, 3000, false, OverThresholdPolicy.ALLOW, 0, false, null, true));
            ParcelSplitter.Bin bin = service.splitOrderBins(o).getFirst();

            assertThat(service.cuerpoDelAlta(o, bin, "NX-900-1", "QC").iossNo()).isNull();
        }

        /** Dentro de la UE, en DDP y bajo la franquicia, el IOSS configurado sí viaja. */
        @Test
        void elIossViajaEnLaUeEnDdpBajoLaFranquicia() {
            ReflectionTestUtils.setField(service, "iossNumber", "IM2760000742");
            Order o = pedido("ES");
            conCompraEnCamino(o);
            when(valoracionAduanera.valuate(anyString(), anyInt(), anyInt(), any())).thenReturn(new CustomsValuation(
                    "ES", TaxMode.DDP, 3000, false, OverThresholdPolicy.ALLOW, 0, false, null, true));
            ParcelSplitter.Bin bin = service.splitOrderBins(o).getFirst();

            assertThat(service.cuerpoDelAlta(o, bin, "NX-900-1", "QC").iossNo()).isEqualTo("IM2760000742");
        }

        private void sinValoracionEspecial(String pais) {
            when(valoracionAduanera.valuate(anyString(), anyInt(), anyInt(), any())).thenReturn(new CustomsValuation(
                    pais, TaxMode.DDU, 3000, false, OverThresholdPolicy.ALLOW, 0, false, null, false));
        }

        private void conCompraEnCamino(Order o) {
            SupplierPurchaseEntity compra = new SupplierPurchaseEntity();
            compra.setOrderId(o.getId());
            compra.setDomesticCarrier("YUNDA");
            compra.setDomesticTracking("YD123456789");
            compra.setCreatedAt(Instant.now());
            when(compras.findByOrderId(o.getId())).thenReturn(List.of(compra));
        }

        /**
         * La diferencia operativa de fondo con el otro transportista: 4PX RECIBE la mercancía, así que no
         * se le puede pedir la guía hasta saber con qué paquete chino le va a llegar.
         */
        @Test
        void noEmiteGuiaHastaQueLaMercanciaVaCaminoDelAlmacen() {
            Order o = pedido("KE");
            SupplierPurchaseEntity sinGuia = new SupplierPurchaseEntity();
            sinGuia.setOrderId(o.getId());
            when(compras.findByOrderId(o.getId())).thenReturn(List.of(sinGuia));

            assertThat(service.readyToShip(o)).isFalse();

            conCompraEnCamino(o);
            assertThat(service.readyToShip(o)).isTrue();
        }

        /**
         * Con dos proveedores y uno sin enviar, la mercancía está a medias. Anunciar media mercancía
         * arranca el reloj del seguimiento del comprador sobre un paquete que no está.
         */
        @Test
        void conVariasComprasHacenFaltaTodasEnCamino() {
            Order o = pedido("KE");
            SupplierPurchaseEntity enCamino = new SupplierPurchaseEntity();
            enCamino.setOrderId(o.getId());
            enCamino.setDomesticTracking("YD1");
            SupplierPurchaseEntity sinGuia = new SupplierPurchaseEntity();
            sinGuia.setOrderId(o.getId());
            when(compras.findByOrderId(o.getId())).thenReturn(List.of(enCamino, sinGuia));

            assertThat(service.readyToShip(o)).isFalse();
        }

        @Test
        void unPedidoAnteriorAQueExistieranLasComprasNoSeQuedaCongelado() {
            Order o = pedido("KE");
            when(compras.findByOrderId(o.getId())).thenReturn(List.of());

            assertThat(service.readyToShip(o)).isTrue();
        }

        /**
         * <b>La guía interna va ANIDADA</b> en {@code express_to_4px_info}. Serializarla un nivel más
         * arriba no da error de validación: el alta se acepta y su almacén se queda con un paquete
         * entrante que no sabe de quién es.
         */
        @Test
        void elAltaAnunciaLaMercanciaConSuGuiaInternaAnidada() {
            Order o = pedido("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");

            FourPxRequests.CreateOrder cuerpo = service.cuerpoDelAlta(o, bulto(), "NX-900-1", "QC");

            assertThat(cuerpo.deliverTypeInfo().deliverType()).isEqualTo("2");
            assertThat(cuerpo.deliverTypeInfo().expressTo4pxInfo()).isNotNull();
            assertThat(cuerpo.deliverTypeInfo().expressTo4pxInfo().trackingNo()).isEqualTo("YD123456789");
            assertThat(cuerpo.deliverTypeInfo().expressTo4pxInfo().expressCompany()).isEqualTo("YUNDA");
        }

        /**
         * Las dos marcas son obligatorias en su esquema. Y la columna {@code brand} del catálogo suele
         * traer el nombre chino de la fábrica: declarar eso identifica al proveedor ante el comprador y
         * pide un {@code FPX_Q_IP}.
         */
        @Test
        void lasDosMarcasViajanYNuncaConElNombreDeLaFabrica() {
            Order o = pedido("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");

            FourPxRequests.DeclareProduct linea = service.cuerpoDelAlta(o, bulto(), "NX-900-1", "QC").parcelList()
                    .getFirst().declareProductInfo().getFirst();

            assertThat(linea.brandExport()).isEqualTo("none");
            assertThat(linea.brandImport()).isEqualTo("none");
            assertThat(linea.hscodeExport()).isEqualTo("61091000");
            assertThat(linea.hscodeImport()).isEqualTo("61091000");
            assertThat(linea.declareProductNameCn()).isEqualTo("棉质T恤");
            assertThat(linea.declareProductNameEn()).isEqualTo("Cotton t-shirt");
        }

        /** La etiqueta se imprime desde street: con numero de casa va «calle numero», y house_number lo lleva solo. */
        @Test
        void elNumeroDeCasaViajaEnHouseNumberYPegadoALaCalle() {
            Order o = pedido("KE");
            o.setShippingHouseNumber("12B");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");

            FourPxRequests.Party destinatario = service.cuerpoDelAlta(o, bulto(), "NX-900-1", "QC").recipientInfo();

            assertThat(destinatario.street()).isEqualTo("Calle Mayor 1 12B");
            assertThat(destinatario.houseNumber()).isEqualTo("12B");
            assertThat(destinatario.district()).isEqualTo("Piso 3");
        }

        @Test
        void sinNumeroDeCasaLaCalleVaTalCualYHouseNumberVacio() {
            Order o = pedido("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");

            FourPxRequests.Party destinatario = service.cuerpoDelAlta(o, bulto(), "NX-900-1", "QC").recipientInfo();

            assertThat(destinatario.street()).isEqualTo("Calle Mayor 1");
            assertThat(destinatario.houseNumber()).isNull();
        }

        /** Su guía recomienda el mismo unitario en los dos sentidos: distintos abren dos bases imponibles. */
        @Test
        void losDosUnitariosSeDeclaranIguales() {
            Order o = pedido("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");

            FourPxRequests.DeclareProduct linea = service.cuerpoDelAlta(o, bulto(), "NX-900-1", "QC").parcelList()
                    .getFirst().declareProductInfo().getFirst();

            assertThat(linea.declareUnitPriceExport()).isEqualByComparingTo(linea.declareUnitPriceImport());
            assertThat(linea.currencyExport()).isEqualTo("USD").isEqualTo(linea.currencyImport());
            assertThat(linea.declareProductCodeQty()).isEqualTo(2);
        }

        /** Dentro de la Unión todo el mensaje va en euros, importes convertidos incluidos. */
        @Test
        void aLaUnionEuropeaSeDeclaraEnEurosYConLosImportesConvertidos() {
            Order o = pedido("ES");
            conCompraEnCamino(o);
            sinValoracionEspecial("ES");

            FourPxRequests.Parcel paquete = service.cuerpoDelAlta(o, bulto(), "NX-900-1", "QC").parcelList().getFirst();

            assertThat(paquete.currency()).isEqualTo("EUR");
            assertThat(paquete.declareProductInfo().getFirst().currencyExport()).isEqualTo("EUR");
            // 30,00 USD de bulto x 0,90
            assertThat(paquete.parcelValue()).isEqualByComparingTo(new BigDecimal("27.00"));
        }

        @Test
        void elPesoVaEnGramosEnterosYLasMedidasEnCentimetros() {
            Order o = pedido("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            ParcelSplitter.Bin conMedidas = new ParcelSplitter.Bin(
                    List.of(new ParcelSplitter.Unit(0, 600, 3000, 250, 180, 90, false)),
                    new ParcelSpec(600, 250, 180, 90, false), 3000);

            FourPxRequests.Parcel paquete = service.cuerpoDelAlta(o, conMedidas, "NX-900-1", "QC").parcelList()
                    .getFirst();

            assertThat(paquete.weight()).isEqualTo(600);
            assertThat(paquete.length()).isEqualByComparingTo(new BigDecimal("25.00"));
            assertThat(paquete.width()).isEqualByComparingTo(new BigDecimal("18.00"));
            assertThat(paquete.height()).isEqualByComparingTo(new BigDecimal("9.00"));
        }

        /**
         * <b>La prueba que evita la guía duplicada y pagada.</b> Sus envíos no se editan y el
         * {@code ref_no} es único por cuenta, así que un reintento tras un corte de red —donde no se sabe
         * si la primera llamada llegó— crearía un segundo envío. Y el «ya existe» se lee por la LONGITUD
         * de {@code data}, no por el {@code result}: 4PX dice «no existe» con un éxito y la lista vacía.
         */
        @Test
        void siElEnvioYaExistiaSeReutilizaEnVezDeDuplicarLaGuia() {
            Order o = pedido("KE");
            cubre("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[{\"consignment_info\":"
                            + "{\"4px_tracking_no\":\"4PX300066295\",\"ds_consignment_no\":\"DS8009\","
                            + "\"logistics_channel_no\":\"UF187112601KE\"}}]}"));

            List<FulfillmentProvider.FulfillmentResult> guias = service.createShipments(o);

            assertThat(guias).singleElement().satisfies(g -> {
                assertThat(g.trackingNumber()).isEqualTo("UF187112601KE");
                assertThat(g.fulfillmentRef()).isEqualTo("DS8009");
            });
            verify(client, never()).call(eq("ds.xms.order.create"), anyString(), any());
        }

        @Test
        void siNoExistiaSeCreaYSeGuardanLosNumerosQueDevuelve() {
            Order o = pedido("KE");
            cubre("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[]}"));
            when(client.call(eq("ds.xms.order.create"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":{\"ds_consignment_no\":\"DS8010\","
                            + "\"4px_tracking_no\":\"800900010807\",\"logistics_channel_no\":\"\"}}"));

            List<FulfillmentProvider.FulfillmentResult> guias = service.createShipments(o);

            assertThat(guias).singleElement().satisfies(g -> {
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
        void laCopiaArchivadaGuardaLoQueDeVerdadSeTransmitio() {
            Order o = pedido("KE");
            cubre("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[]}"));
            when(client.call(eq("ds.xms.order.create"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":{\"4px_tracking_no\":\"800900010807\"}}"));

            FulfillmentProvider.DeclaredLine linea = service.createShipments(o).getFirst().declaration().lines()
                    .getFirst();

            assertThat(linea.brand()).isEqualTo("none");
            assertThat(linea.originCountry()).isEqualTo("CN");
            assertThat(linea.hsCode()).isEqualTo("61091000");
            // Material y uso van a nulo a propósito: en este canal no se mandan, y la copia dice lo que se
            // transmitió, no lo que se podría haber transmitido.
            assertThat(linea.material()).isNull();
            assertThat(linea.purpose()).isNull();
        }

        @Test
        void apagadoNoCreaEnviosYLoDiceComoTransitorio() {
            Order o = pedido("KE");
            apaga();

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .hasMessageContaining("no está operativo").extracting(e -> ((FulfillmentFailure) e).kind())
                    .isEqualTo(FulfillmentFailure.Kind.TRANSIENT);
        }

        /**
         * PERMANENTE porque reintentarlo no va a hacer aparecer una partida arancelaria: el pedido cae de
         * inmediato en la bandeja del panel en vez de gastar tres intentos en silencio.
         */
        @Test
        void unaDeclaracionIncompletaCortaElEnvioComoPermanente() {
            Order o = pedido("KE");
            ProductEntity sinPartida = new ProductEntity();
            sinPartida.setId(productoId);
            sinPartida.setPackageWeightGrams(300);
            when(productos.findById(productoId)).thenReturn(Optional.of(sinPartida));

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .extracting(e -> ((FulfillmentFailure) e).kind()).isEqualTo(FulfillmentFailure.Kind.PERMANENT);
        }

        /**
         * Lo que se rompía: nada revalidaba el canal al emitir. Entre la cotización y la guía el contrato
         * puede cambiar o el pedido ser antiguo, y salía por donde decía la columna, sin mirar qué llevaba.
         */
        @Test
        void antesDeEmitirSeRevalidaElPedidoYCadaBulto() {
            Order o = pedido("KE");
            cubre("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[]}"));
            when(client.call(eq("ds.xms.order.create"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":{\"ds_consignment_no\":\"DS1\"}}"));

            service.createShipments(o);

            org.mockito.Mockito.verify(canalDelEnvio).exigeCanal(o, FourPxFulfillmentService.NOMBRE);
            org.mockito.Mockito.verify(canalDelEnvio, org.mockito.Mockito.atLeastOnce()).exige(eq(o),
                    eq(FourPxFulfillmentService.NOMBRE), any());
        }

        @Test
        void siElBultoNoEsAdmisibleNoSeLlamaAlTransportista() {
            Order o = pedido("KE");
            cubre("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");
            org.mockito.Mockito.doThrow(FulfillmentFailure.canalNoAdmisible("NX-900", "no admite batería"))
                    .when(canalDelEnvio).exige(eq(o), eq(FourPxFulfillmentService.NOMBRE), any());

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .hasMessageStartingWith(FulfillmentFailure.CANAL_NO_ADMISIBLE);
            org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).call(eq("ds.xms.order.create"), anyString(),
                    any());
        }

        /**
         * Sin canal no se inventa uno ni se cotiza en el momento: resolverlo aquí por «el más barato de
         * ahora» emitiría una guía distinta de la que se le cobró al cliente.
         */
        @Test
        void sinCanalNiConfiguradoNiElegidoNoSeInventaNinguno() {
            Order o = pedido("KE");
            o.setShippingChannelCode(null);
            cubre("KE");
            conCompraEnCamino(o);
            sinValoracionEspecial("KE");

            assertThatThrownBy(() -> service.createShipments(o)).isInstanceOf(FulfillmentFailure.class)
                    .hasMessageStartingWith(FulfillmentFailure.CANAL_NO_ADMISIBLE);
        }
    }

    // ================================================================ seguimiento

    @Nested
    @DisplayName("Seguimiento")
    class Seguimiento {

        private final String hitos = "{\"result\":\"1\",\"data\":{\"trackingList\":["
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
        void unaIncidenciaDeAduanaNoSaleEnElSeguimientoDelComprador() {
            String conIncidencia = "{\"result\":\"1\",\"data\":{\"trackingList\":["
                    + "{\"businessLinkCode\":\"FPX_M_HA\",\"occurDatetime\":\"2026-11-03 10:00:00\","
                    + "\"timeZone\":\"UTC+08:00\",\"trackingContent\":\"En vuelo\"},"
                    + "{\"businessLinkCode\":\"FPX_Q_IP\",\"occurDatetime\":\"2026-11-04 10:00:00\","
                    + "\"timeZone\":\"UTC+08:00\",\"trackingContent\":\"海关查验侵权\"}]}}";

            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(respuesta(conIncidencia).data().path("trackingList"), "KE");

            assertThat(snap.steps()).singleElement().extracting(FulfillmentProvider.TrackingStep::description)
                    .isEqualTo("En vuelo");
        }

        /** Pero el DESPACHO de aduana sí es un hito, y de los que el comprador quiere ver. */
        @Test
        void elDespachoDeAduanaSiEsUnHitoDelComprador() {
            FulfillmentProvider.TrackingSnapshot snap = service.aSnapshot(respuesta(hitos).data().path("trackingList"),
                    "KE");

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
        void laHoraDelHitoSaleDeSuHusoYNoSeAsumeUtc() {
            Instant esperado = Instant.parse("2026-11-01T02:00:00Z"); // 10:00 en UTC+08:00

            assertThat(FourPxFulfillmentService.momentoDe(respuesta(hitos).data().path("trackingList").get(0)))
                    .isEqualTo(esperado);
        }

        @Test
        void sinHusoSeAsumeUtcYNoSeRompeElSondeo() {
            assertThat(FourPxFulfillmentService.husoDe("")).isEqualTo(ZoneOffset.UTC);
            assertThat(FourPxFulfillmentService.husoDe(null)).isEqualTo(ZoneOffset.UTC);
            assertThat(FourPxFulfillmentService.husoDe("UTC+08:00")).isEqualTo(ZoneOffset.ofHours(8));
            assertThat(FourPxFulfillmentService.husoDe("GMT-05:00")).isEqualTo(ZoneOffset.ofHours(-5));
            assertThat(FourPxFulfillmentService.husoDe("lo que sea")).isEqualTo(ZoneOffset.UTC);
        }

        /**
         * El estado es el del ÚLTIMO hito, no el más avanzado: si un paquete se devuelve después de un
         * intento de entrega, el pedido no puede quedarse en «entregado».
         */
        @Test
        void elEstadoEsElDelUltimoHitoYNoElMasAvanzado() {
            String conDevolucion = "{\"result\":\"1\",\"data\":{\"trackingList\":["
                    + "{\"businessLinkCode\":\"FPX_S_OK\",\"occurDatetime\":\"2026-11-08 10:00:00\","
                    + "\"timeZone\":\"UTC+00:00\",\"trackingContent\":\"Entregado\"},"
                    + "{\"businessLinkCode\":\"FPX_R_RPDF\",\"occurDatetime\":\"2026-11-09 10:00:00\","
                    + "\"timeZone\":\"UTC+00:00\",\"trackingContent\":\"Devolución\"}]}}";

            assertThat(service.aSnapshot(respuesta(conDevolucion).data().path("trackingList"), "KE").currentStatus())
                    .isEqualTo(OrderStatus.SHIPPED);
        }

        /**
         * El freno de ritmo que pide su API: responden {@code DS000006} si se les llama demasiado seguido,
         * no hay webhook, y el planificador recorre los pedidos activos cada minuto — mientras una
         * trayectoria no cambia cada minuto.
         */
        @Test
        void laMismaGuiaNoSeSondeaDosVecesSeguidas() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any())).thenReturn(respuesta(hitos));

            FulfillmentProvider.TrackingSnapshot primera = service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot segunda = service.track("4PX1", null, "KE");

            assertThat(primera.currentStatus()).isEqualTo(OrderStatus.DELIVERED);
            // La segunda no llama y responde «sin novedad». FORWARDED no hace retroceder al pedido:
            // el estado solo avanza.
            assertThat(segunda.steps()).isEmpty();
            assertThat(segunda.sinDatos()).isTrue();
            verify(client, times(1)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        @Test
        void conElFrenoDesactivadoSeSondeaCadaVez() {
            ReflectionTestUtils.setField(service, "trackMinIntervalMinutes", 0L);
            when(client.call(eq("tr.order.tracking.get"), anyString(), any())).thenReturn(respuesta(hitos));

            service.track("4PX1", null, "KE");
            service.track("4PX1", null, "KE");

            verify(client, times(2)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        @Test
        void guiasDistintasNoSeFrenanEntreSi() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any())).thenReturn(respuesta(hitos));

            service.track("4PX1", null, "KE");
            service.track("4PX2", null, "KE");

            verify(client, times(2)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        @Test
        void apagadoNoInventaUnAvanceDelSeguimiento() {
            apaga();

            assertThat(service.track("4PX1", null, "KE").steps()).isEmpty();
            verify(client, never()).call(anyString(), anyString(), any());
        }
    }

    // ================================================================ seguimiento por fases

    @Nested
    @DisplayName("Seguimiento por fases y sondeo sin datos")
    class SeguimientoPorFases {

        private static final String AT014002 = "{\"data\":null,\"errors\":null,\"msg\":\"未查询到相关物流轨迹\","
                + "\"result\":\"AT014002\"}";

        private String hitos(String... codigosYFechas) {
            StringBuilder sb = new StringBuilder("{\"result\":\"1\",\"data\":{\"trackingList\":[");
            for (int i = 0; i < codigosYFechas.length; i += 2) {
                sb.append(i == 0 ? "" : ",").append("{\"businessLinkCode\":\"").append(codigosYFechas[i])
                        .append("\",\"occurDatetime\":\"").append(codigosYFechas[i + 1])
                        .append("\",\"timeZone\":\"UTC+00:00\",\"trackingContent\":\"texto ").append(codigosYFechas[i])
                        .append("\"}");
            }
            return sb.append("]}}").toString();
        }

        /**
         * <b>El freno de ritmo no es un estado.</b> Antes devolvía FORWARDED y el sondeo lo escribía en el
         * bulto: un paquete entregado volvía a «registrado», y su aviso de entrega podía repetirse.
         */
        @Test
        void conElFrenoPuestoNoSeDiceNadaDelBulto() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenReturn(respuesta(hitos("FPX_S_OK", "2026-11-08 10:00:00")));

            service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot frenada = service.track("4PX1", null, "KE");

            assertThat(frenada.sinDatos()).isTrue();
            assertThat(frenada.steps()).isEmpty();
        }

        @Test
        void apagadoNoDiceNadaDelBulto() {
            apaga();

            assertThat(service.track("4PX1", null, "KE").sinDatos()).isTrue();
        }

        @Test
        void unErrorDeRedNoDiceNadaDelBulto() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenThrow(new IllegalStateException("4PX: fallo de red"));

            assertThat(service.track("4PX1", null, "KE").sinDatos()).isTrue();
        }

        /**
         * MEDIDO contra producción el 24-nov: «sin trayectoria» NO es {@code result=1} ni trae
         * {@code errors}, es {@code result="AT014002"}. Tratarlo como fallo llenaba el registro de avisos de
         * un envío recién creado que simplemente aún no tiene hitos.
         */
        @Test
        void at014002EsSinDatosYNoUnFallo() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenThrow(FourPxErrorCode.failure("tr.order.tracking.get", respuesta(AT014002)));

            FulfillmentProvider.TrackingSnapshot snap = service.track("4PX1", null, "KE");

            assertThat(snap.sinDatos()).isTrue();
            assertThat(snap.incidents()).isEmpty();
        }

        /** DS000006 es «llamas demasiado»: la guía se deja en paz más tiempo, aunque el freno normal esté apagado. */
        @Test
        void elLimiteDeRitmoAlargaElFrenoDeEsaGuia() {
            ReflectionTestUtils.setField(service, "trackMinIntervalMinutes", 0L);
            String limite = "{\"result\":\"0\",\"msg\":\"操作太频繁\",\"errors\":[{\"error_code\":\"DS000006\","
                    + "\"error_msg\":\"操作太频繁\"}]}";
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenThrow(FourPxErrorCode.failure("tr.order.tracking.get", respuesta(limite)));

            service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot segunda = service.track("4PX1", null, "KE");

            assertThat(segunda.sinDatos()).isTrue();
            verify(client, times(1)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        /** El botón del panel no espera media hora: salta el freno, y a la guía apartada por DS000006 no la salta el freno normal. */
        @Test
        void elAdminSaltaElFrenoNormal() {
            when(client.call(eq("tr.order.tracking.get"), anyString(), any()))
                    .thenReturn(respuesta(hitos("FPX_S_OK", "2026-11-08 10:00:00")));

            service.track("4PX1", null, "KE");
            FulfillmentProvider.TrackingSnapshot delAdmin = service.trackSinFreno("4PX1", null, "KE");

            assertThat(delAdmin.sinDatos()).isFalse();
            assertThat(delAdmin.phase()).isEqualTo(ShipmentPhase.ENTREGADO);
            verify(client, times(2)).call(eq("tr.order.tracking.get"), anyString(), any());
        }

        /**
         * Un código con una forma que no reconocemos se GUARDA como hito pero NO adelanta nada: antes
         * contaba como SHIPPED y adelantaba el pedido por un código que quizá ni es de seguimiento.
         */
        @Test
        void unCodigoDesconocidoGuardaElHitoYNoAvanzaElEstado() {
            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(respuesta(hitos("FPX_C_LS", "2026-11-01 10:00:00", "AA", "2026-11-02 10:00:00")).data()
                            .path("trackingList"), "KE");

            assertThat(snap.steps()).hasSize(2);
            assertThat(snap.steps().get(1).status()).isEqualTo(OrderStatus.FORWARDED);
            assertThat(snap.steps().get(1).phase()).isNull();
            assertThat(snap.currentStatus()).isEqualTo(OrderStatus.FORWARDED);
            assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_ALMACEN);
        }

        @Test
        void cadaTramoDeclaraSuFase() {
            ShipmentPhase[] esperadas = {ShipmentPhase.EN_ALMACEN, ShipmentPhase.EN_TRANSITO, ShipmentPhase.EN_ADUANA,
                    ShipmentPhase.EN_REPARTO, ShipmentPhase.ENTREGADO};
            String[] codigos = {"FPX_C_LS", "FPX_M_HA", "FPX_I_AC", "FPX_D_OFD", "FPX_S_OK"};
            for (int i = 0; i < codigos.length; i++) {
                FulfillmentProvider.TrackingSnapshot snap = service.aSnapshot(
                        respuesta(hitos(codigos[i], "2026-11-01 10:00:00")).data().path("trackingList"), "KE");
                assertThat(snap.phase()).as(codigos[i]).isEqualTo(esperadas[i]);
            }
        }

        /** Una incidencia de aduana no es un hito del comprador, pero SÍ fija la fase y sale para abrir la fila. */
        @Test
        void unaIncidenciaFijaLaFaseYSaleParaElPanel() {
            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(respuesta(hitos("FPX_M_HA", "2026-11-03 10:00:00", "FPX_Q_IP", "2026-11-04 10:00:00"))
                            .data().path("trackingList"), "KE");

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
        void siElViajeSigueDespuesDeLaIncidenciaLaFaseSigue() {
            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(respuesta(hitos("FPX_Q_IP", "2026-11-04 10:00:00", "FPX_M_HA", "2026-11-05 10:00:00"))
                            .data().path("trackingList"), "KE");

            assertThat(snap.phase()).isEqualTo(ShipmentPhase.EN_TRANSITO);
            assertThat(snap.incidents()).hasSize(1);
        }

        /** Devolución: fase DEVUELTO + una incidencia, y el estado del pedido sigue en SHIPPED. */
        @Test
        void unaDevolucionEsFaseDevueltaMasIncidencia() {
            FulfillmentProvider.TrackingSnapshot snap = service
                    .aSnapshot(respuesta(hitos("FPX_D_OFD", "2026-11-04 10:00:00", "FPX_R_RPDF", "2026-11-05 10:00:00"))
                            .data().path("trackingList"), "KE");

            assertThat(snap.phase()).isEqualTo(ShipmentPhase.DEVUELTO);
            assertThat(snap.currentStatus()).isEqualTo(OrderStatus.SHIPPED);
            assertThat(snap.incidents()).singleElement().satisfies(i -> assertThat(i.ourFault()).isFalse());
        }

        @Test
        void elEnlaceDeSeguimientoLlevaLaGuia() {
            assertThat(service.trackingUrl("ABC123")).contains("4px").endsWith("ABC123");
            assertThat(service.trackingUrl(" ")).isNull();
        }

        /** El número de última milla llega vacío al crear y se completa después, con la consulta del envío. */
        @Test
        void completaElNumeroDeUltimaMillaCuandoLoHayYSoloEntonces() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(
                            respuesta("{\"result\":\"1\",\"data\":[{\"consignment_info\":{\"4px_tracking_no\":\"4PX9\","
                                    + "\"logistics_channel_no\":\"RS12345\"}}]}"))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[{\"consignment_info\":"
                            + "{\"4px_tracking_no\":\"4PX9\",\"logistics_channel_no\":\"\"}}]}"));

            assertThat(service.numeroDeSeguimientoDefinitivo("NX-1-1", true)).contains("RS12345");
            assertThat(service.numeroDeSeguimientoDefinitivo("NX-1-1", true)).isEmpty();
        }

        /** Sin el botón del admin, la misma guía no se consulta dos veces seguidas. */
        @Test
        void elNumeroDeUltimaMillaTambienLlevaFreno() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any())).thenReturn(
                    respuesta("{\"result\":\"1\",\"data\":[{\"consignment_info\":{\"4px_tracking_no\":\"4PX9\","
                            + "\"logistics_channel_no\":\"\"}}]}"));

            service.numeroDeSeguimientoDefinitivo("NX-1-1", false);
            service.numeroDeSeguimientoDefinitivo("NX-1-1", false);

            verify(client, times(1)).call(eq("ds.xms.order.get"), anyString(), any());
        }
    }

    // ================================================================ etiqueta y estado

    @Nested
    @DisplayName("Etiqueta, estado y canales")
    class EtiquetaYEstado {

        @Test
        void laEtiquetaSaleDeLosTresEnlacesQueDevuelvenYLaFusionadaPrimero() {
            when(client.call(eq("ds.xms.label.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":{\"label_barcode\":\"JL789\","
                            + "\"label_url_info\":{\"logistics_label\":\"https://4px/etiqueta.pdf\","
                            + "\"custom_label\":\"https://4px/declaracion.pdf\"}}}"));

            assertThat(service.labelFor("NX-900-1")).isEqualTo("https://4px/etiqueta.pdf");
        }

        @Test
        void sinEtiquetaNoSeDevuelveUnEnlaceVacio() {
            when(client.call(eq("ds.xms.label.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[]}"));

            assertThatThrownBy(() -> service.labelFor("NX-900-1")).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("NX-900-1");
        }

        /**
         * De aquí salen los pesos VERIFICADOS en almacén, que son los que facturan, y la marca de zona
         * remota — un recargo que no se conoce hasta que ellos lo comprueban.
         */
        @Test
        void elEstadoTraeLosPesosVerificadosYLaZonaRemota() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[{\"consignment_info\":"
                            + "{\"consignment_status\":\"C\",\"4px_tracking_no\":\"305646756838\","
                            + "\"logistics_channel_no\":\"UF187\",\"oda_result_sign\":\"Y\",\"is_hold_sign\":\"N\"},"
                            + "\"parcel_confirm_info\":{\"confirm_parcel_weight\":640}}]}"));

            assertThat(service.estadoDe("NX-900-1")).get().satisfies(e -> {
                assertThat(e.estado()).isEqualTo("C");
                assertThat(e.pesoVerificadoGramos()).isEqualTo(640);
                assertThat(e.zonaRemota()).isTrue();
                assertThat(e.retenido()).isFalse();
            });
        }

        /** «No existe» es un ÉXITO con la lista vacía, no el error que documentan. */
        @Test
        void unEnvioQueNoExisteNoEsUnErrorSinoUnVacio() {
            when(client.call(eq("ds.xms.order.get"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[]}"));

            assertThat(service.estadoDe("INVENTADO")).isEmpty();
        }

        /**
         * Es la única fuente fiable del código de canal: su catálogo público es comercial y no dice qué
         * puede usar esta cuenta.
         */
        @Test
        void losCanalesAbiertosSalenDeSuPropiaInterfaz() {
            when(client.call(eq("ds.xms.logistics_product.getlist"), anyString(), any()))
                    .thenReturn(respuesta("{\"result\":\"1\",\"data\":[{\"logistics_product_code\":\"A6\","
                            + "\"logistics_product_name_en\":\"LYT GH\",\"billing_volume_weight\":\"N\"}]}"));

            assertThat(service.logisticsProducts()).singleElement()
                    .satisfies(c -> assertThat(c.countryCode()).isEqualTo("A6"));
        }

        @Test
        void anularExigeMotivoYUnRechazoNoRevientaElPanel() {
            when(client.call(eq("ds.xms.order.cancel"), anyString(), any()))
                    .thenThrow(new FulfillmentFailure(FulfillmentFailure.Kind.PERMANENT, "DS000014"));

            assertThat(service.cancelShipment("NX-900-1", "pedido cancelado por el comprador")).isFalse();
        }
    }
}
