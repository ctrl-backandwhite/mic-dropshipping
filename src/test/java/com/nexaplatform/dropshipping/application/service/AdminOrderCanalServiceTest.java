package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.AdminOrderCanalService.CanalDelPedido;
import com.nexaplatform.dropshipping.domain.enums.MotivoCanalNoAdmisible;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Lo que el panel necesita saber del canal de un pedido: quién lo lleva, por qué línea, qué bultos salieron
 * por qué canal, y si hoy podría salir.
 *
 * <p>Antes la ficha enseñaba el nombre O el código del canal, nunca los dos, no enseñaba el canal real de
 * cada bulto y la fila desaparecía justo cuando faltaba el canal: el único caso que había que ver.
 */
class AdminOrderCanalServiceTest {

    private final CanalDelEnvio canal = mock(CanalDelEnvio.class);
    private final OrderShipmentRepository bultos = mock(OrderShipmentRepository.class);
    private final com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentItemRepository contenidos = mock(
            com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentItemRepository.class);
    private final AdminOrderCanalService servicio = new AdminOrderCanalService(canal, bultos, contenidos);

    private static Order pedido(String transportista, String codigo, OrderStatus estado, String tracking) {
        Order o = new Order();
        o.setId(UUID.randomUUID());
        o.setShippingCarrier(transportista);
        o.setShippingChannelCode(codigo);
        o.setStatus(estado);
        o.setTrackingNumber(tracking);
        return o;
    }

    @BeforeEach
    void pedidosAdmisiblesPorDefecto() {
        when(canal.verificaPedido(any())).thenReturn(new CanalDelEnvio.Verificacion(true, null, null));
        when(canal.tipoDeLinea(any())).thenReturn(TipoDeLinea.ROPA);
    }

    @Test
    @DisplayName("un pedido admisible lo dice, con el tipo de línea de su canal")
    void unPedidoAdmisible() {
        CanalDelPedido vista = servicio.de(pedido("YUNEXPRESS", "FZZXR", OrderStatus.PAID, null));

        assertThat(vista.admisible()).isTrue();
        assertThat(vista.motivo()).isNull();
        assertThat(vista.tipoDeLinea()).isEqualTo(TipoDeLinea.ROPA);
    }

    @Test
    @DisplayName("un pedido sin canal NO es admisible y dice por qué: la fila se pinta, no desaparece")
    void unPedidoSinCanal() {
        when(canal.verificaPedido(any()))
                .thenReturn(new CanalDelEnvio.Verificacion(false, MotivoCanalNoAdmisible.SIN_CANAL, "no anota canal"));
        when(canal.tipoDeLinea(any())).thenReturn(TipoDeLinea.DESCONOCIDA);

        CanalDelPedido vista = servicio.de(pedido("YUNEXPRESS", null, OrderStatus.PAID, null));

        assertThat(vista.admisible()).isFalse();
        assertThat(vista.motivo()).isEqualTo(MotivoCanalNoAdmisible.SIN_CANAL);
        assertThat(vista.detalle()).isEqualTo("no anota canal");
        assertThat(vista.tipoDeLinea()).isEqualTo(TipoDeLinea.DESCONOCIDA);
    }

    @Test
    @DisplayName("cada bulto enseña el canal con el que realmente se emitió, y si coincide con el del pedido")
    void losBultosEnsenanSuCanal() {
        OrderShipmentEntity primero = OrderShipmentEntity.builder().sequenceNo(1).carrier("Standard Shipping")
                .productCode("FZZXR").trackingNumber("T1").build();
        OrderShipmentEntity segundo = OrderShipmentEntity.builder().sequenceNo(2).carrier("Standard Shipping")
                .productCode("THPHR").trackingNumber("T2").build();
        Order o = pedido("YUNEXPRESS", "fzzxr", OrderStatus.SHIPPED, "T1");
        when(bultos.findByOrderIdOrderBySequenceNoAsc(o.getId())).thenReturn(List.of(primero, segundo));

        var vistas = servicio.bultosDe(o);

        assertThat(vistas).extracting(AdminOrderCanalService.BultoDelPedido::productCode).containsExactly("FZZXR",
                "THPHR");
        assertThat(vistas).extracting(AdminOrderCanalService.BultoDelPedido::coincideConElCanal)
                .as("el segundo salió por otro canal que el cobrado: hay que verlo").containsExactly(true, false);
    }

    @Test
    @DisplayName("un pedido sin bultos emitidos devuelve una lista vacía, no nulo")
    void sinBultos() {
        Order o = pedido("YUNEXPRESS", "FZZXR", OrderStatus.PAID, null);
        when(bultos.findByOrderIdOrderBySequenceNoAsc(o.getId())).thenReturn(List.of());

        assertThat(servicio.bultosDe(o)).isEmpty();
    }

