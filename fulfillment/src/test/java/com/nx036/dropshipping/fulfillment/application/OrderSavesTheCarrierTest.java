package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.BusinessException;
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
import com.nx036.dropshipping.shipping.domain.enums.NoShippingReason;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * El pedido recuerda POR QUIÉN se cobró el envío.
 *
 * <p>Con un solo transportista bastaba con guardar el código de la línea. Con dos no: un {@code FZZXR}
 * de YunExpress y un {@code 1868922929754472449} de SEGUNDO no se distinguen mirándolos, y despachar por el
 * que no era significa cobrar un porte y pagar otro.
 *
 * <p>Y hay un fallo más silencioso todavía. Al cobrar, la forma de envío elegida se <b>revalida contra
 * una cotización nueva</b> —el código llega del navegador y aceptarlo a ciegas dejaría pagar el precio
 * de un canal más barato—. Si esa cotización solo le pregunta a un transportista, la opción de SEGUNDO que el
 * cliente eligió no aparece, el resolutor la da por inválida y cae a la más barata de YunExpress: el
 * cliente elige una cosa y se le cobra y se le envía otra. Es la misma familia de fallo que el descuadre
 * de esta mañana, por otra puerta, así que aquí se fija que el cobro cotiza con el mismo enrutador que
 * la vista previa.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderSavesTheCarrierTest {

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

    /** Las dos opciones que ve el cliente: la de SEGUNDO es más barata que la de YunExpress. */
    private static final ShippingOption SECOND_CARRIER = new ShippingOption("1868922929754472449",
            "YunExpress Ordinary", 767, 8, 15, "SEGUNDO");
    private static final ShippingOption YUNEXPRESS_CARRIER = new ShippingOption("FZZXR", "Apparel line", 785, 5, 8,
            "YUNEXPRESS");

    private Order stored;

    @BeforeEach
    void cartReadyToPay() {
        // Sin bolsas asignadas: estas pruebas no miden la subvención, y un mock sin preparar devolvería
        // null donde el contrato dice que siempre hay dos importes.
        org.mockito.Mockito.lenient().when(productSubsidyService.bagsFor(org.mockito.ArgumentMatchers.any()))
                .thenReturn(com.nx036.dropshipping.pricing.application.service.ProductSubsidyService.Bags.NONE);
        ProductEntity p = new ProductEntity();
        p.setId(PRODUCT);
        p.setSlug("camiseta");
        p.setBasePrice(new BigDecimal("9.00"));
        p.setHsCode("610910");
        p.setImages(new ArrayList<>());
        p.setStatus(ProductStatus.ACTIVE);
        when(productRepository.findById(PRODUCT)).thenReturn(Optional.of(p));
        when(pricingService.priceFor(any(), any(), anyInt(), any()))
                .thenReturn(new PricedAmount(new BigDecimal("1.34"), new BigDecimal("10.00"), new BigDecimal("10.00"),
                        "USD", "$", null, null, null, null, null, null, null, null, null));

        when(router.anyReaches(anyString())).thenReturn(true);
        when(router.quote(anyString(), any(), anyList())).thenReturn(new ShippingQuote(true, "ES", 767, "Transportista",
                "Standard", 8, 15, "EU", List.of(SECOND_CARRIER, YUNEXPRESS_CARRIER)));
        when(referralProgram.referralDiscountCents(any(), anyLong())).thenReturn(0L);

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
            stored = o;
            when(orderRepository.findById(o.getId())).thenReturn(Optional.of(o));
            return o;
        });
        UserEntity user = new UserEntity();
        user.setId(USER);
        user.setEmail("comprador@example.com");
        user.setLanguage("es");
        when(userRepository.findById(USER)).thenReturn(Optional.of(user));
    }

    private void buyChoosing(String shippingCode) {
        buyChoosing(shippingCode, null);
    }

    private void buyChoosing(String shippingCode, String carrier) {
        MeCheckoutDtoIn req = new MeCheckoutDtoIn();
        req.setPaymentMethod("WALLET");
        req.setShippingOptionCode(shippingCode);
        req.setShippingCarrier(carrier);
        req.setShippingAddressInline(new AddressInput("Nombre Apellido", "+34600000000", "comprador@example.com",
                "Calle 1", null, "Madrid", "Madrid", "28001", "ES"));
        MeCheckoutDtoIn.Item item = new MeCheckoutDtoIn.Item();
        item.setProductId(PRODUCT);
        item.setQuantity(1);
        req.setItems(List.of(item));
        subject.checkout(USER, req, null);
    }

    @Test
    @DisplayName("elegir una opción de SEGUNDO deja el pedido marcado como de SEGUNDO")
    void savesTheCarrierOfTheChosenOption() {
        buyChoosing(SECOND_CARRIER.code());

        assertThat(stored.getShippingCarrier()).as("sin esto, al despachar no se sabe a quién pedirle la guía")
                .isEqualTo("SEGUNDO");
        assertThat(stored.getShippingChannelCode()).isEqualTo(SECOND_CARRIER.code());
    }

    @Test
    @DisplayName("elegir una opción de YunExpress deja el pedido marcado como de YunExpress")
    void alsoSavesTheOtherCarrier() {
        buyChoosing(YUNEXPRESS_CARRIER.code());

        assertThat(stored.getShippingCarrier()).isEqualTo("YUNEXPRESS");
        assertThat(stored.getShippingChannelCode()).isEqualTo("FZZXR");
    }

    @Test
    @DisplayName("el cobro cotiza con el enrutador, o la opción del otro transportista no existiría")
    void theChargeAsksBothCarriers() {
        buyChoosing(SECOND_CARRIER.code());

        // Si el cobro cotizara solo contra un transportista, la opción de SEGUNDO no aparecería en la
        // cotización de revalidación, se daría por inválida y se caería a la más barata de YunExpress:
        // el cliente elige una cosa y se le cobra y se le envía otra.
        assertThat(stored.getShippingCarrier()).isEqualTo("SEGUNDO");
        assertThat(stored.getShippingChannelCode()).isEqualTo(SECOND_CARRIER.code());
    }

    @Test
    @DisplayName("un código inventado no cuela: se cae a la más barata, con su transportista")
    void aMadeUpCodeFallsBackToTheCheapest() {
        buyChoosing("CANAL-QUE-NO-EXISTE");

        assertThat(stored.getShippingChannelCode())
                .as("el código llega del navegador: aceptarlo sin revalidar dejaría elegir precio")
                .isEqualTo(SECOND_CARRIER.code());
        assertThat(stored.getShippingCarrier()).isEqualTo("SEGUNDO");
    }

    @Test
    @DisplayName("sin elegir nada se cobra la más barata y queda anotado quién la lleva")
    void withoutChoosingTheCheapestIsCharged() {
        buyChoosing(null);

        assertThat(stored.getShippingChannelCode()).isEqualTo(SECOND_CARRIER.code());
        assertThat(stored.getShippingCarrier()).isEqualTo("SEGUNDO");
    }

    // ------------------------------------------------------------------ el pedido no nace sin canal

    @Test
    @DisplayName("con la cotización no soportada el pedido se rechaza: no nace con envío 0 y sin canal")
    void anUnsupportedQuoteCreatesNoOrder() {
        // Lo que se rompía: el backend creaba el pedido igualmente, con envío 0 y sin canal ni
        // transportista, y solo lo frenaba el front. Quien llamase a la API directamente —o un front
        // desfasado— obtenía mercancía enviada gratis por un canal que nadie había elegido.
        when(router.quote(anyString(), any(), anyList())).thenReturn(ShippingQuote.unsupported("ES"));

        assertThatThrownBy(() -> buyChoosing(null)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo("SHIPPING_NOT_AVAILABLE");
        assertThat(stored).as("no se llegó a guardar ningún pedido").isNull();
    }

    @Test
    @DisplayName("una cotización soportada pero SIN opciones (tabla de zonas) tampoco crea pedido")
    void aQuoteWithoutOptionsCreatesNoOrder() {
        when(router.quote(anyString(), any(), anyList()))
                .thenReturn(new ShippingQuote(true, "ES", 1200, "YUNEXPRESS", "Standard", 8, 15, "EU"));

        assertThatThrownBy(() -> buyChoosing(null)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo("SHIPPING_NOT_AVAILABLE");
        assertThat(stored).isNull();
    }

    @Test
    @DisplayName("si el motivo es un producto sin partida, el error lo dice con su propio código")
    void aProductWithoutHsCodeHasItsOwnError() {
        when(router.quote(anyString(), any(), anyList()))
                .thenReturn(ShippingQuote.unsupported("ES", NoShippingReason.PRODUCTO_SIN_PARTIDA));

        assertThatThrownBy(() -> buyChoosing(null)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo("SHIPPING_PRODUCT_WITHOUT_CUSTOMS_CODE");
    }

    // ------------------------------------------------------------------ por (transportista, código)

    /** El mismo código de canal ofrecido por dos transportistas distintos, a precios distintos. */
    private void twoCarriersWithTheSameCode() {
        ShippingOption parcelOneEvent = new ShippingOption("QC", "Standard", 500, 8, 15, "SEGUNDO");
        ShippingOption ofAnother = new ShippingOption("QC", "Standard", 900, 5, 8, "YUNEXPRESS");
        when(router.quote(anyString(), any(), anyList())).thenReturn(new ShippingQuote(true, "ES", 500, "Transportista",
                "Standard", 8, 15, "EU", List.of(parcelOneEvent, ofAnother)));
    }

    /** El porte base con el que el pedido calculó sus totales: el de la opción que se resolvió. */
    private int chargedBaseShipping() {
        org.mockito.ArgumentCaptor<Integer> shipping = org.mockito.ArgumentCaptor.forClass(Integer.class);
        org.mockito.Mockito.verify(checkoutTotalsService).computeWithCap(any(), any(), anyInt(), anyInt(), any(),
                shipping.capture(), any(), anyList(), any(), any(), any());
        return shipping.getValue();
    }

    @Test
    @DisplayName("con el mismo código en dos transportistas, el que eligió el cliente es el que se cobra")
    void theSameCodeIsDistinguishedByCarrier() {
        // Lo que se rompía: el resolutor casaba solo por código y devolvía SIEMPRE el primero. Elegir la
        // opción de 9,00 € de YunExpress cobraba la de 5,00 € del otro —y el pedido salía por quien nadie
        // había elegido, con otro régimen fiscal—.
        twoCarriersWithTheSameCode();

        buyChoosing("QC", "YUNEXPRESS");

        assertThat(stored.getShippingCarrier()).isEqualTo("YUNEXPRESS");
        assertThat(chargedBaseShipping()).as("el porte cobrado es el de la opción de YunExpress").isEqualTo(900);
    }

    @Test
    @DisplayName("sin transportista en la petición se conserva el comportamiento por código")
    void withoutCarrierItMatchesByCode() {
        // El front y el móvil todavía no mandan el transportista: no se les puede romper la compra.
        twoCarriersWithTheSameCode();

        buyChoosing("QC", null);

        assertThat(stored.getShippingCarrier()).isEqualTo("SEGUNDO");
        assertThat(chargedBaseShipping()).isEqualTo(500);
    }

    @Test
    @DisplayName("un transportista que no ofrece ese código no se toma por otro: cae a la más barata")
    void aCarrierNotOfferingTheCodeFallsBackToTheCheapest() {
        buyChoosing(YUNEXPRESS_CARRIER.code(), "SEGUNDO");

        assertThat(stored.getShippingCarrier()).as("FZZXR es de YunExpress; SEGUNDO no lo ofrece").isEqualTo("SEGUNDO");
        assertThat(stored.getShippingChannelCode()).isEqualTo(SECOND_CARRIER.code());
    }
}
