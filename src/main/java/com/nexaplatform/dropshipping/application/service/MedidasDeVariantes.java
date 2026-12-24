package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.dto.in.AdminMedidasDtoIn;
import com.nexaplatform.dropshipping.api.exception.ArgumentException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;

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
public final class MedidasDeVariantes {

    /** Por encima es un error de tecleo: 100 kg por unidad no los lleva ninguna línea contratada. */
    static final int PESO_MAXIMO_GRAMOS = 100_000;
    static final int MEDIDA_MAXIMA_MM = 10_000;

    private MedidasDeVariantes() {
    }

    public static void aplica(ProductEntity producto, AdminMedidasDtoIn cambio) {
        List<AdminMedidasDtoIn.Variante> filas = cambio.variantes() == null ? List.of() : cambio.variantes();
        Map<UUID, ProductVariantEntity> porId = new HashMap<>();
        for (ProductVariantEntity v : producto.getVariants()) {
            porId.put(v.getId(), v);
        }
        comprueba(cambio.paquete());
        compruebaFilas(filas, porId.keySet());

        AdminMedidasDtoIn.Paquete paquete = cambio.paquete();
        if (paquete != null) {
            producto.setLengthMm(paquete.lengthMm());
            producto.setWidthMm(paquete.widthMm());
            producto.setHeightMm(paquete.heightMm());
        }
        for (AdminMedidasDtoIn.Variante fila : filas) {
            escribe(porId.get(fila.id()), fila);
        }
        if (!filas.isEmpty()) {
            recalculaPesoDelProducto(producto);
        }
    }

    private static void comprueba(AdminMedidasDtoIn.Paquete paquete) {
        if (paquete != null && !(entre(paquete.lengthMm(), MEDIDA_MAXIMA_MM)
                && entre(paquete.widthMm(), MEDIDA_MAXIMA_MM) && entre(paquete.heightMm(), MEDIDA_MAXIMA_MM))) {
            throw error(ErrorCode.MEASURES_OUT_OF_RANGE, "paquete: " + paquete);
        }
    }

    private static void compruebaFilas(List<AdminMedidasDtoIn.Variante> filas, Set<UUID> delProducto) {
        Set<UUID> vistas = new HashSet<>();
        for (AdminMedidasDtoIn.Variante fila : filas) {
            if (!delProducto.contains(fila.id()) || !vistas.add(fila.id())) {
                throw error(ErrorCode.VARIANT_NOT_OF_PRODUCT, "variante: " + fila.id());
            }
            if (!entre(fila.weightGrams(), PESO_MAXIMO_GRAMOS) || !vaciaOValida(fila.lengthMm())
                    || !vaciaOValida(fila.widthMm()) || !vaciaOValida(fila.heightMm())) {
                throw error(ErrorCode.MEASURES_OUT_OF_RANGE, "variante: " + fila);
            }
        }
    }

    /**
     * El peso va al campo que MANDA al cotizar ({@link ParcelAggregator#unitWeightGrams}): el del paquete si la
     * variante lo tiene y, si no, el neto. Escribir siempre el neto dejaría el cambio sin efecto y sin error.
     */
    private static void escribe(ProductVariantEntity variante, AdminMedidasDtoIn.Variante fila) {
        if (variante.getPackageWeightGrams() != null && variante.getPackageWeightGrams() > 0) {
            variante.setPackageWeightGrams(fila.weightGrams());
        } else {
            variante.setWeightGrams(fila.weightGrams());
        }
        variante.setLengthMm(fila.lengthMm());
        variante.setWidthMm(fila.widthMm());
        variante.setHeightMm(fila.heightMm());
    }

    /** El peso del producto es el de su variante activa más ligera, el «desde» de la ficha. */
    private static void recalculaPesoDelProducto(ProductEntity producto) {
        producto.getVariants().stream().filter(ProductVariantEntity::isActive)
                .map(v -> ParcelAggregator.unitWeightGrams(producto, v)).min(Integer::compareTo)
                .ifPresent(producto::setWeightGrams);
    }

    private static boolean vaciaOValida(Integer medida) {
        return medida == null || entre(medida, MEDIDA_MAXIMA_MM);
    }

    private static boolean entre(Integer valor, int maximo) {
        return valor != null && valor >= 1 && valor <= maximo;
    }

    private static ArgumentException error(ErrorCode codigo, String dato) {
        return new ArgumentException(codigo.name(), codigo.of("es") + " (" + dato + ")", List.of(dato));
    }
}