    // ------------------------------------------------------------------ el filtro «canal con problema»

    @Test
    @DisplayName("un pedido vivo y sin guía con el canal no admisible cuenta como problema")
    void unPedidoVivoSinGuiaConProblema() {
        when(canal.verificaPedido(any()))
                .thenReturn(new CanalDelEnvio.Verificacion(false, MotivoCanalNoAdmisible.SIN_CANAL, "x"));

        assertThat(servicio.tieneProblemaDeCanal(pedido("YUNEXPRESS", null, OrderStatus.PAID, null))).isTrue();
        assertThat(servicio.tieneProblemaDeCanal(pedido(null, null, OrderStatus.FORWARDED, null))).isTrue();
    }

    @Test
    @DisplayName("un pedido admisible no es problema")
    void unPedidoAdmisibleNoEsProblema() {
        assertThat(servicio.tieneProblemaDeCanal(pedido("YUNEXPRESS", "FZZXR", OrderStatus.PAID, null))).isFalse();
    }

    @Test
    @DisplayName("lo cancelado, reembolsado o ya con guía emitida es historia, no un pedido por rescatar")
    void loQueYaNoSeVaAEmitirNoCuenta() {
        when(canal.verificaPedido(any()))
                .thenReturn(new CanalDelEnvio.Verificacion(false, MotivoCanalNoAdmisible.SIN_CANAL, "x"));

        assertThat(servicio.tieneProblemaDeCanal(pedido(null, null, OrderStatus.CANCELLED, null))).isFalse();
        assertThat(servicio.tieneProblemaDeCanal(pedido(null, null, OrderStatus.REFUNDED, null))).isFalse();
        assertThat(servicio.tieneProblemaDeCanal(pedido(null, null, OrderStatus.SHIPPED, "T1"))).isFalse();
        assertThat(servicio.tieneProblemaDeCanal(pedido(null, null, OrderStatus.DELIVERED, "T1"))).isFalse();
    }

    // ------------------------------------------------------------------ pedido dividido: el canal de la CLASE del bulto

    @Test
    @DisplayName("en un pedido dividido cada bulto se compara con el canal del grupo de SU clase, no con cualquiera")
    void cadaBultoSeComparaConElGrupoDeSuClase() {
        Order o = pedido("YUNEXPRESS", "THPHR", OrderStatus.SHIPPED, "T1");
        o.setShippingGroups(new java.util.ArrayList<>(List.of(
                new com.nexaplatform.dropshipping.domain.model.OrderShippingGroup(
                        com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto.GENERAL, "YUNEXPRESS", "THPHR", "g",
                        600),
                new com.nexaplatform.dropshipping.domain.model.OrderShippingGroup(
                        com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto.BATERIA, "YUNEXPRESS", "THZXR", "b",
                        990))));
        UUID idGeneral = UUID.randomUUID();
        UUID idBateria = UUID.randomUUID();
        OrderShipmentEntity deBolsos = OrderShipmentEntity.builder().id(idGeneral).sequenceNo(1).productCode("THZXR")
                .build();
        OrderShipmentEntity deRelojes = OrderShipmentEntity.builder().id(idBateria).sequenceNo(2).productCode("THZXR")
                .build();
        when(bultos.findByOrderIdOrderBySequenceNoAsc(o.getId())).thenReturn(List.of(deBolsos, deRelojes));
        UUID lineaBolso = UUID.randomUUID();
        UUID lineaReloj = UUID.randomUUID();
        when(contenidos.findByShipmentId(idGeneral)).thenReturn(
                List.of(com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentItemEntity
                        .builder().orderItemId(lineaBolso).quantity(2).build()));
        when(contenidos.findByShipmentId(idBateria)).thenReturn(
                List.of(com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentItemEntity
                        .builder().orderItemId(lineaReloj).quantity(2).build()));
        when(canal.claseDeLineas(any(), org.mockito.ArgumentMatchers.argThat(c -> c != null && c.contains(lineaBolso))))
                .thenReturn(com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto.GENERAL);
        when(canal.claseDeLineas(any(), org.mockito.ArgumentMatchers.argThat(c -> c != null && c.contains(lineaReloj))))
                .thenReturn(com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto.BATERIA);

        var vistas = servicio.bultosDe(o);

        // El bulto de bolsos salió por THZXR (línea de batería): NO es la de su clase, aunque THZXR sea un canal del pedido.
        assertThat(vistas).extracting(AdminOrderCanalService.BultoDelPedido::coincideConElCanal).containsExactly(false,
                true);
    }
}
