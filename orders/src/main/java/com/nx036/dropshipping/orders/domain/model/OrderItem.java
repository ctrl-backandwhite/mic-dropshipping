package com.nx036.dropshipping.orders.domain.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pure domain model for an order line (nested sub-entity of {@link Order}).
 * Carries flattened product/variant ids resolved to managed relations by the
 * repository adapter, plus the snapshot fields persisted at checkout time.
 */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderItem {

    private UUID id;
    private UUID productId;
    private UUID variantId;
    private String titleSnapshot;
    private String imageUrlSnapshot;
    private String skuSnapshot;
    private int unitPriceCents;
    /**
     * El arancel de cada unidad que su precio no cubría, en céntimos de dólar y sin IVA. La línea lleva el IVA de él, y el
     * arancel se enseña a 5,00 EUR. Cero en los pedidos anteriores al 29-dic-2026, que lo llevan en el propio arancel.
     */
    private int uncoveredDutyCents;
    private int costCents;
    /** Coste unitario en YUAN (CNY) céntimos, congelado al crear la orden (base de la comisión del operador). */
    private long costCnyCents;
    private int quantity;
    private int lineTotalCents;
    /**
     * Las cantidades con las que se cobró cada línea cuando se enseñan juntas varias del mismo producto. Cada una se
     * redondeó por su lado, así que el importe se suma por partes y no se recalcula con la cantidad total.
     */
    @Builder.Default
    private List<Integer> mergedQuantities = new ArrayList<>();

    // Read-only resolved fields (filled by the repository adapter from the managed
    // product/variant relations) so the api mappers can build line details without
    // touching the entity.
    private String productTitleZh;
    private String variantName;

    /**
     * La variante con el texto del PROVEEDOR, sin traducir (p. ej. «A56银刚绿面【仿机械】»). Es como aparece la
     * fila en la ficha de 1688; con la traducción sola había que adivinar cuál comprar.
     */
    private String variantNameZh;

    /** Identificador de la variante en 1688 ({@code product_variant.supplier_sku_id}). */
    private String supplierSkuId;
    private String supplierName;

    // Live catalog image (cdnUrl preferred over sourceUrl), resolved by the adapter.
    private String productImageUrl;

    // Imagen de la VARIANTE seleccionada (color concreto); tiene prioridad para que la miniatura
    // coincida con la variante pedida, no con la imagen genérica del producto.
    private String variantImageUrl;

    // URL de la ficha original del producto (proveedor), para que el operador abra el detalle al procesar.
    private String productSourceUrl;

    // Language -> product translation title, resolved by the adapter; the use case
    // picks the request-language title with the legacy fallback chain.
    private Map<String, String> productTitles;

    /**
     * Con qué descripción se declaró esta línea en la aduana. Ver {@code OrderItemEntity}.
     *
     * <p>A diferencia de {@link #productTitles}, que se resuelve del producto ACTUAL, este se persiste:
     * un pedido cuenta por lo que se declaró, no por cómo se agrupe hoy.
     */
    private String declaredDescription;

    /**
     * Con qué texto en chino se declaró esta línea ({@code CName}). Ver {@code OrderItemEntity}.
     *
     * <p>Nulo cuando la línea no se declaró con la descripción de un grupo: entonces el chino se resuelve
     * del producto, como siempre.
     */
    private String declaredDescriptionZh;

    /** Las partes de la línea que se redondean por separado; una sola si no se ha juntado con otra. */
    public List<Integer> quantityParts() {
        return mergedQuantities == null || mergedQuantities.isEmpty() ? List.of(quantity) : mergedQuantities;
    }
}
