package com.nx036.dropshipping.fulfillment.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.fulfillment.application.service.ShipmentChannel.Verification;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CarrierContractService;
import com.nx036.dropshipping.shipping.application.service.CarrierEligibilityService;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
import com.nx036.dropshipping.testsupport.ContractedLine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * La revalidación del canal justo antes de emitir cada guía.
 *
 * <p>Al cotizar se comprobaba que el canal admitía la mercancía, y nada más después. Entre la cotización
 * y la emisión puede cambiar el contrato, perderse una partida o aparecer un pedido antiguo sin canal; en
 * todos los casos el pedido caía en el transportista por defecto y el almacén lo rechazaba con el pedido
 * ya cobrado. Estas pruebas fijan que a cada bulto se le pregunta lo mismo que al cotizar, y que lo que no
 * se puede comprobar no sale.
 */
class ShipmentChannelTest {

    private final ProductRepository products = mock(ProductRepository.class);
    private final CarrierDestinationTermsRepository conditions = mock(CarrierDestinationTermsRepository.class);
    private ShipmentChannel channel;

    private static final UUID TSHIRT = UUID.randomUUID();
    private static final UUID MUG = UUID.randomUUID();
    private static final UUID WATCH = UUID.randomUUID();
    private static final UUID WITHOUT_HS_CODE = UUID.randomUUID();
    private static final UUID DELETED = UUID.randomUUID();

    @BeforeEach
    void realContract() {
        // El contrato REAL de las doce líneas, más los topes de valor que se prueban aquí.
        CarrierContractService contract = new CarrierContractService(contractedRules(), conditions,
                mock(CurrencyRateService.class));
        CarrierEligibilityService eligibility = new CarrierEligibilityService(contract);
        channel = new ShipmentChannel(eligibility, contract, products);
        product(TSHIRT, "610910", "NONE");
        product(MUG, "691200", "NONE");
        product(WATCH, "910211", "BUILT_IN");
        product(WITHOUT_HS_CODE, null, "NONE");
        lenient().when(products.findById(DELETED)).thenReturn(Optional.empty());
    }

    private static CarrierChannelRuleRepository contractedRules() {
        CarrierChannelRuleRepository rules = mock(CarrierChannelRuleRepository.class);
        for (ContractedLine line : ContractedLine.ALL) {
            lenient().when(rules.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(line.carrier(), line.channel()))
                    .thenReturn(Optional.of(CarrierChannelRuleEntity.builder().carrier(line.carrier())
                            .channelCode(line.channel()).allowedChapters(line.chapters()).allowsBattery(line.battery())
                            .active(true).build()));
        }
        return rules;
    }

    private void product(UUID id, String tariffLine, String battery) {
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setHsCode(tariffLine);
        p.setBatteryType(battery);
        lenient().when(products.findById(id)).thenReturn(Optional.of(p));
    }

    private static Order placeOrder(String carrier, String codeText, UUID... productsOfTheLines) {
        Order o = new Order();
        o.setOrderNumber("NX-1");
        o.setShippingCarrier(carrier);
        o.setShippingChannelCode(codeText);
        o.setShippingCountry("ES");
        List<OrderItem> items = new ArrayList<>();
        for (UUID id : productsOfTheLines) {
            items.add(OrderItem.builder().productId(id).quantity(1).unitPriceCents(1000).build());
        }
        o.setItems(items);
        return o;
    }

    /** Un bulto con una unidad de cada línea del pedido, del peso y valor que se indiquen. */
    private static ParcelSplitter.Bin parcel(Order order, boolean withBattery, int valueCents) {
        List<ParcelSplitter.Unit> units = new ArrayList<>();
        for (int i = 0; i < order.getItems().size(); i++) {
            units.add(new ParcelSplitter.Unit(i, 200, valueCents / order.getItems().size(), 0, 0, 0, withBattery));
        }
        return new ParcelSplitter.Bin(units, new ParcelSpec(200, 0, 0, 0, withBattery), valueCents);
    }

    // ------------------------------------------------------------------ el caso feliz

    @Test
    @DisplayName("un bulto de ropa por la línea de ropa se emite")
    void aGarmentShipsViaTheClothingLine() {
        Order p = placeOrder("YUNEXPRESS", "FZZXR", TSHIRT);

        assertThat(channel.verify(p, "YUNEXPRESS", parcel(p, false, 1000)).admissible()).isTrue();
    }

