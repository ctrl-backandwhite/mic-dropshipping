package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;

/** El peso de una unidad para cotizar el envío: la única regla, para que la ficha y el transportista digan lo mismo. */
public final class ProductWeight {

    /** Lo que se supone cuando el catálogo no trae ningún peso. */
    public static final int FALLBACK_GRAMS = 500;

    private ProductWeight() {
    }

    /**
     * Peso a facturar por unidad. El orden de preferencia es lo importante y va de lo más concreto a lo
     * más general: peso del PAQUETE de la variante (lo que de verdad se factura), su peso neto, los dos
     * equivalentes del producto y, si nada de eso hay, la variante más pesada del catálogo.
     */
    public static int unitGrams(ProductEntity product, ProductVariantEntity variant) {
        int fromVariant = variant == null
                ? 0
                : firstPositive(variant.getPackageWeightGrams(), variant.getWeightGrams());
        if (fromVariant > 0) {
            return fromVariant;
        }
        int fromProduct = firstPositive(product.getPackageWeightGrams(), product.getWeightGrams());
        if (fromProduct > 0) {
            return fromProduct;
        }
        // El peso del catálogo vive en las VARIANTES (la báscula es por SKU), no a nivel producto. Si aún
        // no hay variante elegida —vista previa del envío antes de escoger color/talla— se toma la más
        // pesada en vez del valor por defecto: es el dato real del producto y no infravalora el flete.
        int heaviestVariant = heaviestVariantGrams(product);
        return heaviestVariant > 0 ? heaviestVariant : FALLBACK_GRAMS;
    }

    /** Peso de la variante más pesada del producto, o 0 si ninguna lo tiene medido. */
    private static int heaviestVariantGrams(ProductEntity product) {
        if (product.getVariants() == null) {
            return 0;
        }
        int heaviest = 0;
        for (ProductVariantEntity v : product.getVariants()) {
            heaviest = Math.max(heaviest, firstPositive(v.getPackageWeightGrams(), v.getWeightGrams()));
        }
        return heaviest;
    }

    private static int firstPositive(Integer preferred, Integer fallback) {
        if (preferred != null && preferred > 0) {
            return preferred;
        }
        return fallback != null && fallback > 0 ? fallback : 0;
    }
}
