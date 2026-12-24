package com.nx036.dropshipping.catalog.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * La báscula de un producto tal como la deja el editor de la ficha: solo las filas cambiadas, con sus valores
 * FINALES. Las sumas y restas se hacen en pantalla, así que reintentar la petición no suma dos veces.
 *
 * @param paquete   medidas del paquete, que son las que cotizan el envío; nulo = no se tocan
 * @param variantes filas cambiadas; nulo o vacío = ninguna
 */
public record AdminMeasuresDtoIn(@Schema(description = "Package dimensions; absent = unchanged") PackageBox paquete,
        @Schema(description = "Changed variants, with their final values") @Size(max = 2000) List<@NotNull VariantData> variantes) {

    public record PackageBox(Integer lengthMm, Integer widthMm, Integer heightMm) {
    }

    /** El peso es obligatorio; una medida nula queda vacía. */
    public record VariantData(UUID id, Integer weightGrams, Integer lengthMm, Integer widthMm, Integer heightMm) {
    }
}
