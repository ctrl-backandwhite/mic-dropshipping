package com.nx036.dropshipping.orders.domain.model;

import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pure domain model for a customer order (aggregate root). Use cases operate on
 * this model; mappers translate to/from the JPA entity (infra) and the transport
 * DTOs (api). The {@code items} list is the nested sub-entity model; the address
 * relations are resolved by the repository adapter from the flattened ids.
 */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Order {

    private UUID id;
    private String orderNumber;
    private UUID partnerAppId;
    /** Origen: PLATFORM (tienda propia) o INTEGRATION (tienda conectada Shopify/WooCommerce/API). */
    private String source;
    private UUID userId;
    private String externalOrderId;
    private UUID shippingAddressId;
    private UUID billingAddressId;
    private OrderStatus status;
    private int subtotalCents;
    /**
     * Canal del transportista con el que se cotizó el envío que eligió el cliente. La guía se emite por
     * este y no por el que resulte más barato al despachar: entre el pedido y el despacho la tarifa
     * cambia, y entonces se cobraría una cosa y se enviaría otra.
     */
    private String shippingChannelCode;
    /**
     * Quién lleva el envío: {@code YUNEXPRESS}.
     *
     * <p>Con un solo transportista bastaba el código del canal, pero el nombre queda guardado en el
     * pedido para saber a quién pedirle la guía cuando se despache.
     */
    private String shippingCarrier;
    /**
     * Cómo llama el transportista a la línea contratada.
     *
     * <p>Se guarda además del código porque el transportista pide el NOMBRE para emitir la guía y el
     * pedido solo tenía el código: sin esto, el despacho tendría que volver a cotizar horas después
     * solo para cruzarlos, gastando una llamada de una API limitada a una por segundo y quedándose sin
     * despachar si para entonces ya no ofrece esa línea.
     */
    private String shippingChannelName;

    private int shippingCents;
    private int taxCents;
    /**
     * Derecho de aduana de la Unión cobrado en el pedido, INCLUIDO ya en {@code shippingCents}. Viaja
     * aparte para que la factura pueda desglosarlo: un tributo que se recauda y se entrega a la aduana no
     * puede figurar escondido dentro del precio del transporte.
     */
    private int customsDutyCents;
    /**
     * Porte que se cobró al comprador (tarifa menos la subvención del porte). {@code null} en los pedidos
     * anteriores a la v210: ver {@code OrderDeclaredValue#charged}.
     */
    private Integer chargedFreightCents;
    /** Arancel y tasa de gestión cobrados (menos la subvención del arancel); {@code null} en pedidos viejos. */
    private Integer chargedDutyCents;
    /**
     * «Descuento por tu compra» (v211): lo que sobró de la subvención del arancel, que el comprador pagó dentro
     * del precio de cada unidad y la aduana no cobra porque va por partida y bulto. YA está sumado en
     * {@code discountCents}, que es lo que resta el total; aquí viaja aparte solo para desglosarlo.
     * {@code null} en pedidos anteriores.
     */
    private Integer purchaseDiscountCents;
    /**
     * Mercancía máxima por bulto con la que se cobró el envío (v224); 0 = se repartió solo por peso. La emisión de guías
     * reparte con ella para sacar los mismos bultos. {@code null} en pedidos anteriores.
     */
    private Integer maxParcelValueCents;
    private int totalCents;
    /** ¿Se le enseñaron los precios con el IVA dentro? Nulo en los pedidos anteriores a la v221. */
    private Boolean pricesIncludeTax;
    /** Tipo de IVA del pedido en puntos básicos, vaya dentro o se pague al recibir. Nulo antes de la v221. */
    private Integer taxRateBps;
    // Descuento de referido aplicado al comprador (céntimos USD). totalCents ya lo resta.
    private int discountCents;
    private String currency;
    private String notes;
    private Instant placedAt;
    private Instant forwardedAt;
    private Instant shippedAt;
    private Instant deliveredAt;
    private Instant cancelledAt;

    // Fulfillment / tracking de Cainiao.
    private String carrier;
    private String trackingNumber;
    private String fulfillmentRef;
    private String trackingStatus;
    private Instant estimatedDeliveryAt;
    private Instant lastTrackedAt;

    // Estado del intento de creación del envío en el transportista. Permite espaciar los reintentos,
    // rendirse ante un fallo definitivo y enseñar el motivo al admin en vez de dejarlo solo en el log.
    private int fulfillmentAttempts;
    private String fulfillmentError;
    private Instant fulfillmentFailedAt;
    private Instant fulfillmentNextAttemptAt;

    @Builder.Default
    private List<OrderItem> items = new ArrayList<>();

    /**
     * Cómo viaja cada clase de bultos cuando el pedido salió DIVIDIDO (mercancía general por una línea y con
     * batería por otra, v212). Vacía en un pedido que viaja junto: entonces manda {@code shippingChannelCode}. En
     * uno dividido, {@code shippingChannelCode} es el canal del grupo general.
     */
    @Builder.Default
    private List<OrderShippingGroup> shippingGroups = new ArrayList<>();

    // Read-only enrichment (filled by the use case from cross-aggregate relations).
    private String customerEmail;
    private String shopName;
    private String shopHandle;
    private String supplierName;

    // Flattened shipping-address snapshot (resolved by the repository adapter from
    // the managed AddressEntity) so the api mappers can build the address blocks
    // without touching the entity.
    private String shippingFullName;
    private String shippingPhone;
    private String shippingEmail;
    private String shippingLine1;
    private String shippingLine2;
    private String shippingHouseNumber;
    private String shippingCity;
    private String shippingState;
    private String shippingPostalCode;
    private String shippingCountry;

    // Flattened billing-address snapshot (nullable; resolved by the adapter).
    private String billingFullName;
    private String billingPhone;
    private String billingEmail;
    private String billingLine1;
    private String billingLine2;
    private String billingHouseNumber;
    private String billingCity;
    private String billingState;
    private String billingPostalCode;
    private String billingCountry;

    private Instant createdAt;
    private Instant updatedAt;
    private String createdBy;
    private String updatedBy;

    /**
     * El IVA con el que se enseña y se cobra este pedido. Los anteriores a la v221 no lo llevan dentro: conservan su
     * línea de impuesto aparte, tal como se facturaron.
     */
    public SaleTax saleTax() {
        if (taxRateBps == null) {
            return SaleTax.NONE;
        }
        return Boolean.TRUE.equals(pricesIncludeTax)
                ? SaleTax.includedAt(taxRateBps)
                : SaleTax.onDeliveryAt(taxRateBps);
    }
}
