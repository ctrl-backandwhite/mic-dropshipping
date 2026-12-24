package com.nx036.dropshipping.storefront.api.dto.in;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Cuerpo de la moderación de una reseña. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ModerateReviewDtoIn {

    /** {@code false} la oculta de la ficha y de la media; {@code true} la vuelve a mostrar. */
    @NotNull
    private Boolean approved;
}
