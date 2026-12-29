package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NotificationsPublisher;
import com.nx036.dropshipping.orders.api.dto.OrderDtos.AddressInput;
import com.nx036.dropshipping.orders.api.dto.in.MeCheckoutDtoIn;
import com.nx036.dropshipping.orders.application.port.BuyerShops;
import com.nx036.dropshipping.orders.application.port.OrderWebhooks;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.orders.application.port.SupplierPurchases;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.orders.application.service.OperatorCommissionService;
import com.nx036.dropshipping.orders.application.service.OrderEmailService;
import com.nx036.dropshipping.orders.application.service.StockService;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.application.usecase.WalletUseCase;
import com.nx036.dropshipping.orders.application.usecase.impl.OrderUseCaseImpl;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderIndexer;
import com.nx036.dropshipping.orders.infrastructure.integration.search.OrderSearchService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.FulfillmentRouter;
import com.nx036.dropshipping.shipping.application.service.UnserviceableZoneService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Con qué país se calcula el MARGEN del pedido, y con cuántos céntimos exactos se cobra.
 *
 * <p>Regla de negocio (decisión del dueño, 18-ago-2026): <b>el margen va por el país del COMPRADOR</b>
 * —el que manda el front en {@code X-Country}, que es su país de registro—, no por el destino del
 * paquete. Quien se registra en México ve y paga precio de México aunque mande el paquete a España; para
 * pagar precio español hay que registrarse en España. El IVA y el arancel son otra cosa y siguen yendo
 * por el país de ENTREGA, porque los fija la aduana del destino.
 *
 * <p>Esto se descubrió certificando en local: el mismo carrito enseñaba 23,19 $ y cobraba 22,66 $. La
 * ficha y la vista previa ya tarificaban por el país del comprador, pero el cobro lo pisaba con el país
 * de la dirección de envío, así que en cuanto los dos países se separaban el cargo dejaba de coincidir
 * con lo enseñado. Ninguna de las 4.448 pruebas lo vio porque todas cotizaban y cobraban con el mismo
 * país: el descuadre sólo aparece cuando se separan, que es justo lo que estos casos hacen.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderMarginCountryTest {

    @Mock
    com.nx036.dropshipping.orders.domain.repository.OrderRepository orderRepository;
    @Mock
    com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderRepository orderEntityRepository;
    @Mock
    ProductRepository productRepository;
    @Mock
    ProductVariantRepository variantRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    BuyerShops buyerShops;
    @Mock
    UserAddressRepository userAddressRepository;
    @Mock
    OrderWebhooks webhooks;
    @Mock
    WalletUseCase walletUseCase;
    @Mock
    NotificationsPublisher notificationsPublisher;
    @Mock
    PricingService pricingService;
    @Mock
    ReferralProgram referralProgram;
    @Mock
    StockService stockService;
    @Mock
    PaymentUseCase paymentUseCase;
    @Mock
    OrderEmailService orderEmailService;
    @Mock
    FulfillmentProvider fulfillment;
    @Mock
    FulfillmentRouter router;
    @Mock
    CheckoutTotalsService checkoutTotalsService;
    @Mock
    ProductSubsidyService productSubsidyService;
    @Mock
    OperatorCommissionService operatorCommissionService;
    @Mock
    OrderIndexer orderIndexer;
    @Mock
    OrderSearchService orderSearchService;
    @Mock
    SupplierPurchases supplierPurchases;

    @org.mockito.Mock
    com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService declarationGroups;
    @Mock
    UnserviceableZoneService unserviceableZoneService;
    @Spy
    CustomsDutyLinesService customsDutyLinesService = new CustomsDutyLinesService(null);
    /** Sin escalera de cantidades: estas pruebas miden otra cosa y un tramo la falsearía. */
    @Mock
    ProductPriceTierRepository priceTierRepository;

    @InjectMocks
    private OrderUseCaseImpl subject;

    private static final UUID USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PRODUCT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String DESTINATION = "ES";

    /** Qué país veía el tarificador en cada consulta de precio del pedido. */
    private final List<String> countriesAtPricing = new ArrayList<>();
    private Order savedOrder;

    @BeforeEach
    void catalogAndChargeReady() {
        // Sin bolsas asignadas: estas pruebas no miden la subvención, y un mock sin preparar devolvería
        // null donde el contrato dice que siempre hay dos importes.
        org.mockito.Mockito.lenient().when(productSubsidyService.bagsFor(org.mockito.ArgumentMatchers.any()))
                .thenReturn(com.nx036.dropshipping.pricing.application.service.ProductSubsidyService.Bags.NONE);
        unitPrice(new BigDecimal("10.00"));
        when(router.anyReaches(anyString())).thenReturn(true);
        lenient().when(router.quote(anyString(), any(), anyList()))
                .thenReturn(new ShippingQuote(true, DESTINATION, 0, "YunExpress", "Standard", 7, 15, "EU",
                        List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        // Un carrito de más de 2 kg se cotiza en varios bultos (13-dic-2026): misma respuesta.
        lenient().when(router.quoteAllParcels(anyString(), anyList(), anyList()))
                .thenReturn(new ShippingQuote(true, DESTINATION, 0, "YunExpress", "Standard", 7, 15, "EU",
                        List.of(new ShippingOption("THPHR", "Global line", 0, 7, 15, "YUNEXPRESS"))));
        when(referralProgram.referralDiscountCents(any(), anyLong())).thenReturn(0L);

        ProductEntity p = new ProductEntity();
        p.setId(PRODUCT);
        p.setSlug("gafas");
        p.setBasePrice(new BigDecimal("9.00"));
        p.setImages(new ArrayList<>());
        p.setStatus(ProductStatus.ACTIVE);
        when(productRepository.findById(PRODUCT)).thenReturn(Optional.of(p));

        CheckoutTotalsService.CheckoutTotals totals = mock(CheckoutTotalsService.CheckoutTotals.class);
        when(totals.blocked()).thenReturn(false);
        when(totals.shippingCents()).thenReturn(0);
        when(totals.taxCents()).thenReturn(0);
        when(totals.saleTax()).thenReturn(SaleTax.NONE);
        when(checkoutTotalsService.computeWithCap(any(), any(), anyInt(), anyInt(), any(), anyInt(), any(), anyList(),
                any(), any(), any()))
                .thenAnswer(inv -> new CheckoutTotalsService.WithLimit(totals, inv.getArgument(4), null, List.of(), 0));

        when(orderRepository.save(any())).thenAnswer(i -> {
            Order o = i.getArgument(0);
            if (o.getId() == null) {
                o.setId(UUID.randomUUID());
            }
            savedOrder = o;
            when(orderRepository.findById(o.getId())).thenReturn(Optional.of(o));
            return o;
        });
        UserEntity user = new UserEntity();
        user.setId(USER);
        user.setEmail("comprador@example.com");
        user.setLanguage("es");
        when(userRepository.findById(USER)).thenReturn(Optional.of(user));
    }

    @AfterEach
    void clearsTheThread() {
        PricingCountryHolder.clear();
    }

    /** El tarificador anota el país que ve y devuelve el precio pedido. */
    private void unitPrice(BigDecimal retailUsd) {
        when(pricingService.priceFor(any(), any(), anyInt(), any())).thenAnswer(inv -> {
            countriesAtPricing.add(PricingCountryHolder.get());
            return new PricedAmount(new BigDecimal("1.34"), retailUsd, retailUsd, "USD", "$", null, null, null, null,
                    null, null, null, null, null);
        });
    }

    private void buy(int units) {
        MeCheckoutDtoIn req = new MeCheckoutDtoIn();
        req.setPaymentMethod("WALLET");
        req.setShippingAddressInline(new AddressInput("Nombre Apellido", "+34600000000", "comprador@example.com",
                "Calle 1", null, "Madrid", "Madrid", "28001", DESTINATION));
        MeCheckoutDtoIn.Item item = new MeCheckoutDtoIn.Item();
        item.setProductId(PRODUCT);
        item.setQuantity(units);
        req.setItems(List.of(item));
        subject.checkout(USER, req, null);
    }

    // ------------------------------------------------------------------ el país que manda

    @Test
    @DisplayName("el margen se cobra por el país del COMPRADOR, no por el destino del paquete")
    void theMarginFollowsTheBuyerCountry() {
        // Comprador registrado en México que manda el paquete a España.
        PricingCountryHolder.set("MX");

        buy(2);

        assertThat(countriesAtPricing)
                .as("con MX manda la regla global (120 %) y con ES la de la UE (104 %): 53 céntimos "
                        + "de diferencia en este carrito, y lo enseñado deja de ser lo cobrado")
                .containsOnly("MX");
    }

    @Test
    @DisplayName("sin país del comprador no se usa el del destino: se cae a la regla global")
    void withoutBuyerCountryTheDestinationDoesNotDecide() {
        PricingCountryHolder.clear();

        buy(1);

        assertThat(countriesAtPricing)
                .as("un invitado sin geolocalizar paga la tarifa global, no la del sitio al que envía")
                .containsOnlyNulls();
    }

    @Test
    @DisplayName("al terminar, el hilo queda como estaba: el pedido no contamina la petición")
    void theThreadIsLeftAsItWas() {
        PricingCountryHolder.set("MX");

        buy(1);

        assertThat(PricingCountryHolder.get())
                .as("los hilos vienen de un pool: dejarlo cambiado tarifica mal la SIGUIENTE petición").isEqualTo("MX");
    }

    // ------------------------------------------------------------------ el céntimo exacto

    @ParameterizedTest(name = "{0} $/ud × {1} = {2} céntimos")
    @CsvSource({
            // Redondeo del céntimo: HALF_UP, el mismo que el catálogo y la vista previa. La mitad
            // exacta sube, que es lo que el cliente ha visto en la ficha.
            "5.475, 1, 548", "5.474, 1, 547", "5.005, 1, 501", "0.005, 1, 1", "9.995, 1, 1000",
            // Y el importe de línea multiplica el céntimo ya redondeado, no el decimal crudo: si se
            // multiplicara antes, 5,475 × 4 daría 2.190 y el cliente vería cuatro veces 5,48 = 21,92.
            "5.475, 4, 2192", "0.005, 100, 100",
            // Céntimo exacto sin decimales que redondear: no puede desviarse ni por arriba ni por abajo.
            "12.00, 3, 3600",})
    @DisplayName("el céntimo cobrado sale de redondear el precio al alza en la mitad exacta")
    void theChargedCentMatchesTheProductSheet(String retailUsd, int units, int expectedLineCents) {
        PricingCountryHolder.set("MX");
        unitPrice(new BigDecimal(retailUsd));

        buy(units);

        assertThat(savedOrder.getItems().get(0).getLineTotalCents())
                .as("lo que se cobra por la línea tiene que ser lo que el cliente sumó en pantalla")
                .isEqualTo(expectedLineCents);
    }
}
