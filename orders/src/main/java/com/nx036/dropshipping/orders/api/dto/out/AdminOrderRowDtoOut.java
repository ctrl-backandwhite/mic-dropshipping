package com.nx036.dropshipping.orders.api.dto.out;

import com.nx036.dropshipping.shipping.domain.enums.InadmissibleChannelReason;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Admin list/detail row for an order. Field names mirror the keys the controller
 * previously put into its ad-hoc {@code Map<String,Object>} so the JSON contract
 * is preserved for the admin frontend.
 */
@Value
@Builder(toBuilder = true)
public class AdminOrderRowDtoOut {

    UUID id;
    String orderNumber;
    String status;
    UUID partnerAppId;
    /** Origen: PLATFORM (tienda propia) o INTEGRATION (tienda conectada). */
    String source;
    int subtotalCents;
    int shippingCents;
    int totalCents;
    String currency;
    /**
     * Total del pedido ya FORMATEADO por el backend en la divisa activa del admin.
     *
     * <p>El listado convertía {@code totalCents} en el navegador y mostraba un céntimo menos de lo
     * cobrado (9,53 € frente a 9,54 €): el cobro se calcula sumando las líneas convertidas y reconvertir
     * el total entero no da lo mismo. Un descuadre así entre lo que ve el admin y lo que pagó el cliente
     * hace impresentable cualquier cuadre de caja.
     */
    String totalFormatted;
    int itemCount;
    Instant placedAt;
    Instant forwardedAt;
    Instant shippedAt;
    Instant deliveredAt;
    Instant cancelledAt;
    String customerEmail;
    String shopName;
    String shopHandle;
    String supplierName;
    /** Transportista y canal por los que se cobró el envío; vacíos en un pedido sin canal. */
    String shippingCarrier;
    String shippingChannelCode;
    /**
     * Si el pedido saldría hoy por su canal. Solo se calcula en el listado paginado; en las demás
     * respuestas que devuelven una fila (transiciones de estado) viene a {@code null}.
     */
    Boolean canalAdmisible;
    /** Por qué no es admisible; nulo si lo es o no se calculó. */
    InadmissibleChannelReason canalMotivo;
    /**
     * Los envíos en los que sale el pedido, si son varios: el panel pinta una fila por cada uno. Vacío o nulo si sale en
     * uno, si no se ha pagado o si no se puede calcular. Solo en el listado paginado.
     */
    List<AdminOrderShipmentDtoOut> shipments;
}
