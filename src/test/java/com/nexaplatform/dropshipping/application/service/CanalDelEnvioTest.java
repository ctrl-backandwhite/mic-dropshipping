package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.CanalDelEnvio.Verificacion;
import com.nexaplatform.dropshipping.domain.enums.MotivoCanalNoAdmisible;
import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentFailure;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
class CanalDelEnvioTest {

    private final ProductRepository productos = mock(ProductRepository.class);
    private final CarrierDestinationTermsRepository condiciones = mock(CarrierDestinationTermsRepository.class);
    private CanalDelEnvio canal;

    private static final UUID CAMISETA = UUID.randomUUID();
    private static final UUID TAZA = UUID.randomUUID();
    private static final UUID RELOJ = UUID.randomUUID();
    private static final UUID SIN_PARTIDA = UUID.randomUUID();
    private static final UUID BORRADO = UUID.randomUUID();

    @BeforeEach
    void contratoReal() {
        // El contrato REAL de las doce líneas, más los topes de valor que se prueban aquí.
        CarrierContractService contrato = ContratoDePrueba.conLasLineasContratadasYCondiciones(condiciones);
        CarrierEligibilityService elegibilidad = new CarrierEligibilityService(contrato);
        canal = new CanalDelEnvio(elegibilidad, contrato, productos);
        producto(CAMISETA, "610910", "NONE");
        producto(TAZA, "691200", "NONE");
        producto(RELOJ, "910211", "BUILT_IN");
        producto(SIN_PARTIDA, null, "NONE");
        lenient().when(productos.findById(BORRADO)).thenReturn(Optional.empty());
    }

    private void producto(UUID id, String partida, String bateria) {
        ProductEntity p = new ProductEntity();
        p.setId(id);
        p.setHsCode(partida);
        p.setBatteryType(bateria);
        lenient().when(productos.findById(id)).thenReturn(Optional.of(p));
    }

    private static Order pedido(String transportista, String codigo, UUID... productosDeLasLineas) {
        Order o = new Order();
        o.setOrderNumber("NX-1");
        o.setShippingCarrier(transportista);
        o.setShippingChannelCode(codigo);
        o.setShippingCountry("ES");
        List<OrderItem> items = new ArrayList<>();
        for (UUID id : productosDeLasLineas) {
            items.add(OrderItem.builder().productId(id).quantity(1).unitPriceCents(1000).build());
        }
        o.setItems(items);
        return o;
    }

    /** Un bulto con una unidad de cada línea del pedido, del peso y valor que se indiquen. */
    private static ParcelSplitter.Bin bulto(Order pedido, boolean conBateria, int valorCents) {
        List<ParcelSplitter.Unit> unidades = new ArrayList<>();
        for (int i = 0; i < pedido.getItems().size(); i++) {
            unidades.add(new ParcelSplitter.Unit(i, 200, valorCents / pedido.getItems().size(), 0, 0, 0, conBateria));
        }
        return new ParcelSplitter.Bin(unidades, new ParcelSpec(200, 0, 0, 0, conBateria), valorCents);
    }

    // ------------------------------------------------------------------ el caso feliz

    @Test
    @DisplayName("un bulto de ropa por la línea de ropa se emite")
    void unaPrendaPorLaLineaDeRopaSale() {
        Order p = pedido("YUNEXPRESS", "FZZXR", CAMISETA);

        assertThat(canal.verifica(p, "YUNEXPRESS", bulto(p, false, 1000)).admisible()).isTrue();
    }

    // ------------------------------------------------------------------ lo que no se sabe, no sale

