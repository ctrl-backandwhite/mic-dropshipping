package com.nx036.dropshipping.catalog.application.port;

import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;

import java.util.List;

/** El precio de venta que enseña una ficha. Lo calcula el módulo de precios; el catálogo no sabe de márgenes. */
public interface ProductPricing {

    PricedAmount priceFor(ProductEntity product);

    PricedAmount priceFor(ProductEntity product, ProductVariantEntity variant);

    /** El de esa cantidad, con los tramos de mayoreo del producto. */
    PricedAmount priceFor(ProductEntity product, ProductVariantEntity variant, int quantity,
            List<ProductPriceTierEntity> tiers);

    /** La divisa en que se enseña. */
    String displayCurrencyCode();
}