    // ------------------------------------------------------------------ lo que no se sabe, no sale

    @Test
    @DisplayName("un pedido antiguo sin canal no se emite: no se inventa uno")
    void anOldOrderWithoutChannelDoesNotShip() {
        // Lo que se rompía: sin canal, YunExpress usaba el product-code de configuración o «el más
        // barato de ahora», sin mirar qué llevaba el pedido. Un reloj con pila acababa por una línea sin
        // batería y el almacén lo rechazaba con el pedido cobrado.
        Order p = placeOrder("YUNEXPRESS", null, TSHIRT);

        Verification v = channel.verify(p, "YUNEXPRESS", parcel(p, false, 1000));

        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.SIN_CANAL);
    }

    @Test
    @DisplayName("un pedido sin transportista no se emite, ni cae en el transportista por defecto")
    void anOrderWithoutCarrierDoesNotShip() {
        Order p = placeOrder(null, "FZZXR", TSHIRT);

        Verification v = channel.verify(p, "YUNEXPRESS", parcel(p, false, 1000));

        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.SIN_TRANSPORTISTA);
    }

    @Test
    @DisplayName("quien emite tiene que ser quien cobró el porte")
    void theIssuerIsTheOneThatCharged() {
        Order p = placeOrder("FOURPX", "QC", MUG);

        assertThat(channel.verify(p, "YUNEXPRESS", parcel(p, false, 1000)).reason())
                .isEqualTo(InadmissibleChannelReason.TRANSPORTISTA_DISTINTO);
    }

    @Test
    @DisplayName("el mismo código en el otro transportista no vale: la regla es de (transportista, canal)")
    void theSameCodeInAnotherCarrierDoesNotInheritTheRule() {
        // `QC` es una línea de 4PX. Un pedido que dice YUNEXPRESS + QC no tiene regla: no se emite.
        Order p = placeOrder("YUNEXPRESS", "QC", MUG);

        Verification v = channel.verify(p, "YUNEXPRESS", parcel(p, false, 1000));

        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.MERCANCIA_NO_ADMITIDA);
    }

    @Test
    @DisplayName("un canal que ya no tiene regla activa no se emite")
    void aChannelWithoutRuleDoesNotShip() {
        Order p = placeOrder("YUNEXPRESS", "CANAL_RETIRADO", TSHIRT);

        assertThat(channel.verify(p, "YUNEXPRESS", parcel(p, false, 1000)).admissible()).isFalse();
    }

    @Test
    @DisplayName("una taza por la línea de ropa se rechaza en el bulto")
    void aNonClothingParcelDoesNotShipViaTheClothingLine() {
        Order p = placeOrder("YUNEXPRESS", "FZZXR", TSHIRT, MUG);

        // Un bulto con las dos cosas: manda el producto más restrictivo.
        Verification v = channel.verify(p, "YUNEXPRESS", parcel(p, false, 2000));

        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.MERCANCIA_NO_ADMITIDA);
    }

    @Test
    @DisplayName("se comprueba CADA bulto: uno admisible y otro no, y el segundo se rechaza")
    void everyParcelIsChecked() {
        Order p = placeOrder("YUNEXPRESS", "FZZXR", TSHIRT, MUG);
        ParcelSplitter.Bin forClothing = new ParcelSplitter.Bin(
                List.of(new ParcelSplitter.Unit(0, 200, 1000, 0, 0, 0, false)), new ParcelSpec(200, 0, 0, 0, false),
                1000);
        ParcelSplitter.Bin forMug = new ParcelSplitter.Bin(
                List.of(new ParcelSplitter.Unit(1, 200, 1000, 0, 0, 0, false)), new ParcelSpec(200, 0, 0, 0, false),
                1000);

        assertThat(channel.verify(p, "YUNEXPRESS", forClothing).admissible()).isTrue();
        assertThat(channel.verify(p, "YUNEXPRESS", forMug).admissible()).isFalse();
    }

    @Test
    @DisplayName("un bulto con batería no sale por una línea 普货")
    void aBatteryParcelDoesNotShipViaTheGeneralLine() {
        Order p = placeOrder("FOURPX", "QC", WATCH);

        Verification v = channel.verify(p, "FOURPX", parcel(p, true, 1000));

        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.MERCANCIA_NO_ADMITIDA);
    }

    @Test
    @DisplayName("un producto sin partida no sale por ningún canal, tampoco por los de mercancía general")
    void aProductWithoutHsCodeDoesNotShip() {
        Order p = placeOrder("FOURPX", "QC", WITHOUT_HS_CODE);

        assertThat(channel.verify(p, "FOURPX", parcel(p, false, 1000)).admissible()).isFalse();
    }

    @Test
    @DisplayName("un producto que ya no está en el catálogo no se da por bueno")
    void aDeletedProductDoesNotShip() {
        Order p = placeOrder("FOURPX", "QC", DELETED);

        assertThat(channel.verify(p, "FOURPX", parcel(p, false, 1000)).reason())
                .isEqualTo(InadmissibleChannelReason.PRODUCTO_NO_LOCALIZABLE);
    }

    @Test
    @DisplayName("un bulto cuyo valor declarado supera el tope del transportista en ese país no sale")
    void theValueCapIsRevalidated() {
        lenient()
                .when(conditions.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("FOURPX", "*",
                        "ES"))
                .thenReturn(Optional.of(CarrierDestinationTermsEntity.builder().carrier("FOURPX").channelCode("*")
                        .countryCode("ES").maxValue(new BigDecimal("50")).valueCurrency("USD").active(true).build()));
        Order p = placeOrder("FOURPX", "QC", MUG);

        assertThat(channel.verify(p, "FOURPX", parcel(p, false, 5_000)).admissible()).isTrue();
        Verification v = channel.verify(p, "FOURPX", parcel(p, false, 5_001));
        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.VALOR_FUERA_DEL_TOPE);
    }

    // ------------------------------------------------------------------ cómo se rechaza

    @Test
    @DisplayName("exige() lanza un fallo PERMANENTE con el motivo CANAL_NO_ADMISIBLE al principio")
    void requireThrowsAPermanentFailureWithItsReason() {
        Order p = placeOrder("YUNEXPRESS", "FZZXR", MUG);

        assertThatThrownBy(() -> channel.require(p, "YUNEXPRESS", parcel(p, false, 1000)))
                .isInstanceOfSatisfying(FulfillmentFailure.class, f -> {
                    assertThat(f.isPermanent()).as("reintentar no cambia lo que el contrato admite").isTrue();
                    assertThat(f.getMessage()).startsWith(FulfillmentFailure.INADMISSIBLE_CHANNEL).contains("NX-1");
                });
    }

    @Test
    @DisplayName("requireChannel() corta antes de repartir bultos cuando el pedido no anota transportista o canal")
    void requireChannelStopsBeforeSplitting() {
        assertThatThrownBy(() -> channel.requireChannel(placeOrder(null, "FZZXR", TSHIRT), "YUNEXPRESS"))
                .isInstanceOf(FulfillmentFailure.class).hasMessageStartingWith("CANAL_NO_ADMISIBLE");
        assertThatThrownBy(() -> channel.requireChannel(placeOrder("YUNEXPRESS", " ", TSHIRT), "YUNEXPRESS"))
                .isInstanceOf(FulfillmentFailure.class).hasMessageStartingWith("CANAL_NO_ADMISIBLE");
        channel.requireChannel(placeOrder("YUNEXPRESS", "FZZXR", TSHIRT), "YUNEXPRESS");
    }

    // ------------------------------------------------------------------ el pedido entero (panel)

    @Test
    @DisplayName("el pedido entero se comprueba sin repartir: admisible con ropa por la línea de ropa")
    void verifyAdmissibleOrder() {
        assertThat(channel.verifyOrder(placeOrder("YUNEXPRESS", "FZZXR", TSHIRT)).admissible()).isTrue();
    }

    @Test
    @DisplayName("el pedido entero con un reloj con pila por una línea 普货 no es admisible")
    void verifyOrderWithBattery() {
        assertThat(channel.verifyOrder(placeOrder("FOURPX", "QC", WATCH)).admissible()).isFalse();
        assertThat(channel.verifyOrder(placeOrder("YUNEXPRESS", "THZXR", WATCH)).admissible()).isTrue();
    }

    @Test
    @DisplayName("el pedido entero sin transportista ni canal no es admisible, y dice por qué")
    void verifyOrderWithoutChannel() {
        Verification v = channel.verifyOrder(placeOrder(null, null, TSHIRT));

        assertThat(v.admissible()).isFalse();
        assertThat(v.reason()).isEqualTo(InadmissibleChannelReason.SIN_TRANSPORTISTA);
        assertThat(v.detail()).isNotBlank();
    }

    @Test
    @DisplayName("el pedido entero con un producto borrado no es admisible")
    void verifyOrderWithDeletedProduct() {
        assertThat(channel.verifyOrder(placeOrder("FOURPX", "QC", DELETED)).reason())
                .isEqualTo(InadmissibleChannelReason.PRODUCTO_NO_LOCALIZABLE);
    }

    // ------------------------------------------------------------------ el tipo de línea

    @Test
    @DisplayName("el tipo de línea sale de la misma regla del canal")
    void lineType() {
        assertThat(channel.lineType(placeOrder("YUNEXPRESS", "FZZXR", TSHIRT))).isEqualTo(LineType.ROPA);
        assertThat(channel.lineType(placeOrder("YUNEXPRESS", "THPHR", TSHIRT))).isEqualTo(LineType.GENERAL);
        assertThat(channel.lineType(placeOrder("YUNEXPRESS", "THZXR", TSHIRT))).isEqualTo(LineType.CON_BATERIA);
        assertThat(channel.lineType(placeOrder("YUNEXPRESS", "NUEVO", TSHIRT))).isEqualTo(LineType.DESCONOCIDA);
        assertThat(channel.lineType(placeOrder(null, null, TSHIRT))).isEqualTo(LineType.DESCONOCIDA);
    }

    // ------------------------------------------------------------------ pedido dividido por clase (19-dic-2026)

    /** El pedido del caso real: una camiseta (general) y un reloj con pila, con su plan dividido guardado. */
    private static Order splitOrder() {
        Order p = placeOrder("YUNEXPRESS", "THPHR", TSHIRT, WATCH);
        p.setShippingGroups(new ArrayList<>(List.of(new com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup(
                com.nx036.dropshipping.shipping.domain.enums.ParcelClass.GENERAL, "YUNEXPRESS", "THPHR", "g", 600),
                new com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup(
                        com.nx036.dropshipping.shipping.domain.enums.ParcelClass.BATERIA, "YUNEXPRESS", "THZXR", "b",
                        990))));
        return p;
    }

    @Test
    @DisplayName("el bulto con pila sale por la línea de batería aunque el pedido anote la general")
    void theParcelWithBatteryIsCheckedAgainstItsChannel() {
        Order p = splitOrder();
        ParcelSplitter.Bin withBattery = new ParcelSplitter.Bin(
                List.of(new ParcelSplitter.Unit(1, 60, 1500, 0, 0, 0, true)), new ParcelSpec(60, 0, 0, 0, true), 1500);

        // Por el canal del pedido (THPHR, 普货) un reloj con pila no es admisible: es el fallo que se evita.
        assertThat(channel.verify(p, "YUNEXPRESS", withBattery).admissible()).isFalse();
        // Contra el canal de SU clase sí.
        assertThat(channel.verify(p, "YUNEXPRESS", withBattery, "THZXR").admissible()).isTrue();
    }

    @Test
    @DisplayName("la comprobación del pedido entero mira cada clase contra la línea de su grupo")
    void verifySplitOrderChecksEachClassAgainstItsLine() {
        assertThat(channel.verifyOrder(splitOrder()).admissible()).isTrue();
        // Sin plan, el mismo carrito por la línea general no admite el reloj con pila.
        Order withoutPlan = splitOrder();
        withoutPlan.setShippingGroups(new ArrayList<>());
        assertThat(channel.verifyOrder(withoutPlan).admissible()).isFalse();
    }

    @Test
    @DisplayName("el plan sale de los dos grupos del pedido y es nulo si el pedido viaja junto")
    void thePlanComesFromTheOrderGroups() {
        assertThat(ShippingPlan.de(splitOrder().getShippingGroups()))
                .isEqualTo(new ShippingPlan("YUNEXPRESS", "THPHR", "THZXR"));
        assertThat(ShippingPlan.de(new ArrayList<com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup>()))
                .isNull();
        assertThat(ShippingPlan.de((List<com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup>) null))
                .isNull();
        assertThat(ShippingPlan.de((com.nx036.dropshipping.shipping.domain.model.ShippingOption) null)).isNull();
        assertThat(ShippingPlan.de(
                new com.nx036.dropshipping.shipping.domain.model.ShippingOption("THZXR", "x", 1, 1, 2, "YUNEXPRESS")))
                .isNull();
    }
}
