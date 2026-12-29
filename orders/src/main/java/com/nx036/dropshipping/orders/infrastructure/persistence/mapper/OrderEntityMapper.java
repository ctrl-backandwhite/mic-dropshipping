package com.nx036.dropshipping.orders.infrastructure.persistence.mapper;

import com.nx036.dropshipping.catalog.application.service.SupplierText;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.VariantOptionTranslator;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShippingGroupEntity;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import org.mapstruct.Builder;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.Named;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Infrastructure-layer mapper between the {@link Order} domain model and the
 * JPA entity. Builder disabled so MapStruct uses setters and can reach the
 * id/audit fields inherited from {@code BaseEntity}/{@code AuditableEntity}.
 *
 * <p>On {@code toDomain} the managed relations are flattened: the shipping/billing
 * {@code AddressEntity} are projected into the flat snapshot fields and each item's
 * product/variant/supplier/image/translation data into the read-only resolved
 * fields. On {@code toEntity} the {@code items} list and the address relations are
 * resolved by the repository adapter (which owns the managed entity), so they are
 * ignored; the read-only enrichment fields have no entity counterpart.
 */
@Mapper(componentModel = "spring", builder = @Builder(disableBuilder = true))
public interface OrderEntityMapper {

    @Mapping(target = "id", source = "id")
    @Mapping(target = "orderNumber", source = "orderNumber")
    @Mapping(target = "partnerAppId", source = "partnerAppId")
    @Mapping(target = "userId", source = "userId")
    @Mapping(target = "externalOrderId", source = "externalOrderId")
    @Mapping(target = "shippingAddressId", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getId() : null)")
    @Mapping(target = "billingAddressId", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getId() : null)")
    @Mapping(target = "status", source = "status")
    @Mapping(target = "subtotalCents", source = "subtotalCents")
    @Mapping(target = "shippingCents", source = "shippingCents")
    @Mapping(target = "taxCents", source = "taxCents")
    @Mapping(target = "totalCents", source = "totalCents")
    @Mapping(target = "discountCents", source = "discountCents")
    @Mapping(target = "currency", source = "currency")
    @Mapping(target = "notes", source = "notes")
    @Mapping(target = "placedAt", source = "placedAt")
    @Mapping(target = "forwardedAt", source = "forwardedAt")
    @Mapping(target = "shippedAt", source = "shippedAt")
    @Mapping(target = "deliveredAt", source = "deliveredAt")
    @Mapping(target = "cancelledAt", source = "cancelledAt")
    @Mapping(target = "items", source = "items")
    @Mapping(target = "shippingGroups", source = "shippingGroups")
    // Read-only enrichment filled by the use case; no entity counterpart.
    @Mapping(target = "customerEmail", ignore = true)
    @Mapping(target = "shopName", ignore = true)
    @Mapping(target = "shopHandle", ignore = true)
    @Mapping(target = "supplierName", ignore = true)
    // Flattened shipping-address snapshot.
    @Mapping(target = "shippingFullName", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getFullName() : null)")
    @Mapping(target = "shippingPhone", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getPhone() : null)")
    @Mapping(target = "shippingEmail", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getEmail() : null)")
    @Mapping(target = "shippingLine1", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getLine1() : null)")
    @Mapping(target = "shippingLine2", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getLine2() : null)")
    @Mapping(target = "shippingHouseNumber", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getHouseNumber() : null)")
    @Mapping(target = "shippingCity", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getCity() : null)")
    @Mapping(target = "shippingState", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getState() : null)")
    @Mapping(target = "shippingPostalCode", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getPostalCode() : null)")
    @Mapping(target = "shippingCountry", expression = "java(entity.getShippingAddress() != null ? entity.getShippingAddress().getCountry() : null)")
    // Flattened billing-address snapshot.
    @Mapping(target = "billingFullName", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getFullName() : null)")
    @Mapping(target = "billingPhone", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getPhone() : null)")
    @Mapping(target = "billingEmail", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getEmail() : null)")
    @Mapping(target = "billingLine1", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getLine1() : null)")
    @Mapping(target = "billingLine2", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getLine2() : null)")
    @Mapping(target = "billingHouseNumber", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getHouseNumber() : null)")
    @Mapping(target = "billingCity", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getCity() : null)")
    @Mapping(target = "billingState", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getState() : null)")
    @Mapping(target = "billingPostalCode", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getPostalCode() : null)")
    @Mapping(target = "billingCountry", expression = "java(entity.getBillingAddress() != null ? entity.getBillingAddress().getCountry() : null)")
    @Mapping(target = "createdAt", source = "createdAt")
    @Mapping(target = "updatedAt", source = "updatedAt")
    @Mapping(target = "createdBy", source = "createdBy")
    @Mapping(target = "updatedBy", source = "updatedBy")
    Order toDomain(CustomerOrderEntity entity);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "orderNumber", source = "orderNumber")
    @Mapping(target = "partnerAppId", source = "partnerAppId")
    @Mapping(target = "userId", source = "userId")
    @Mapping(target = "externalOrderId", source = "externalOrderId")
    @Mapping(target = "shippingAddress", ignore = true)
    @Mapping(target = "billingAddress", ignore = true)
    @Mapping(target = "status", source = "status")
    @Mapping(target = "subtotalCents", source = "subtotalCents")
    @Mapping(target = "shippingCents", source = "shippingCents")
    @Mapping(target = "taxCents", source = "taxCents")
    @Mapping(target = "totalCents", source = "totalCents")
    @Mapping(target = "discountCents", source = "discountCents")
    @Mapping(target = "currency", source = "currency")
    @Mapping(target = "notes", source = "notes")
    @Mapping(target = "placedAt", source = "placedAt")
    @Mapping(target = "forwardedAt", source = "forwardedAt")
    @Mapping(target = "shippedAt", source = "shippedAt")
    @Mapping(target = "deliveredAt", source = "deliveredAt")
    @Mapping(target = "cancelledAt", source = "cancelledAt")
    @Mapping(target = "items", ignore = true)
    @Mapping(target = "shippingGroups", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    CustomerOrderEntity toEntity(Order model);

    /**
     * Aplica los campos escalares del modelo (incluidos los de tracking de Cainiao) sobre una entidad
     * gestionada (ruta de actualización). Las relaciones gestionadas (direcciones, items) y la auditoría
     * las resuelve el repositorio, por eso se ignoran aquí. MapStruct auto-mapea el resto por nombre.
     */
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "shippingAddress", ignore = true)
    @Mapping(target = "billingAddress", ignore = true)
    @Mapping(target = "items", ignore = true)
    @Mapping(target = "shippingGroups", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "createdBy", ignore = true)
    @Mapping(target = "updatedBy", ignore = true)
    void updateEntity(@MappingTarget CustomerOrderEntity entity, Order model);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "productId", expression = "java(item.getProduct() != null ? item.getProduct().getId() : null)")
    @Mapping(target = "variantId", expression = "java(item.getVariant() != null ? item.getVariant().getId() : null)")
    @Mapping(target = "titleSnapshot", source = "titleSnapshot")
    @Mapping(target = "imageUrlSnapshot", source = "imageUrlSnapshot")
    @Mapping(target = "skuSnapshot", source = "skuSnapshot")
    @Mapping(target = "unitPriceCents", source = "unitPriceCents")
    @Mapping(target = "uncoveredDutyCents", source = "uncoveredDutyCents")
    @Mapping(target = "costCents", source = "costCents")
    @Mapping(target = "costCnyCents", source = "costCnyCents")
    @Mapping(target = "quantity", source = "quantity")
    @Mapping(target = "lineTotalCents", source = "lineTotalCents")
    @Mapping(target = "productTitleZh", expression = "java(item.getProduct() != null ? item.getProduct().getTitleZh() : null)")
    @Mapping(target = "variantName", expression = "java(variantLabel(item.getVariant(), item.getProduct()))")
    @Mapping(target = "variantNameZh", expression = "java(supplierVariantLabel(item.getVariant()))")
    @Mapping(target = "supplierSkuId", expression = "java(item.getVariant() != null ? item.getVariant().getSupplierSkuId() : null)")
    @Mapping(target = "supplierName", expression = "java(item.getProduct() != null && item.getProduct().getSupplier() != null ? item.getProduct().getSupplier().getName() : null)")
    @Mapping(target = "productImageUrl", source = "product", qualifiedByName = "resolveLiveImage")
    @Mapping(target = "variantImageUrl", source = "variant", qualifiedByName = "resolveVariantImage")
    @Mapping(target = "productSourceUrl", expression = "java(item.getProduct() != null ? item.getProduct().getSourceUrl() : null)")
    @Mapping(target = "productTitles", source = "product", qualifiedByName = "resolveTitles")
    @Mapping(target = "declaredDescription", source = "declaredDescription")
    @Mapping(target = "declaredDescriptionZh", source = "declaredDescriptionZh")
    OrderItem toItemDomain(OrderItemEntity item);

    List<OrderItem> toItemDomainList(List<OrderItemEntity> items);

    @Mapping(target = "itemClass", source = "itemClass")
    @Mapping(target = "carrier", source = "carrier")
    @Mapping(target = "channelCode", source = "channelCode")
    @Mapping(target = "channelName", source = "channelName")
    @Mapping(target = "amountCents", source = "amountCents")
    OrderShippingGroup toGroupDomain(OrderShippingGroupEntity group);

    List<OrderShippingGroup> toGroupDomainList(List<OrderShippingGroupEntity> groups);

    /**
     * Nombre legible de la variante para mostrar en carrito/checkout/factura.
     * Prioriza el {@code title} de la variante; si está vacío (caso de los
     * productos importados, que solo traen {@code options_json}), compone la
     * etiqueta uniendo los valores de opción (p. ej. "Negro / M").
     */
    default String variantLabel(ProductVariantEntity v, ProductEntity product) {
        if (v == null) {
            return null;
        }
        // Etiqueta = valores de opción (Color/Talla), p. ej. "Negro / 27". Se compone PRIMERO desde las
        // opciones porque en los productos importados (1688) el `title` de la variante suele ser el título
        // del producto, y usarlo duplicaba la descripción en la factura/pedido en vez de mostrar la variante.
        //
        // Y se TRADUCEN: `options_json` guarda siempre el texto del proveedor, así que sin esto un pedido
        // ya pagado enseñaba «黑色 / M（推荐112-128斤» al comprador, al panel y a la compra al proveedor.
        // Sin opciones no hay variante real que mostrar (null). NO usamos v.getTitle() porque en estos
        // productos es el título del producto y duplicaría la descripción.
        return VariantOptionTranslator.label(v.getOptions(), product, LocaleHolder.get());
    }

    /**
     * La variante como la escribe el proveedor: los valores de {@code options_json} sin traducir, unidos con
     * « / ». Es lo que hay que buscar en la ficha de 1688 al comprar; la etiqueta traducida no aparece allí.
     * Se deshace el escapado HTML con el que 1688 manda a veces el separador («&gt;»).
     */
    default String supplierVariantLabel(ProductVariantEntity v) {
        if (v == null || v.getOptions() == null || v.getOptions().isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String val : v.getOptions().values()) {
            String cleaned = SupplierText.clean(val);
            if (cleaned != null) {
                if (!sb.isEmpty()) {
                    sb.append(" / ");
                }
                sb.append(cleaned);
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /** Picks the first live catalog image, preferring the CDN url over the source url. */
    @Named("resolveLiveImage")
    default String resolveLiveImage(ProductEntity product) {
        if (product == null || product.getImages() == null || product.getImages().isEmpty()) {
            return null;
        }
        ProductImageEntity img = product.getImages().get(0);
        return img.getCdnUrl() != null && !img.getCdnUrl().isBlank() ? img.getCdnUrl() : img.getSourceUrl();
    }

    /** Imagen propia de la variante (color concreto): CDN preferido sobre el origen. */
    @Named("resolveVariantImage")
    default String resolveVariantImage(ProductVariantEntity variant) {
        if (variant == null) {
            return null;
        }
        String cdn = variant.getImageCdnUrl();
        if (cdn != null && !cdn.isBlank()) {
            return cdn;
        }
        String src = variant.getImageSourceUrl();
        return src != null && !src.isBlank() ? src : null;
    }

    /** Collapses the product translations into a {language -> title} map for fallback resolution. */
    @Named("resolveTitles")
    default Map<String, String> resolveTitles(ProductEntity product) {
        Map<String, String> titles = new HashMap<>();
        if (product != null && product.getTranslations() != null) {
            for (ProductTranslationEntity tr : product.getTranslations()) {
                if (tr.getLanguage() != null && tr.getTitle() != null) {
                    titles.put(tr.getLanguage().toLowerCase(), tr.getTitle());
                }
            }
        }
        return titles;
    }
}
