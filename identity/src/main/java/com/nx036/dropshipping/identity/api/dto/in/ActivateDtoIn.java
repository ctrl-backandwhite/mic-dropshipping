package com.nx036.dropshipping.identity.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

/**
 * Activa una cuenta con el código de 6 cifras del correo de bienvenida y el correo de la cuenta (17-dic-2026). Los
 * dos son obligatorios: los enlaces viejos, que activaban solo con su testigo, ya no se aceptan.
 */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ActivateDtoIn {

    @NotBlank
    @Email
    @Size(max = 254)
    @Schema(description = "Correo de la cuenta", example = "ana@example.com")
    private String email;

    @NotBlank
    @Size(max = 16)
    @Schema(description = "Código de 6 cifras del correo de bienvenida", example = "042913")
    private String code;
}
