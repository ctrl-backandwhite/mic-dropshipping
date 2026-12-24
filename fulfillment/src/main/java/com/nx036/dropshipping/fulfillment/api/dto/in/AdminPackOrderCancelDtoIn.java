package com.nx036.dropshipping.fulfillment.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Cancelación del registro en Yunfulfillment: el motivo es obligatorio y viaja tal cual al almacén. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminPackOrderCancelDtoIn {

    @NotBlank
    @Size(min = 3, max = 200)
    @Schema(description = "Motivo de la cancelación (3 a 200 caracteres)")
    private String reason;
}
