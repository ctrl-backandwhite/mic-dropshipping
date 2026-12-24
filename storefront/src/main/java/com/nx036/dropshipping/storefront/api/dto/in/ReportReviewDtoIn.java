package com.nx036.dropshipping.storefront.api.dto.in;

import com.nx036.dropshipping.storefront.domain.enums.ReviewReportReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Cuerpo de la denuncia de una reseña. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportReviewDtoIn {

    @NotNull
    @Schema(description = "Motivo: SPAM, OFFENSIVE, NOT_RELATED, PERSONAL_DATA u OTHER")
    private ReviewReportReason reason;

    @Size(max = 500)
    @Schema(description = "Comentario opcional, máximo 500 caracteres")
    private String comment;
}