    @Test
    @DisplayName("un pedido antiguo sin canal no se emite: no se inventa uno")
    void unPedidoAntiguoSinCanalNoSale() {
        // Lo que se rompía: sin canal, YunExpress usaba el product-code de configuración o «el más
        // barato de ahora», sin mirar qué llevaba el pedido. Un reloj con pila acababa por una línea sin
        // batería y el almacén lo rechazaba con el pedido cobrado.
        Order p = pedido("YUNEXPRESS", null, CAMISETA);

        Verificacion v = canal.verifica(p, "YUNEXPRESS", bulto(p, false, 1000));

        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.SIN_CANAL);
    }

    @Test
    @DisplayName("un pedido sin transportista no se emite, ni cae en el transportista por defecto")
    void unPedidoSinTransportistaNoSale() {
        Order p = pedido(null, "FZZXR", CAMISETA);

        Verificacion v = canal.verifica(p, "YUNEXPRESS", bulto(p, false, 1000));

        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.SIN_TRANSPORTISTA);
    }

    @Test
    @DisplayName("quien emite tiene que ser quien cobró el porte")
    void elQueEmiteEsElQueCobro() {
        Order p = pedido("FOURPX", "QC", TAZA);

        assertThat(canal.verifica(p, "YUNEXPRESS", bulto(p, false, 1000)).motivo())
                .isEqualTo(MotivoCanalNoAdmisible.TRANSPORTISTA_DISTINTO);
    }

    @Test
    @DisplayName("el mismo código en el otro transportista no vale: la regla es de (transportista, canal)")
    void elMismoCodigoEnOtroTransportistaNoHeredaLaRegla() {
        // `QC` es una línea de 4PX. Un pedido que dice YUNEXPRESS + QC no tiene regla: no se emite.
        Order p = pedido("YUNEXPRESS", "QC", TAZA);

        Verificacion v = canal.verifica(p, "YUNEXPRESS", bulto(p, false, 1000));

        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.MERCANCIA_NO_ADMITIDA);
    }

    @Test
    @DisplayName("un canal que ya no tiene regla activa no se emite")
    void unCanalSinReglaNoSale() {
        Order p = pedido("YUNEXPRESS", "CANAL_RETIRADO", CAMISETA);

        assertThat(canal.verifica(p, "YUNEXPRESS", bulto(p, false, 1000)).admisible()).isFalse();
    }

    @Test
    @DisplayName("una taza por la línea de ropa se rechaza en el bulto")
    void unBultoQueNoEsRopaNoSalePorLaLineaDeRopa() {
        Order p = pedido("YUNEXPRESS", "FZZXR", CAMISETA, TAZA);

        // Un bulto con las dos cosas: manda el producto más restrictivo.
        Verificacion v = canal.verifica(p, "YUNEXPRESS", bulto(p, false, 2000));

        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.MERCANCIA_NO_ADMITIDA);
    }

    @Test
    @DisplayName("se comprueba CADA bulto: uno admisible y otro no, y el segundo se rechaza")
    void cadaBultoSeComprueba() {
        Order p = pedido("YUNEXPRESS", "FZZXR", CAMISETA, TAZA);
        ParcelSplitter.Bin deRopa = new ParcelSplitter.Bin(
                List.of(new ParcelSplitter.Unit(0, 200, 1000, 0, 0, 0, false)), new ParcelSpec(200, 0, 0, 0, false),
                1000);
        ParcelSplitter.Bin deTaza = new ParcelSplitter.Bin(
                List.of(new ParcelSplitter.Unit(1, 200, 1000, 0, 0, 0, false)), new ParcelSpec(200, 0, 0, 0, false),
                1000);

        assertThat(canal.verifica(p, "YUNEXPRESS", deRopa).admisible()).isTrue();
        assertThat(canal.verifica(p, "YUNEXPRESS", deTaza).admisible()).isFalse();
    }

    @Test
    @DisplayName("un bulto con batería no sale por una línea 普货")
    void unBultoConBateriaNoSalePorLaLineaGeneral() {
        Order p = pedido("FOURPX", "QC", RELOJ);

        Verificacion v = canal.verifica(p, "FOURPX", bulto(p, true, 1000));

        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.MERCANCIA_NO_ADMITIDA);
    }

    @Test
    @DisplayName("un producto sin partida no sale por ningún canal, tampoco por los de mercancía general")
    void unProductoSinPartidaNoSale() {
        Order p = pedido("FOURPX", "QC", SIN_PARTIDA);

        assertThat(canal.verifica(p, "FOURPX", bulto(p, false, 1000)).admisible()).isFalse();
    }

    @Test
    @DisplayName("un producto que ya no está en el catálogo no se da por bueno")
    void unProductoBorradoNoSale() {
        Order p = pedido("FOURPX", "QC", BORRADO);

        assertThat(canal.verifica(p, "FOURPX", bulto(p, false, 1000)).motivo())
                .isEqualTo(MotivoCanalNoAdmisible.PRODUCTO_NO_LOCALIZABLE);
    }

    @Test
    @DisplayName("un bulto cuyo valor declarado supera el tope del transportista en ese país no sale")
    void elTopeDeValorSeRevalida() {
        lenient()
                .when(condiciones.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("FOURPX", "*",
                        "ES"))
                .thenReturn(Optional.of(CarrierDestinationTermsEntity.builder().carrier("FOURPX").channelCode("*")
                        .countryCode("ES").valorMaximo(new BigDecimal("50")).divisaValor("USD").active(true).build()));
        Order p = pedido("FOURPX", "QC", TAZA);

        assertThat(canal.verifica(p, "FOURPX", bulto(p, false, 5_000)).admisible()).isTrue();
        Verificacion v = canal.verifica(p, "FOURPX", bulto(p, false, 5_001));
        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.VALOR_FUERA_DEL_TOPE);
    }

    // ------------------------------------------------------------------ cómo se rechaza

    @Test
    @DisplayName("exige() lanza un fallo PERMANENTE con el motivo CANAL_NO_ADMISIBLE al principio")
    void exigeLanzaUnFalloPermanenteConSuMotivo() {
        Order p = pedido("YUNEXPRESS", "FZZXR", TAZA);

        assertThatThrownBy(() -> canal.exige(p, "YUNEXPRESS", bulto(p, false, 1000)))
                .isInstanceOfSatisfying(FulfillmentFailure.class, f -> {
                    assertThat(f.isPermanent()).as("reintentar no cambia lo que el contrato admite").isTrue();
                    assertThat(f.getMessage()).startsWith(FulfillmentFailure.CANAL_NO_ADMISIBLE).contains("NX-1");
                });
    }

    @Test
    @DisplayName("exigeCanal() corta antes de repartir bultos cuando el pedido no anota transportista o canal")
    void exigeCanalCortaAntesDeRepartir() {
        assertThatThrownBy(() -> canal.exigeCanal(pedido(null, "FZZXR", CAMISETA), "YUNEXPRESS"))
                .isInstanceOf(FulfillmentFailure.class).hasMessageStartingWith("CANAL_NO_ADMISIBLE");
        assertThatThrownBy(() -> canal.exigeCanal(pedido("YUNEXPRESS", " ", CAMISETA), "YUNEXPRESS"))
                .isInstanceOf(FulfillmentFailure.class).hasMessageStartingWith("CANAL_NO_ADMISIBLE");
        canal.exigeCanal(pedido("YUNEXPRESS", "FZZXR", CAMISETA), "YUNEXPRESS");
    }

    // ------------------------------------------------------------------ el pedido entero (panel)

    @Test
    @DisplayName("el pedido entero se comprueba sin repartir: admisible con ropa por la línea de ropa")
    void verificaPedidoAdmisible() {
        assertThat(canal.verificaPedido(pedido("YUNEXPRESS", "FZZXR", CAMISETA)).admisible()).isTrue();
    }

    @Test
    @DisplayName("el pedido entero con un reloj con pila por una línea 普货 no es admisible")
    void verificaPedidoConBateria() {
        assertThat(canal.verificaPedido(pedido("FOURPX", "QC", RELOJ)).admisible()).isFalse();
        assertThat(canal.verificaPedido(pedido("YUNEXPRESS", "THZXR", RELOJ)).admisible()).isTrue();
    }

    @Test
    @DisplayName("el pedido entero sin transportista ni canal no es admisible, y dice por qué")
    void verificaPedidoSinCanal() {
        Verificacion v = canal.verificaPedido(pedido(null, null, CAMISETA));

        assertThat(v.admisible()).isFalse();
        assertThat(v.motivo()).isEqualTo(MotivoCanalNoAdmisible.SIN_TRANSPORTISTA);
        assertThat(v.detalle()).isNotBlank();
    }

    @Test
    @DisplayName("el pedido entero con un producto borrado no es admisible")
    void verificaPedidoConProductoBorrado() {
        assertThat(canal.verificaPedido(pedido("FOURPX", "QC", BORRADO)).motivo())
                .isEqualTo(MotivoCanalNoAdmisible.PRODUCTO_NO_LOCALIZABLE);
    }

    // ------------------------------------------------------------------ el tipo de línea

    @Test
    @DisplayName("el tipo de línea sale de la misma regla del canal")
    void tipoDeLinea() {
        assertThat(canal.tipoDeLinea(pedido("YUNEXPRESS", "FZZXR", CAMISETA))).isEqualTo(TipoDeLinea.ROPA);
        assertThat(canal.tipoDeLinea(pedido("YUNEXPRESS", "THPHR", CAMISETA))).isEqualTo(TipoDeLinea.GENERAL);
        assertThat(canal.tipoDeLinea(pedido("YUNEXPRESS", "THZXR", CAMISETA))).isEqualTo(TipoDeLinea.CON_BATERIA);
        assertThat(canal.tipoDeLinea(pedido("YUNEXPRESS", "NUEVO", CAMISETA))).isEqualTo(TipoDeLinea.DESCONOCIDA);
        assertThat(canal.tipoDeLinea(pedido(null, null, CAMISETA))).isEqualTo(TipoDeLinea.DESCONOCIDA);
    }

    // ------------------------------------------------------------------ pedido dividido por clase (19-dic-2026)

    /** El pedido del caso real: una camiseta (general) y un reloj con pila, con su plan dividido guardado. */
    private static Order pedidoDividido() {
        Order p = pedido("YUNEXPRESS", "THPHR", CAMISETA, RELOJ);
        p.setShippingGroups(new ArrayList<>(List.of(new com.nexaplatform.dropshipping.domain.model.OrderShippingGroup(
                com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto.GENERAL, "YUNEXPRESS", "THPHR", "g", 600),
                new com.nexaplatform.dropshipping.domain.model.OrderShippingGroup(
                        com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto.BATERIA, "YUNEXPRESS", "THZXR", "b",
                        990))));
        return p;
    }

    @Test
    @DisplayName("el bulto con pila sale por la línea de batería aunque el pedido anote la general")
    void elBultoConPilaSeVerificaContraSuCanal() {
        Order p = pedidoDividido();
        ParcelSplitter.Bin conPila = new ParcelSplitter.Bin(
                List.of(new ParcelSplitter.Unit(1, 60, 1500, 0, 0, 0, true)), new ParcelSpec(60, 0, 0, 0, true), 1500);

        // Por el canal del pedido (THPHR, 普货) un reloj con pila no es admisible: es el fallo que se evita.
        assertThat(canal.verifica(p, "YUNEXPRESS", conPila).admisible()).isFalse();
        // Contra el canal de SU clase sí.
        assertThat(canal.verifica(p, "YUNEXPRESS", conPila, "THZXR").admisible()).isTrue();
    }

    @Test
    @DisplayName("la comprobación del pedido entero mira cada clase contra la línea de su grupo")
    void verificaPedidoDivididoMiraCadaClaseContraSuLinea() {
        assertThat(canal.verificaPedido(pedidoDividido()).admisible()).isTrue();
        // Sin plan, el mismo carrito por la línea general no admite el reloj con pila.
        Order sinPlan = pedidoDividido();
        sinPlan.setShippingGroups(new ArrayList<>());
        assertThat(canal.verificaPedido(sinPlan).admisible()).isFalse();
    }

    @Test
    @DisplayName("el plan sale de los dos grupos del pedido y es nulo si el pedido viaja junto")
    void elPlanSaleDeLosGruposDelPedido() {
        assertThat(PlanDeEnvio.de(pedidoDividido().getShippingGroups()))
                .isEqualTo(new PlanDeEnvio("YUNEXPRESS", "THPHR", "THZXR"));
        assertThat(PlanDeEnvio.de(new ArrayList<com.nexaplatform.dropshipping.domain.model.OrderShippingGroup>()))
                .isNull();
        assertThat(PlanDeEnvio.de((List<com.nexaplatform.dropshipping.domain.model.OrderShippingGroup>) null)).isNull();
        assertThat(PlanDeEnvio.de((com.nexaplatform.dropshipping.domain.model.ShippingOption) null)).isNull();
        assertThat(PlanDeEnvio
                .de(new com.nexaplatform.dropshipping.domain.model.ShippingOption("THZXR", "x", 1, 1, 2, "YUNEXPRESS")))
                .isNull();
    }
}
