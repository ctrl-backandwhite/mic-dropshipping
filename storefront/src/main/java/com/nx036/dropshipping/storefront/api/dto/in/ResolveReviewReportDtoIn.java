package com.nx036.dropshipping.storefront.api.dto.in;

import com.nx036.dropshipping.storefront.domain.enums.ReviewReportAction;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Cuerpo de la resolución de una denuncia de reseña. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ResolveReviewReportDtoIn {

    @NotNull
    @Schema(description = "HIDE_REVIEW oculta la reseña y cierra todas sus denuncias abiertas; DISMISS descarta solo esta")
    private ReviewReportAction action;

    @Size(max = 500)
    @Schema(description = "Nota opcional, máximo 500 caracteres")
    private String note;
}
