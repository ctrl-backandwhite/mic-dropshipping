package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto;
import com.nexaplatform.dropshipping.domain.enums.MotivoCanalNoAdmisible;
import com.nexaplatform.dropshipping.domain.enums.OrderStatus;
import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.OrderShipmentItemEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Lo que el panel necesita saber del canal de un pedido, calculado con la MISMA función que cotiza y emite
 * ({@link CanalDelEnvio}): quién lo lleva, por qué línea, qué bultos salieron por qué canal y si hoy
 * podría salir.
 *
 * <p>Antes la ficha enseñaba el nombre O el código del canal, nunca los dos, no enseñaba el canal real de
 * cada bulto, y la fila desaparecía justo cuando faltaba el canal: el único caso que había que ver. Y no
 * había forma de listar los pedidos que no iban a poder salir.
 */
@Service
@RequiredArgsConstructor
public class AdminOrderCanalService {

    /**
     * El canal de un pedido tal como se le enseña al panel.
     *
     * @param tipoDeLinea clase de línea del canal; {@code DESCONOCIDA} si el pedido no lo anota o el
     *                    contrato no lo conoce
     * @param admisible   si el pedido saldría hoy por su canal
     * @param motivo      por qué no, o nulo si es admisible
     * @param detalle     el motivo escrito para una persona
     */
    public record CanalDelPedido(TipoDeLinea tipoDeLinea, boolean admisible, MotivoCanalNoAdmisible motivo,
            String detalle) {
    }

    /**
     * Un bulto emitido, con el canal por el que REALMENTE salió.
     *
     * @param coincideConElCanal el canal del bulto es el del pedido; falso es lo que hay que ver
     */
    public record BultoDelPedido(int sequenceNo, String carrier, String productCode, String trackingNumber,
            String waybillNumber, String status, int weightGrams, int declaredValueCents, boolean coincideConElCanal) {
    }

    private final CanalDelEnvio canal;
    private final OrderShipmentRepository bultos;
    private final com.nexaplatform.dropshipping.infrastructure.persistence.repository.OrderShipmentItemRepository contenidos;

    /** El canal del pedido y si hoy podría salir por él. */
    public CanalDelPedido de(Order pedido) {
        CanalDelEnvio.Verificacion verificacion = canal.verificaPedido(pedido);
        return new CanalDelPedido(canal.tipoDeLinea(pedido), verificacion.admisible(), verificacion.motivo(),
                verificacion.detalle());
    }

    /** Los bultos emitidos del pedido, en orden, cada uno con su canal real. */
    @Transactional(readOnly = true)
    public List<BultoDelPedido> bultosDe(Order pedido) {
        return bultos.findByOrderIdOrderBySequenceNoAsc(pedido.getId()).stream()
                .map(b -> new BultoDelPedido(b.getSequenceNo(), b.getCarrier(), b.getProductCode(),
                        b.getTrackingNumber(), b.getWaybillNumber(), b.getStatus(), b.getWeightGrams(),
                        b.getDeclaredValueCents(), mismoCanal(pedido, b, claseDe(pedido, b))))
                .toList();
    }

    /**
     * ¿Es un pedido que hay que rescatar? Vivo, sin guía emitida, y con un canal que no podría salir.
     *
     * <p>Lo cancelado, lo reembolsado y lo que ya tiene guía es historia: avisar de un pedido entregado
     * por un canal que hoy no admitiría su mercancía llenaría el filtro de ruido y taparía lo que sí se
     * puede arreglar.
     */
    public boolean tieneProblemaDeCanal(Order pedido) {
        if (pedido.getStatus() == OrderStatus.CANCELLED || pedido.getStatus() == OrderStatus.REFUNDED
                || (pedido.getTrackingNumber() != null && !pedido.getTrackingNumber().isBlank())) {
            return false;
        }
        return !canal.verificaPedido(pedido).admisible();
    }

    /** La clase del bulto según lo que lleva; nula si el pedido no es dividido o no se puede saber. */
    private ClaseDeBulto claseDe(Order pedido, OrderShipmentEntity bulto) {
        if (pedido.getShippingGroups() == null || pedido.getShippingGroups().isEmpty() || bulto.getId() == null) {
            return null;
        }
        List<UUID> lineas = contenidos.findByShipmentId(bulto.getId()).stream()
                .map(OrderShipmentItemEntity::getOrderItemId).toList();
        return lineas.isEmpty() ? null : canal.claseDeLineas(pedido, lineas);
    }

    /**
     * ¿Salió el bulto por el canal cobrado? En un pedido dividido por clase, por el del grupo de SU clase: que el bulto de
     * bolsos salga por la línea de batería es una discrepancia aunque esa línea sea un canal del pedido. Si la clase no
     * se puede saber, vale el canal de cualquiera de los grupos.
     */
    private static boolean mismoCanal(Order pedido, OrderShipmentEntity bulto, ClaseDeBulto clase) {
        if (bulto.getProductCode() == null) {
            return false;
        }
        String emitido = bulto.getProductCode().trim();
        if (pedido.getShippingGroups() != null && !pedido.getShippingGroups().isEmpty()) {
            return pedido.getShippingGroups().stream().filter(g -> clase == null || g.clase() == clase)
                    .anyMatch(g -> g.channelCode() != null && g.channelCode().trim().equalsIgnoreCase(emitido));
        }
        return pedido.getShippingChannelCode() != null
                && pedido.getShippingChannelCode().trim().equalsIgnoreCase(emitido);
    }
}
