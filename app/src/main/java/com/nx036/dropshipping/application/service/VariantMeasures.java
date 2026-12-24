package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.api.dto.in.AdminMedidasDtoIn;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.BaseException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Corrige a mano el peso y las medidas de las variantes de un producto, y las medidas de su paquete.
 *
 * <p>Se comprueba TODO antes de escribir nada: o entra la tabla entera o no entra ninguna fila. El peso no puede
 * quedar vacío porque sin él el pedido se cobra y no se puede enviar.
 */
public final class VariantMeasures {

    /** Por encima es un error de tecleo: 100 kg por unidad no los lleva ninguna línea contratada. */
    static final int MAX_WEIGHT_GRAMS = 100_000;
    static final int MAX_MEASURE_MM = 10_000;

    private VariantMeasures() {
    }

    public static void aplica(ProductEntity product, AdminMedidasDtoIn change) {
        List<AdminMedidasDtoIn.VariantData> rows = change.variantes() == null ? List.of() : change.variantes();
        Map<UUID, ProductVariantEntity> byId = new HashMap<>();
        for (ProductVariantEntity v : product.getVariants()) {
            byId.put(v.getId(), v);
        }
        check(change.paquete());
        checkRows(rows, byId.keySet());

        AdminMedidasDtoIn.PackageBox packageBox = change.paquete();
        if (packageBox != null) {
            product.setLengthMm(packageBox.lengthMm());
            product.setWidthMm(packageBox.widthMm());
            product.setHeightMm(packageBox.heightMm());
        }
        for (AdminMedidasDtoIn.VariantData fila : rows) {
            escribe(byId.get(fila.id()), fila);
        }
        if (!rows.isEmpty()) {
            recalculateProductWeight(product);
        }
    }

    private static void check(AdminMedidasDtoIn.PackageBox packageBox) {
        if (packageBox != null && !(between(packageBox.lengthMm(), MAX_MEASURE_MM)
                && between(packageBox.widthMm(), MAX_MEASURE_MM) && between(packageBox.heightMm(), MAX_MEASURE_MM))) {
            throw error(ErrorCode.MEASURES_OUT_OF_RANGE, "paquete: " + packageBox);
        }
    }

    private static void checkRows(List<AdminMedidasDtoIn.VariantData> rows, Set<UUID> ofProduct) {
        Set<UUID> vistas = new HashSet<>();
        for (AdminMedidasDtoIn.VariantData fila : rows) {
            if (!ofProduct.contains(fila.id()) || !vistas.add(fila.id())) {
                throw error(ErrorCode.VARIANT_NOT_OF_PRODUCT, "variante: " + fila.id());
            }
            if (!between(fila.weightGrams(), MAX_WEIGHT_GRAMS) || !emptyOrValid(fila.lengthMm())
                    || !emptyOrValid(fila.widthMm()) || !emptyOrValid(fila.heightMm())) {
                throw error(ErrorCode.MEASURES_OUT_OF_RANGE, "variante: " + fila);
            }
        }
    }

    /**
     * El peso va al campo que MANDA al cotizar ({@link ProductWeight#unitGrams}): el del paquete si la
     * variante lo tiene y, si no, el neto. Escribir siempre el neto dejaría el cambio sin efecto y sin error.
     */
    private static void escribe(ProductVariantEntity variant, AdminMedidasDtoIn.VariantData fila) {
        if (variant.getPackageWeightGrams() != null && variant.getPackageWeightGrams() > 0) {
            variant.setPackageWeightGrams(fila.weightGrams());
        } else {
            variant.setWeightGrams(fila.weightGrams());
        }
        variant.setLengthMm(fila.lengthMm());
        variant.setWidthMm(fila.widthMm());
        variant.setHeightMm(fila.heightMm());
    }

    /** El peso del producto es el de su variante activa más ligera, el «desde» de la ficha. */
    private static void recalculateProductWeight(ProductEntity product) {
        product.getVariants().stream().filter(ProductVariantEntity::isActive)
                .map(v -> ProductWeight.unitGrams(product, v)).min(Integer::compareTo)
                .ifPresent(product::setWeightGrams);
    }

    private static boolean emptyOrValid(Integer measure) {
        return measure == null || between(measure, MAX_MEASURE_MM);
    }

    private static boolean between(Integer valor, int maximo) {
        return valor != null && valor >= 1 && valor <= maximo;
    }

    private static BaseException error(ErrorCode codigo, String dato) {
        return new ArgumentException(codigo).withDetail(List.of(dato));
    }
}
